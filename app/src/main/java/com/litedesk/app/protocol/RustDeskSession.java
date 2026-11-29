package com.litedesk.app.protocol;

import com.google.protobuf.ByteString;
import com.litedesk.app.crypto.RustDeskCrypto;
import com.litedesk.app.video.VideoDecoder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

/**
 * RustDesk client session controller supporting:
 *  - Direct IP TCP connections (port 21118)
 *  - Encrypted SignedId / PublicKey handshake (kx_version 0 and 1)
 *  - Hash challenge-response password authentication
 *  - Hardware MediaCodec video decoding (H.264, VP8, VP9)
 *  - Strict FIFO MouseEvent, KeyEvent, SwitchDisplay, and TestDelay handling
 */
public class RustDeskSession {

    public interface Listener {
        void onStatus(String status);
        void onConnected(String peerName, int displayX, int displayY, int width, int height, int displayCount);
        void onResolutionChanged(int displayX, int displayY, int width, int height);
        void onLatency(long rttMs);
        void onError(String error);
        void onDisconnected(String reason);
    }

    public static final class Config {
        public final String host;
        public final int port;
        public final String password;
        public final MessageOuterClass.ImageQuality quality;
        public final MessageOuterClass.SupportedDecoding.PreferCodec preferCodec;
        public final byte[] peerSignPubKeyEd25519;
        public final String expectedPeerId;

        public Config(
                String host,
                int port,
                String password,
                MessageOuterClass.ImageQuality quality,
                MessageOuterClass.SupportedDecoding.PreferCodec preferCodec
        ) {
            this(host, port, password, quality, preferCodec, null, null);
        }

        public Config(
                String host,
                int port,
                String password,
                MessageOuterClass.ImageQuality quality,
                MessageOuterClass.SupportedDecoding.PreferCodec preferCodec,
                byte[] peerSignPubKeyEd25519,
                String expectedPeerId
        ) {
            this.host = host;
            this.port = port;
            this.password = password == null ? "" : password;
            this.quality = quality == null ? MessageOuterClass.ImageQuality.Balanced : quality;
            this.preferCodec = preferCodec == null
                    ? MessageOuterClass.SupportedDecoding.PreferCodec.H264 : preferCodec;
            this.peerSignPubKeyEd25519 = peerSignPubKeyEd25519;
            this.expectedPeerId = expectedPeerId;
        }
    }

    private final Config config;
    private final VideoDecoder videoDecoder;
    private final Listener listener;
    private final long sessionId = Math.abs(new Random().nextLong());
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor();

    private volatile boolean running = false;
    private volatile FramedStream stream;
    private Thread ioThread;
    private boolean unsupportedCodecReported = false;
    private int currentDisplay = 0;
    private int displayCount = 1;

    public RustDeskSession(Config config, VideoDecoder videoDecoder, Listener listener) {
        this.config = config;
        this.videoDecoder = videoDecoder;
        this.listener = listener;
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

    public void sendMouseWheel(int dx, int dy) {
        enqueueSend(InputProtocol.buildMouseWheel(dx, dy));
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
            notifyStatus("Conectando TCP a " + config.host + ":" + config.port + "...");
            FramedStream conn = new FramedStream(config.host, config.port, 7000);
            this.stream = conn;
            notifyStatus("TCP abierto. Esperando handshake de RustDesk...");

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
                        handleLoginResponse(msg.getLoginResponse());
                        break;

                    case VIDEO_FRAME:
                        handleVideoFrame(msg.getVideoFrame());
                        break;

                    case TEST_DELAY:
                        handleTestDelay(conn, msg.getTestDelay());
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
        notifyStatus("Recibido SignedId. Negociando cifrado...");
        byte[] rawSigned = signedId.getId().toByteArray();
        if (config.peerSignPubKeyEd25519 != null && config.peerSignPubKeyEd25519.length == 32) {
            byte[] verified = RustDeskCrypto.verifySigned(rawSigned, config.peerSignPubKeyEd25519);
            if (verified != null) {
                Rendezvous.IdPk idPk = Rendezvous.IdPk.parseFrom(verified);
                if (config.expectedPeerId == null || config.expectedPeerId.equals(idPk.getId())) {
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
                    notifyStatus("Cifrado extremo a extremo activo (kx_v" + picked + ")");
                    return;
                }
            }
        }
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
                .setDisableAudio(MessageOuterClass.OptionMessage.BoolOption.Yes)
                .setDisableClipboard(MessageOuterClass.OptionMessage.BoolOption.Yes)
                .setShowRemoteCursor(MessageOuterClass.OptionMessage.BoolOption.Yes)
                .setSupportedDecoding(decoding)
                .build();

        String targetUser = config.expectedPeerId != null
                ? config.expectedPeerId
                : config.host;

        MessageOuterClass.LoginRequest.Builder lr = MessageOuterClass.LoginRequest.newBuilder()
                .setUsername(targetUser)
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

    private void handleLoginResponse(MessageOuterClass.LoginResponse resp) {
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
            displayCount = Math.max(1, pi.getDisplaysCount());
            if (pi.getDisplaysCount() > 0) {
                currentDisplay = Math.max(0, Math.min(pi.getCurrentDisplay(), pi.getDisplaysCount() - 1));
                MessageOuterClass.DisplayInfo di = pi.getDisplays(currentDisplay);
                dx = di.getX();
                dy = di.getY();
                if (di.getWidth() > 0 && di.getHeight() > 0) {
                    w = di.getWidth();
                    h = di.getHeight();
                }
            }
            videoDecoder.setRemoteSize(w, h);
            String peerName = !pi.getHostname().isEmpty() ? pi.getHostname() : config.host;
            if (listener != null) {
                listener.onConnected(peerName, dx, dy, w, h, displayCount);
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

    private void handleTestDelay(FramedStream conn, MessageOuterClass.TestDelay td) throws IOException {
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
        if (misc.hasSwitchDisplay()) {
            MessageOuterClass.SwitchDisplay sd = misc.getSwitchDisplay();
            if (sd.getWidth() > 0 && sd.getHeight() > 0) {
                videoDecoder.setRemoteSize(sd.getWidth(), sd.getHeight());
                if (listener != null) {
                    listener.onResolutionChanged(sd.getX(), sd.getY(), sd.getWidth(), sd.getHeight());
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
