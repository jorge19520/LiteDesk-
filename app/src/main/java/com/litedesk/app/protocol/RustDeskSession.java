package com.litedesk.app.protocol;

import com.google.protobuf.ByteString;
import com.litedesk.app.audio.AudioPlayer;
import com.litedesk.app.crypto.RustDeskCrypto;
import com.litedesk.app.video.VideoDecoder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

/**
 * Complete RustDesk client session controller:
 *  - Direct IP TCP connections (port 21118) AND 9-digit RustDesk ID via Rendezvous + Relay
 *  - End-to-end NaCl encryption (SignedId / PublicKey, kx_version 0 and 1)
 *  - Hardware MediaCodec video decoding (H.264, VP8, VP9)
 *  - Pure-Java Concentus Opus live audio streaming -> Android AudioTrack
 *  - Strict FIFO MouseEvent, KeyEvent, Clipboard, SwitchDisplay, and TestDelay handling
 */
public class RustDeskSession {

    public interface Listener {
        void onStatus(String status);
        void onConnected(String peerName, int displayX, int displayY, int width, int height,
                         int displayCount, boolean cursorEmbedded, boolean encrypted);
        void onResolutionChanged(int displayX, int displayY, int width, int height, boolean cursorEmbedded);
        void onCursorPosition(int x, int y);
        void onCursorData(long id, int hotX, int hotY, int width, int height, byte[] colors);
        void onCursorId(long id);
        void onLatency(long rttMs);
        void onRemoteClipboard(String text);
        void onError(String error);
        void onDisconnected(String reason);
    }

    public static final class Config {
        public final String target; // IP[:port] OR 9-digit RustDesk ID
        public final String password;
        public final MessageOuterClass.ImageQuality quality;
        public final MessageOuterClass.SupportedDecoding.PreferCodec preferCodec;
        public final boolean enableAudio;
        public final String customIdServer;
        public final String customRelayServer;
        public final String customKey;

        public Config(
                String target,
                String password,
                MessageOuterClass.ImageQuality quality,
                MessageOuterClass.SupportedDecoding.PreferCodec preferCodec,
                boolean enableAudio,
                String customIdServer,
                String customRelayServer,
                String customKey
        ) {
            this.target = target == null ? "" : target.trim();
            this.password = password == null ? "" : password;
            this.quality = quality == null ? MessageOuterClass.ImageQuality.Balanced : quality;
            this.preferCodec = preferCodec == null
                    ? MessageOuterClass.SupportedDecoding.PreferCodec.H264 : preferCodec;
            this.enableAudio = enableAudio;
            this.customIdServer = customIdServer == null ? "" : customIdServer.trim();
            this.customRelayServer = customRelayServer == null ? "" : customRelayServer.trim();
            this.customKey = customKey == null ? "" : customKey.trim();
        }
    }

    private final Config config;
    private final VideoDecoder videoDecoder;
    private final AudioPlayer audioPlayer;
    private final Listener listener;
    private final long sessionId = Math.abs(new Random().nextLong());
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor();

    private volatile boolean running = false;
    private volatile boolean audioEnabled;
    private volatile FramedStream stream;
    private Thread ioThread;
    private boolean unsupportedCodecReported = false;
    private int currentDisplay = 0;
    private int displayCount = 1;

    private byte[] peerSignPubKeyEd25519;
    private String loginUsername;

    public RustDeskSession(Config config, VideoDecoder videoDecoder, AudioPlayer audioPlayer, Listener listener) {
        this.config = config;
        this.videoDecoder = videoDecoder;
        this.audioPlayer = audioPlayer;
        this.listener = listener;
        this.audioEnabled = config.enableAudio;
        if (audioPlayer != null) {
            audioPlayer.setMuted(!audioEnabled);
        }
    }

