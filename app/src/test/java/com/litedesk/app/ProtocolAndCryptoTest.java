package com.litedesk.app;

import com.iwebpp.crypto.TweetNaclFast;
import com.litedesk.app.crypto.Blake2b;
import com.litedesk.app.crypto.RustDeskCrypto;
import com.litedesk.app.data.SavedSessionStore;
import com.litedesk.app.data.SavedSessionStore.SavedSession;
import com.litedesk.app.protocol.BytesCodec;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import hbb.MessageOuterClass;

import static org.junit.Assert.*;

public class ProtocolAndCryptoTest {

    @Test
    public void testBytesCodecAllHeaderSizes() throws Exception {
        int[] sizes = {0, 1, 44, 0x3F, 0x40, 0x3FFF, 0x4000, 0x10000};
        for (int size : sizes) {
            byte[] payload = new byte[size];
            for (int i = 0; i < size; i++) {
                payload[i] = (byte) (i * 31 + 7);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            BytesCodec.writeFrame(baos, payload);
            byte[] wire = baos.toByteArray();
            if (size <= 0x3F) assertEquals(size + 1, wire.length);
            else if (size <= 0x3FFF) assertEquals(size + 2, wire.length);
            else if (size <= 0x3FFFFF) assertEquals(size + 3, wire.length);

            byte[] decoded = BytesCodec.readFrame(new ByteArrayInputStream(wire));
            assertArrayEquals(payload, decoded);
        }
    }

    @Test
    public void testBytesCodecRealRustDeskHashFrame() throws Exception {
        MessageOuterClass.Message synthetic = MessageOuterClass.Message.newBuilder()
                .setHash(MessageOuterClass.Hash.newBuilder()
                        .setSalt("examplesalt1234567890abcdef12345")
                        .setChallenge("chal99")
                        .build())
                .build();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        BytesCodec.writeFrame(baos, synthetic.toByteArray());
        byte[] payload = BytesCodec.readFrame(new ByteArrayInputStream(baos.toByteArray()));
        MessageOuterClass.Message msg = MessageOuterClass.Message.parseFrom(payload);
        assertTrue(msg.hasHash());
        assertEquals("examplesalt1234567890abcdef12345", msg.getHash().getSalt());
        assertEquals("chal99", msg.getHash().getChallenge());
    }

    @Test
    public void testBlake2bRfc7693Vectors() {
        // RFC 7693 BLAKE2b-512("abc")
        Blake2b b = new Blake2b(64, null);
        b.update("abc".getBytes(StandardCharsets.US_ASCII));
        assertEquals(
                "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d1"
                        + "7d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923",
                bytesToHex(b.digest())
        );

        // BLAKE2b-256("") unkeyed
        Blake2b b2 = new Blake2b(32, null);
        assertEquals(
                "0e5751c026e543b2e8ab2eb06099daa1d1e5df47778f7787faab45cdf12fe3a8",
                bytesToHex(b2.digest())
        );
    }

    @Test
    public void testKeyExchangeAndStreamCipherV0AndV1() {
        TweetNaclFast.Box.KeyPair serverKp = TweetNaclFast.Box.keyPair();
        RustDeskCrypto.KeyExchangeResult kx = RustDeskCrypto.createSymmetricKeyMsg(serverKp.getPublicKey());

        // Server unseals symmetric key
        TweetNaclFast.Box serverBox = new TweetNaclFast.Box(kx.ourPublicKey, serverKp.getSecretKey());
        byte[] serverSymKey = serverBox.open(kx.sealedSymmetricKey, new byte[24]);
        assertNotNull(serverSymKey);
        assertArrayEquals(kx.symmetricKey, serverSymKey);

        // kx_version = 0
        RustDeskCrypto.StreamCipher c0 = new RustDeskCrypto.StreamCipher(kx.symmetricKey);
        RustDeskCrypto.StreamCipher s0 = new RustDeskCrypto.StreamCipher(serverSymKey);
        byte[] pt = "hello rustdesk v0".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(pt, s0.decrypt(c0.encrypt(pt)));
        assertArrayEquals(pt, c0.decrypt(s0.encrypt(pt)));

        // kx_version = 1 (split directional subkeys)
        RustDeskCrypto.KxTranscript t = new RustDeskCrypto.KxTranscript(
                kx.ourPublicKey, serverKp.getPublicKey(), 1, 1
        );
        RustDeskCrypto.StreamCipher c1 = RustDeskCrypto.StreamCipher.createNegotiated(kx.symmetricKey, true, t);
        RustDeskCrypto.StreamCipher s1 = RustDeskCrypto.StreamCipher.createNegotiated(serverSymKey, false, t);
        byte[] pt1 = "hello rustdesk v1 split".getBytes(StandardCharsets.UTF_8);
        byte[] ct1 = c1.encrypt(pt1);
        assertArrayEquals(pt1, s1.decrypt(ct1));
        byte[] pt2 = "server to client".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(pt2, c1.decrypt(s1.encrypt(pt2)));

        // Empty/1-byte keepalive bypass matches tcp.rs
        byte[] keepalive = new byte[]{0};
        assertArrayEquals(keepalive, s1.decrypt(keepalive));
    }

    @Test
    public void testEd25519VerifyAndPasswordHash() {
        TweetNaclFast.Signature.KeyPair kp = TweetNaclFast.Signature.keyPair();
        byte[] msg = "signed-id-pk".getBytes(StandardCharsets.UTF_8);
        byte[] signed = new TweetNaclFast.Signature(null, kp.getSecretKey()).sign(msg);
        byte[] opened = RustDeskCrypto.verifySigned(signed, kp.getPublicKey());
        assertArrayEquals(msg, opened);

        // Tampered byte must fail
        byte[] tampered = Arrays.copyOf(signed, signed.length);
        tampered[0] ^= 0x01;
        assertNull(RustDeskCrypto.verifySigned(tampered, kp.getPublicKey()));

        byte[] pwHash = RustDeskCrypto.hashPassword("secret", "salt123", "chal456");
        assertEquals(32, pwHash.length);
        assertEquals(0, RustDeskCrypto.hashPassword("", "salt123", "chal456").length);
    }

    @Test
    public void testSplitAnnexBNals() {
        byte[] stream = new byte[]{
                0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1e,
                0, 0, 0, 1, 0x68, (byte) 0xce, 0x3c, (byte) 0x80,
                0, 0, 0, 1, 0x65, (byte) 0x88, (byte) 0x84
        };
        java.util.List<byte[]> nals = com.litedesk.app.video.VideoDecoder.splitAnnexBNals(stream);
        assertEquals(3, nals.size());
        assertEquals(0x67, nals.get(0)[4] & 0xFF);
        assertEquals(0x68, nals.get(1)[4] & 0xFF);
        assertEquals(0x65, nals.get(2)[4] & 0xFF);
    }

    @Test
    public void testInputProtocolMasksAndMapping() {
        assertEquals(9, com.litedesk.app.protocol.InputProtocol.mouseMask(
                com.litedesk.app.protocol.InputProtocol.MOUSE_BUTTON_LEFT,
                com.litedesk.app.protocol.InputProtocol.MOUSE_TYPE_DOWN));
        assertEquals(10, com.litedesk.app.protocol.InputProtocol.mouseMask(
                com.litedesk.app.protocol.InputProtocol.MOUSE_BUTTON_LEFT,
                com.litedesk.app.protocol.InputProtocol.MOUSE_TYPE_UP));
        assertEquals(17, com.litedesk.app.protocol.InputProtocol.mouseMask(
                com.litedesk.app.protocol.InputProtocol.MOUSE_BUTTON_RIGHT,
                com.litedesk.app.protocol.InputProtocol.MOUSE_TYPE_DOWN));
        assertEquals(18, com.litedesk.app.protocol.InputProtocol.mouseMask(
                com.litedesk.app.protocol.InputProtocol.MOUSE_BUTTON_RIGHT,
                com.litedesk.app.protocol.InputProtocol.MOUSE_TYPE_UP));

        int[] center = com.litedesk.app.protocol.InputProtocol.mapSurfaceToRemote(
                640f, 360f, 1280, 720, 100, 50, 1366, 768);
        assertEquals(100 + 683, center[0]);
        assertEquals(50 + 384, center[1]);

        MessageOuterClass.Message seq = com.litedesk.app.protocol.InputProtocol.buildTextSeq("hola ñ");
        assertTrue(seq.hasKeyEvent());
        assertEquals("hola ñ", seq.getKeyEvent().getSeq());
        assertEquals(MessageOuterClass.KeyboardMode.Legacy, seq.getKeyEvent().getMode());
    }

    @Test
    public void testConcentusOpusDecoderAndRendezvousHelpers() throws Exception {
        // Pure-Java Concentus Opus decoder must decode RFC 6716 3-byte silence frame at 48kHz stereo
        io.github.jaredmdobson.OpusDecoder dec = new io.github.jaredmdobson.OpusDecoder(48000, 2);
        byte[] silenceOpus = new byte[]{(byte) 0xF8, (byte) 0xFF, (byte) 0xFE};
        short[] pcm = new short[5760 * 2];
        int decodedSamples = dec.decode(silenceOpus, 0, silenceOpus.length, pcm, 0, 5760, false);
        assertEquals(960, decodedSamples); // 20ms @ 48kHz = 960 samples/channel

        // Rendezvous address detection and RS_PUB_KEY Base64 decoding
        assertTrue(com.litedesk.app.protocol.RendezvousClient.isDirectAddress("192.168.1.50:21118"));
        assertTrue(com.litedesk.app.protocol.RendezvousClient.isDirectAddress("192.168.1.50"));
        assertFalse(com.litedesk.app.protocol.RendezvousClient.isDirectAddress("123 456 789"));
        assertFalse(com.litedesk.app.protocol.RendezvousClient.isDirectAddress("987654321"));
        assertEquals("123456789", com.litedesk.app.protocol.RendezvousClient.normalizePeerId("123 456 789"));

        byte[] rsKey = com.litedesk.app.protocol.RendezvousClient.decodeBase64Key(
                com.litedesk.app.protocol.RendezvousClient.DEFAULT_RS_PUB_KEY);
        assertNotNull(rsKey);
        assertEquals(32, rsKey.length);
    }

    @Test
    public void testCursorCoordinateProjectionAndProto() throws Exception {
        // Round-trip projection on a 1366x768 display offset at (100, 50) mapped onto 1280x720 SurfaceView
        float[] origin = com.litedesk.app.protocol.InputProtocol.mapRemoteToSurface(
                100, 50, 1280, 720, 100, 50, 1366, 768);
        assertNotNull(origin);
        assertEquals(0f, origin[0], 0.01f);
        assertEquals(0f, origin[1], 0.01f);

        float[] bottomRight = com.litedesk.app.protocol.InputProtocol.mapRemoteToSurface(
                100 + 1365, 50 + 767, 1280, 720, 100, 50, 1366, 768);
        assertNotNull(bottomRight);
        assertEquals(1280f, bottomRight[0], 0.01f);
        assertEquals(720f, bottomRight[1], 0.01f);

        float[] mid = com.litedesk.app.protocol.InputProtocol.mapRemoteToSurface(
                100 + 683, 50 + 384, 1280, 720, 100, 50, 1366, 768);
        assertNotNull(mid);
        assertEquals(640.47f, mid[0], 1.0f);
        assertEquals(360.47f, mid[1], 1.0f);

        // Cursor on another monitor must return null so overlay hides cleanly
        assertNull(com.litedesk.app.protocol.InputProtocol.mapRemoteToSurface(
                50, 50, 1280, 720, 100, 50, 1366, 768));
        assertNull(com.litedesk.app.protocol.InputProtocol.mapRemoteToSurface(
                100 + 1366, 50, 1280, 720, 100, 50, 1366, 768));

        // Verify CursorPosition protobuf round-trip
        MessageOuterClass.Message cpMsg = MessageOuterClass.Message.newBuilder()
                .setCursorPosition(MessageOuterClass.CursorPosition.newBuilder().setX(420).setY(315).build())
                .build();
        MessageOuterClass.Message parsed = MessageOuterClass.Message.parseFrom(cpMsg.toByteArray());
        assertEquals(MessageOuterClass.Message.UnionCase.CURSOR_POSITION, parsed.getUnionCase());
        assertEquals(420, parsed.getCursorPosition().getX());
        assertEquals(315, parsed.getCursorPosition().getY());

        // Verify PC-faithful cursor scale factor
        assertEquals(1280f / 1366f,
                com.litedesk.app.video.CursorOverlayView.computeCursorScale(1280, 720, 1366, 768),
                0.005f);
        assertEquals(0.55f,
                com.litedesk.app.video.CursorOverlayView.computeCursorScale(640, 360, 3840, 2160),
                0.001f);
    }

    @Test
    public void testSavedSessionStoreAndShiftModifiers() {
        List<SavedSession> list = new ArrayList<SavedSession>();
        list = SavedSessionStore.upsertList(list, new SavedSession(
                "192.168.1.50:21118", "desktop-pc", "pass|with:chars\n123",
                1, 2, true, "", "", "", 1000L
        ), 10);
        list = SavedSessionStore.upsertList(list, new SavedSession(
                "123 456 789", "oficina", "miClave99",
                2, 4, false, "rs-ny.rustdesk.com", "", "", 2000L
        ), 10);
        // Re-connecting to ID without spaces should deduplicate cleanly
        list = SavedSessionStore.upsertList(list, new SavedSession(
                "123456789", "", "nuevaClave",
                2, 4, true, "rs-ny.rustdesk.com", "", "", 3000L
        ), 10);

        String wire = SavedSessionStore.serialize(list);
        List<SavedSession> parsed = SavedSessionStore.deserialize(wire);
        assertEquals(2, parsed.size());
        assertEquals("123456789", parsed.get(0).target);
        assertEquals("oficina", parsed.get(0).label);
        assertEquals("nuevaClave", parsed.get(0).password);
        assertTrue(parsed.get(0).audio);
        assertEquals("pass|with:chars\n123", parsed.get(1).password);

        List<MessageOuterClass.ControlKey> shiftOnly =
                Collections.singletonList(MessageOuterClass.ControlKey.Shift);
        MessageOuterClass.Message wheelShift =
                com.litedesk.app.protocol.InputProtocol.buildMouseWheel(0, 1, shiftOnly);
        assertEquals(MessageOuterClass.ControlKey.Shift, wheelShift.getMouseEvent().getModifiers(0));

        // Verify renaming preserves password/credentials and prevents automatic hostname overwrite
        list = SavedSessionStore.renameInList(list, "123456789", "PC Oficina");
        assertEquals("PC Oficina", list.get(0).label);
        assertTrue(list.get(0).customLabel);
        assertEquals("nuevaClave", list.get(0).password);
        list = SavedSessionStore.upsertList(list, new SavedSession(
                "123 456 789", "", "nuevaClave",
                2, 4, true, "rs-ny.rustdesk.com", "", "", 4000L
        ), 10);
        assertEquals("PC Oficina", list.get(0).label);
        assertTrue(list.get(0).customLabel);
    }

    @Test
    public void testFourFingerZoomViewportAndTouchMapping() {
        com.litedesk.app.video.ZoomViewport zv = new com.litedesk.app.video.ZoomViewport();
        zv.setBounds(1280, 800, 1366, 768);
        assertEquals(1.0f, zv.getScale(), 0.001f);
        assertFalse(zv.isZoomed());
        assertEquals(1280, zv.getViewW());
        assertEquals(720, zv.getViewH());
        assertEquals(0, zv.getViewLeft());
        assertEquals(40, zv.getViewTop());

        // Spread 4 fingers outwards from center (640, 400): radius 100 -> 130 => zoom ~1.3x
        zv.applyFourFingerTransform(640f, 400f, 100f, 640f, 400f, 130f);
        assertTrue(zv.isZoomed());
        assertEquals(1.3f, zv.getScale(), 0.02f);
        assertEquals(Math.round(1280f * 1.3f), zv.getViewW());

        // Touch at exact center (640, 400) after zooming around center must map back to PC center
        float localX = zv.toSurfaceLocalX(640f);
        float localY = zv.toSurfaceLocalY(400f);
        int[] rc = com.litedesk.app.protocol.InputProtocol.mapSurfaceToRemote(
                localX, localY, zv.getViewW(), zv.getViewH(), 0, 0, 1366, 768);
        assertTrue(Math.abs(rc[0] - 683) <= 2);
        assertTrue(Math.abs(rc[1] - 384) <= 2);

        zv.reset();
        assertEquals(1.0f, zv.getScale(), 0.001f);
        assertEquals(0, zv.getViewLeft());
        assertEquals(40, zv.getViewTop());
    }

    private static byte[] hexToBytes(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static String bytesToHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xFF));
        }
        return sb.toString();
    }
}