    public void start() {
        if (running) return;
        running = true;
        ioThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runLoop();
            }
        }, "LiteDesk-IO");
        ioThread.start();
    }

    public void stop() {
        running = false;
        FramedStream s = stream;
        if (s != null) {
            s.close();
        }
        sendExecutor.shutdownNow();
    }

    public boolean isRunning() {
        return running;
    }

    public void setShowRemoteCursor(boolean show) {
        MessageOuterClass.OptionMessage opt = MessageOuterClass.OptionMessage.newBuilder()
                .setShowRemoteCursor(show
                        ? MessageOuterClass.OptionMessage.BoolOption.Yes
                        : MessageOuterClass.OptionMessage.BoolOption.No)
                .build();
        MessageOuterClass.Misc misc = MessageOuterClass.Misc.newBuilder().setOption(opt).build();
        enqueueSend(MessageOuterClass.Message.newBuilder().setMisc(misc).build());
    }

    public void setAudioEnabled(boolean enabled) {
        this.audioEnabled = enabled;
        if (audioPlayer != null) {
            audioPlayer.setMuted(!enabled);
        }
        MessageOuterClass.OptionMessage opt = MessageOuterClass.OptionMessage.newBuilder()
                .setDisableAudio(enabled
                        ? MessageOuterClass.OptionMessage.BoolOption.No
                        : MessageOuterClass.OptionMessage.BoolOption.Yes)
                .build();
        MessageOuterClass.Misc misc = MessageOuterClass.Misc.newBuilder().setOption(opt).build();
        enqueueSend(MessageOuterClass.Message.newBuilder().setMisc(misc).build());
    }

    public boolean isAudioEnabled() {
        return audioEnabled;
    }

    public void sendClipboardText(String text) {
        if (text == null || text.isEmpty()) return;
        MessageOuterClass.Clipboard cb = MessageOuterClass.Clipboard.newBuilder()
                .setCompress(false)
                .setFormat(MessageOuterClass.ClipboardFormat.Text)
                .setContent(ByteString.copyFrom(text.getBytes(StandardCharsets.UTF_8)))
                .build();
        enqueueSend(MessageOuterClass.Message.newBuilder().setClipboard(cb).build());
    }

    private void enqueueSend(final MessageOuterClass.Message msg) {
        if (!running || stream == null) return;
        try {
            sendExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    FramedStream s = stream;
                    if (s == null || !running) return;
                    try {
                        s.send(msg);
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (Exception ignored) {
        }
    }

    public void requestRefreshVideo() {
        MessageOuterClass.Misc misc = MessageOuterClass.Misc.newBuilder()
                .setRefreshVideo(true)
                .build();
        enqueueSend(MessageOuterClass.Message.newBuilder().setMisc(misc).build());
    }

    public void switchNextDisplay() {
        if (displayCount <= 1) return;
        int next = (currentDisplay + 1) % displayCount;
        currentDisplay = next;
        MessageOuterClass.SwitchDisplay sd = MessageOuterClass.SwitchDisplay.newBuilder()
                .setDisplay(next)
                .build();
        MessageOuterClass.Misc misc = MessageOuterClass.Misc.newBuilder()
                .setSwitchDisplay(sd)
                .build();
        enqueueSend(MessageOuterClass.Message.newBuilder().setMisc(misc).build());
    }

    public void sendMouseMove(int x, int y) {
        enqueueSend(InputProtocol.buildMouseMove(x, y));
    }

    public void sendMouseButton(int button, boolean down, int x, int y, List<MessageOuterClass.ControlKey> mods) {
        enqueueSend(InputProtocol.buildMouseButton(button, down, x, y, copyMods(mods)));
    }

    public void sendMouseClick(int button, int x, int y, List<MessageOuterClass.ControlKey> mods) {
        List<MessageOuterClass.ControlKey> m = copyMods(mods);
        enqueueSend(InputProtocol.buildMouseMove(x, y));
        enqueueSend(InputProtocol.buildMouseButton(button, true, x, y, m));
        enqueueSend(InputProtocol.buildMouseButton(button, false, x, y, m));
    }

    public void sendMouseDoubleClick(final int x, final int y, List<MessageOuterClass.ControlKey> mods) {
        final List<MessageOuterClass.ControlKey> m = copyMods(mods);
        if (!running || stream == null) return;
        try {
            sendExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    FramedStream s = stream;
                    if (s == null || !running) return;
                    try {
                        s.send(InputProtocol.buildMouseMove(x, y));
                        s.send(InputProtocol.buildMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, true, x, y, m));
                        s.send(InputProtocol.buildMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, false, x, y, m));
                        try {
                            Thread.sleep(45);
                        } catch (InterruptedException ignored) {
                        }
                        if (!running) return;
                        s.send(InputProtocol.buildMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, true, x, y, m));
                        s.send(InputProtocol.buildMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, false, x, y, m));
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (Exception ignored) {
        }
    }

    public void sendMouseWheel(int dx, int dy) {
        enqueueSend(InputProtocol.buildMouseWheel(dx, dy));
    }

    public void sendMouseWheel(int dx, int dy, List<MessageOuterClass.ControlKey> mods) {
        enqueueSend(InputProtocol.buildMouseWheel(dx, dy, copyMods(mods)));
    }

    public void sendText(String text, List<MessageOuterClass.ControlKey> mods) {
        if (text == null || text.isEmpty()) return;
        List<MessageOuterClass.ControlKey> m = copyMods(mods);
        if (!m.isEmpty() && text.length() == 1) {
            int code = text.charAt(0);
            enqueueSend(InputProtocol.buildCharKey(code, true, m));
            enqueueSend(InputProtocol.buildCharKey(code, false, m));
        } else {
            enqueueSend(InputProtocol.buildTextSeq(text));
        }
    }

    public void sendControlKeyTap(MessageOuterClass.ControlKey key, List<MessageOuterClass.ControlKey> mods) {
        List<MessageOuterClass.ControlKey> m = copyMods(mods);
        enqueueSend(InputProtocol.buildControlKey(key, true, m));
        enqueueSend(InputProtocol.buildControlKey(key, false, m));
    }

    private static List<MessageOuterClass.ControlKey> copyMods(List<MessageOuterClass.ControlKey> mods) {
        if (mods == null || mods.isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<MessageOuterClass.ControlKey>(mods);
    }

    private void runLoop() {
        String disconnectReason = "Sesion finalizada";
        try {
            FramedStream conn;
            if (RendezvousClient.isDirectAddress(config.target)) {
                String[] hp = RendezvousClient.splitHostPort(config.target, 21118);
                String host = hp[0];
                int port = Integer.parseInt(hp[1]);
                loginUsername = host;
                peerSignPubKeyEd25519 = null;
                notifyStatus("Conectando directo a " + host + ":" + port + "...");
                conn = new FramedStream(host, port, 7000);
                notifyStatus("TCP abierto. Esperando handshake...");
            } else {
                RendezvousClient.RelayConnection rc = RendezvousClient.connectById(
                        config.target,
                        config.customIdServer,
                        config.customRelayServer,
                        config.customKey,
                        new RendezvousClient.StatusCallback() {
                            @Override
                            public void onStatus(String status) {
                                notifyStatus(status);
                            }
                        }
                );
                conn = rc.stream;
                peerSignPubKeyEd25519 = rc.peerSignPubKeyEd25519;
                loginUsername = rc.peerId;
                notifyStatus("Relay conectado (" + rc.relayHost + "). Esperando handshake...");
            }

            this.stream = conn;

            while (running) {
                MessageOuterClass.Message msg = conn.receive();
                if (!running) break;

                switch (msg.getUnionCase()) {
                    case SIGNED_ID:
                        handleSignedId(conn, msg.getSignedId());
                        break;

                    case HASH:
                        handleHash(conn, msg.getHash());
                        break;

                    case LOGIN_RESPONSE:
                        handleLoginResponse(conn, msg.getLoginResponse());
                        break;

                    case VIDEO_FRAME:
                        handleVideoFrame(msg.getVideoFrame());
                        break;

                    case AUDIO_FRAME:
                        if (audioPlayer != null && audioEnabled) {
                            audioPlayer.pushOpusFrame(msg.getAudioFrame().getData().toByteArray());
                        }
                        break;

                    case CURSOR_POSITION:
                        if (listener != null) {
                            MessageOuterClass.CursorPosition cp = msg.getCursorPosition();
                            listener.onCursorPosition(cp.getX(), cp.getY());
                        }
                        break;

                    case CURSOR_DATA:
                        if (listener != null) {
                            MessageOuterClass.CursorData cd = msg.getCursorData();
                            listener.onCursorData(
                                    cd.getId(), cd.getHotx(), cd.getHoty(),
                                    cd.getWidth(), cd.getHeight(), cd.getColors().toByteArray()
                            );
                        }
                        break;

                    case CURSOR_ID:
                        if (listener != null) {
                            listener.onCursorId(msg.getCursorId());
                        }
                        break;

                    case CLIPBOARD:
                        handleClipboard(msg.getClipboard());
                        break;

                    case TEST_DELAY:
                        handleTestDelay(msg.getTestDelay());
                        break;

                    case MISC:
                        if (!handleMisc(msg.getMisc())) {
                            disconnectReason = msg.getMisc().hasCloseReason()
                                    ? msg.getMisc().getCloseReason()
                                    : "Cerrado por el PC";
                            running = false;
                        }
                        break;

                    case MESSAGE_BOX:
                        MessageOuterClass.MessageBox mb = msg.getMessageBox();
                        notifyStatus(mb.getTitle() + ": " + mb.getText());
                        break;

                    default:
                        break;
                }
            }
        } catch (Exception e) {
            if (running) {
                String err = e.getClass().getSimpleName() + ": " + e.getMessage();
                disconnectReason = err;
                if (listener != null) {
                    listener.onError(err);
                }
            }
        } finally {
            running = false;
            FramedStream s = stream;
            stream = null;
            if (s != null) {
                s.close();
            }
            if (listener != null) {
                listener.onDisconnected(disconnectReason);
            }
        }
    }

    private void handleSignedId(FramedStream conn, MessageOuterClass.SignedId signedId) throws IOException {
        notifyStatus("Verificando identidad y cifrando canal...");
        byte[] rawSigned = signedId.getId().toByteArray();
        if (peerSignPubKeyEd25519 != null && peerSignPubKeyEd25519.length == 32) {
            byte[] verified = RustDeskCrypto.verifySigned(rawSigned, peerSignPubKeyEd25519);
            if (verified != null) {
                Rendezvous.IdPk idPk = Rendezvous.IdPk.parseFrom(verified);
                if (loginUsername == null || loginUsername.equals(idPk.getId())) {
                    byte[] theirBoxPk = idPk.getPk().toByteArray();
                    RustDeskCrypto.KeyExchangeResult kx = RustDeskCrypto.createSymmetricKeyMsg(theirBoxPk);
                    int advertised = idPk.getKxVersion();
                    int picked = RustDeskCrypto.negotiateKxVersion(advertised);

                    MessageOuterClass.PublicKey pkMsg = MessageOuterClass.PublicKey.newBuilder()
                            .setAsymmetricValue(ByteString.copyFrom(kx.ourPublicKey))
                            .setSymmetricValue(ByteString.copyFrom(kx.sealedSymmetricKey))
                            .setKxVersion(picked)
                            .build();
                    conn.send(MessageOuterClass.Message.newBuilder().setPublicKey(pkMsg).build());

                    RustDeskCrypto.KxTranscript transcript = new RustDeskCrypto.KxTranscript(
                            kx.ourPublicKey, theirBoxPk, advertised, picked
                    );
                    conn.setCipher(RustDeskCrypto.StreamCipher.createNegotiated(
                            kx.symmetricKey, true, transcript
                    ));
                    notifyStatus("Cifrado E2E activo (kx_v" + picked + ")");
                    return;
                }
            }
        }
        // Fallback when no rendezvous key is configured (e.g. unkeyed server)
        conn.send(MessageOuterClass.Message.newBuilder()
                .setPublicKey(MessageOuterClass.PublicKey.getDefaultInstance())
                .build());
    }

    private void handleHash(FramedStream conn, MessageOuterClass.Hash hash) throws IOException {
        notifyStatus(config.password.isEmpty()
                ? "Solicitando acceso al PC..."
                : "Autenticando con contrasena...");

        byte[] pwHash = RustDeskCrypto.hashPassword(config.password, hash.getSalt(), hash.getChallenge());

        MessageOuterClass.SupportedDecoding decoding = MessageOuterClass.SupportedDecoding.newBuilder()
                .setAbilityH264(1)
                .setAbilityVp8(1)
                .setAbilityVp9(1)
                .setAbilityH265(0)
                .setAbilityAv1(0)
                .setPrefer(config.preferCodec)
                .build();

        MessageOuterClass.OptionMessage option = MessageOuterClass.OptionMessage.newBuilder()
                .setImageQuality(config.quality)
                .setDisableAudio(audioEnabled
                        ? MessageOuterClass.OptionMessage.BoolOption.No
                        : MessageOuterClass.OptionMessage.BoolOption.Yes)
                .setDisableClipboard(MessageOuterClass.OptionMessage.BoolOption.No)
                .setShowRemoteCursor(MessageOuterClass.OptionMessage.BoolOption.Yes)
                .setSupportedDecoding(decoding)
                .build();

        MessageOuterClass.LoginRequest.Builder lr = MessageOuterClass.LoginRequest.newBuilder()
                .setUsername(loginUsername)
                .setMyId("litedesk-m1092r")
                .setMyName("LiteDesk M1092R-1")
                .setMyPlatform("Android")
                .setVersion("1.4.0")
                .setSessionId(sessionId)
                .setVideoAckRequired(false)
                .setOption(option);

        if (pwHash.length > 0) {
            lr.setPassword(ByteString.copyFrom(pwHash));
        }

        conn.send(MessageOuterClass.Message.newBuilder().setLoginRequest(lr.build()).build());
    }

    private void handleLoginResponse(FramedStream conn, MessageOuterClass.LoginResponse resp) {
        if (resp.hasError()) {
            String err = resp.getError();
            notifyStatus("Respuesta del PC: " + err);
            if (listener != null) {
                listener.onError(err);
            }
            return;
        }
        if (resp.hasPeerInfo()) {
            MessageOuterClass.PeerInfo pi = resp.getPeerInfo();
            int dx = 0, dy = 0, w = 1280, h = 720;
            boolean cursorEmbedded = false;
            displayCount = Math.max(1, pi.getDisplaysCount());
            if (pi.getDisplaysCount() > 0) {
                currentDisplay = Math.max(0, Math.min(pi.getCurrentDisplay(), pi.getDisplaysCount() - 1));
                MessageOuterClass.DisplayInfo di = pi.getDisplays(currentDisplay);
                dx = di.getX();
                dy = di.getY();
                cursorEmbedded = di.getCursorEmbedded();
                if (di.getWidth() > 0 && di.getHeight() > 0) {
                    w = di.getWidth();
                    h = di.getHeight();
                }
            }
            videoDecoder.setRemoteSize(w, h);
            String peerName = !pi.getHostname().isEmpty() ? pi.getHostname() : loginUsername;
            if (listener != null) {
                listener.onConnected(peerName, dx, dy, w, h, displayCount, cursorEmbedded, conn.isSecured());
            }
            requestRefreshVideo();
        }
    }

    private void handleVideoFrame(MessageOuterClass.VideoFrame vf) {
        String mime;
        List<MessageOuterClass.EncodedVideoFrame> frames;
        switch (vf.getUnionCase()) {
            case H264S:
                mime = "video/avc";
                frames = vf.getH264S().getFramesList();
                break;
            case VP8S:
                mime = "video/x-vnd.on2.vp8";
                frames = vf.getVp8S().getFramesList();
                break;
            case VP9S:
                mime = "video/x-vnd.on2.vp9";
                frames = vf.getVp9S().getFramesList();
                break;
            default:
                if (!unsupportedCodecReported) {
                    unsupportedCodecReported = true;
                    notifyStatus("Codec no soportado recibido: " + vf.getUnionCase());
                }
                return;
        }
        for (MessageOuterClass.EncodedVideoFrame f : frames) {
            long ptsUs = f.getPts() > 0 ? f.getPts() * 1000L : System.nanoTime() / 1000L;
            videoDecoder.decodeFrame(mime, f.getData().toByteArray(), f.getKey(), ptsUs);
        }
    }

    private void handleClipboard(MessageOuterClass.Clipboard cb) {
        if (!cb.getCompress()
                && cb.getFormat() == MessageOuterClass.ClipboardFormat.Text
                && !cb.getContent().isEmpty()) {
            String text = new String(cb.getContent().toByteArray(), StandardCharsets.UTF_8);
            if (listener != null) {
                listener.onRemoteClipboard(text);
            }
        }
    }

    private void handleTestDelay(MessageOuterClass.TestDelay td) {
        if (!td.getFromClient()) {
            enqueueSend(MessageOuterClass.Message.newBuilder().setTestDelay(td).build());
            if (td.getLastDelay() > 0 && listener != null) {
                listener.onLatency(td.getLastDelay());
            }
        }
    }

    private boolean handleMisc(MessageOuterClass.Misc misc) {
        if (misc.hasCloseReason()) {
            return false;
        }
        if (misc.hasAudioFormat() && audioPlayer != null) {
            MessageOuterClass.AudioFormat af = misc.getAudioFormat();
            audioPlayer.configure(af.getSampleRate(), af.getChannels());
        }
        if (misc.hasSwitchDisplay()) {
            MessageOuterClass.SwitchDisplay sd = misc.getSwitchDisplay();
            if (sd.getWidth() > 0 && sd.getHeight() > 0) {
                videoDecoder.setRemoteSize(sd.getWidth(), sd.getHeight());
                if (listener != null) {
                    listener.onResolutionChanged(
                            sd.getX(), sd.getY(), sd.getWidth(), sd.getHeight(), sd.getCursorEmbedded());
                }
            }
        }
        return true;
    }

    private void notifyStatus(String msg) {
        if (listener != null) {
            listener.onStatus(msg);
        }
    }
}
