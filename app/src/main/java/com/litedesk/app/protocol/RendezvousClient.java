package com.litedesk.app.protocol;

import com.litedesk.app.crypto.RustDeskCrypto;

import java.io.IOException;
import java.util.UUID;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

/**
 * RustDesk Rendezvous (hbbs:21116) + Relay (hbbr:21117) client for connecting
 * via 9-digit RustDesk IDs across NAT/Internet with end-to-end encryption.
 */
public final class RendezvousClient {

    public static final String DEFAULT_ID_SERVER = "rs-ny.rustdesk.com";
    public static final String DEFAULT_RS_PUB_KEY = "OeVuKk5nlHiXp+APNn0Y3pC1Iwpwn44JGqrQCsWqmBw=";
    public static final int DEFAULT_RENDEZVOUS_PORT = 21116;
    public static final int DEFAULT_RELAY_PORT = 21117;

    public interface StatusCallback {
        void onStatus(String status);
    }

    public static final class RelayConnection {
        public final FramedStream stream;
        public final byte[] peerSignPubKeyEd25519;
        public final String peerId;
        public final String relayHost;

        public RelayConnection(FramedStream stream, byte[] peerSignPubKeyEd25519, String peerId, String relayHost) {
            this.stream = stream;
            this.peerSignPubKeyEd25519 = peerSignPubKeyEd25519;
            this.peerId = peerId;
            this.relayHost = relayHost;
        }
    }

    private RendezvousClient() {
    }

    /**
     * Returns true if target looks like a direct IPv4/domain:port address rather than a RustDesk ID.
     */
    public static boolean isDirectAddress(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.contains(":")) return true;
        if (s.contains(".")) return true;
        return false;
    }

    public static String normalizePeerId(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("\\s+", "");
    }

    public static byte[] decodeBase64Key(String b64) {
        if (b64 == null || b64.trim().isEmpty()) return null;
        return decodeBase64Pure(b64.trim());
    }

    /**
     * Connects to a remote peer by RustDesk ID through Rendezvous + Relay server.
     */
    public static RelayConnection connectById(
            String rawPeerId,
            String customIdServer,
            String customRelayServer,
            String customKeyBase64,
            StatusCallback cb
    ) throws IOException {
        String peerId = normalizePeerId(rawPeerId);
        if (peerId.isEmpty()) {
            throw new IOException("ID de RustDesk vacio");
        }

        String idServerSpec = (customIdServer != null && !customIdServer.trim().isEmpty())
                ? customIdServer.trim()
                : DEFAULT_ID_SERVER;
        String keyStr = (customKeyBase64 != null && !customKeyBase64.trim().isEmpty())
                ? customKeyBase64.trim()
                : (idServerSpec.equals(DEFAULT_ID_SERVER) ? DEFAULT_RS_PUB_KEY : "");
        byte[] rsPubKey = decodeBase64Key(keyStr);

        String[] idHostPort = splitHostPort(idServerSpec, DEFAULT_RENDEZVOUS_PORT);
        String idHost = idHostPort[0];
        int idPort = Integer.parseInt(idHostPort[1]);

        notify(cb, "Consultando ID " + peerId + " en " + idHost + ":" + idPort + "...");

        byte[] signedIdPk = null;
        String relayServer = (customRelayServer != null) ? customRelayServer.trim() : "";
        String presetUuid = "";

        FramedStream punchSock = new FramedStream(idHost, idPort, 8000);
        try {
            punchSock.setSoTimeout(10000);
            Rendezvous.PunchHoleRequest phr = Rendezvous.PunchHoleRequest.newBuilder()
                    .setId(peerId)
                    .setNatType(Rendezvous.NatType.SYMMETRIC)
                    .setLicenceKey(keyStr)
                    .setConnType(Rendezvous.ConnType.DEFAULT_CONN)
                    .setVersion("1.4.0")
                    .setForceRelay(true)
                    .build();
            punchSock.sendRendezvous(Rendezvous.RendezvousMessage.newBuilder()
                    .setPunchHoleRequest(phr).build());

            Rendezvous.RendezvousMessage resp = receiveNonKeyExchange(punchSock);
            if (resp.hasPunchHoleResponse()) {
                Rendezvous.PunchHoleResponse ph = resp.getPunchHoleResponse();
                if (ph.getSocketAddr().isEmpty()) {
                    if (!ph.getOtherFailure().isEmpty()) {
                        throw new IOException(ph.getOtherFailure());
                    }
                    switch (ph.getFailure()) {
                        case ID_NOT_EXIST:
                            throw new IOException("El ID " + peerId + " no existe en el servidor");
                        case OFFLINE:
                            throw new IOException("El equipo " + peerId + " esta desconectado (offline)");
                        case LICENSE_MISMATCH:
                            throw new IOException("Clave publica (Key) del servidor incorrecta");
                        default:
                            throw new IOException("Fallo en servidor ID: " + ph.getFailure());
                    }
                }
                if (!ph.getPk().isEmpty()) {
                    signedIdPk = ph.getPk().toByteArray();
                }
                if (relayServer.isEmpty() && !ph.getRelayServer().isEmpty()) {
                    relayServer = ph.getRelayServer();
                }
            } else if (resp.hasRelayResponse()) {
                Rendezvous.RelayResponse rr = resp.getRelayResponse();
                if (!rr.getRefuseReason().isEmpty()) {
                    throw new IOException("Relay rechazado: " + rr.getRefuseReason());
                }
                if (rr.hasPk() && !rr.getPk().isEmpty()) {
                    signedIdPk = rr.getPk().toByteArray();
                }
                if (relayServer.isEmpty() && !rr.getRelayServer().isEmpty()) {
                    relayServer = rr.getRelayServer();
                }
                if (!rr.getUuid().isEmpty()) {
                    presetUuid = rr.getUuid();
                }
            } else {
                throw new IOException("Respuesta inesperada del servidor ID: " + resp.getUnionCase());
            }
        } finally {
            punchSock.close();
        }

        if (relayServer.isEmpty()) {
            relayServer = idHost;
        }

        // Verify signed peer public key against Rendezvous server public key
        byte[] peerSignPubKey = null;
        if (signedIdPk != null && rsPubKey != null && rsPubKey.length == 32) {
            byte[] opened = RustDeskCrypto.verifySigned(signedIdPk, rsPubKey);
            if (opened != null) {
                Rendezvous.IdPk idPk = Rendezvous.IdPk.parseFrom(opened);
                if (peerId.equals(idPk.getId()) && idPk.getPk().size() == 32) {
                    peerSignPubKey = idPk.getPk().toByteArray();
                }
            }
        }

        String uuid = presetUuid;
        if (uuid.isEmpty()) {
            uuid = UUID.randomUUID().toString();
            notify(cb, "Solicitando tunel Relay en " + idHost + "...");
            FramedStream reqRelaySock = new FramedStream(idHost, idPort, 8000);
            try {
                reqRelaySock.setSoTimeout(10000);
                Rendezvous.RequestRelay rr = Rendezvous.RequestRelay.newBuilder()
                        .setId(peerId)
                        .setUuid(uuid)
                        .setRelayServer(relayServer)
                        .setSecure(peerSignPubKey != null)
                        .setLicenceKey(keyStr)
                        .setConnType(Rendezvous.ConnType.DEFAULT_CONN)
                        .build();
                reqRelaySock.sendRendezvous(Rendezvous.RendezvousMessage.newBuilder()
                        .setRequestRelay(rr).build());

                Rendezvous.RendezvousMessage rResp = receiveNonKeyExchange(reqRelaySock);
                if (rResp.hasRelayResponse()) {
                    Rendezvous.RelayResponse res = rResp.getRelayResponse();
                    if (!res.getRefuseReason().isEmpty()) {
                        throw new IOException("Relay rechazado: " + res.getRefuseReason());
                    }
                    if (!res.getRelayServer().isEmpty()) {
                        relayServer = res.getRelayServer();
                    }
                }
            } finally {
                reqRelaySock.close();
            }
        }

        String[] relayHostPort = splitHostPort(relayServer, DEFAULT_RELAY_PORT);
        String rHost = relayHostPort[0];
        int rPort = Integer.parseInt(relayHostPort[1]);

        notify(cb, "Conectando al Relay " + rHost + ":" + rPort + "...");
        FramedStream relayConn = new FramedStream(rHost, rPort, 8000);
        try {
            Rendezvous.RequestRelay bind = Rendezvous.RequestRelay.newBuilder()
                    .setId(peerId)
                    .setUuid(uuid)
                    .setLicenceKey(keyStr)
                    .setConnType(Rendezvous.ConnType.DEFAULT_CONN)
                    .build();
            relayConn.sendRendezvous(Rendezvous.RendezvousMessage.newBuilder()
                    .setRequestRelay(bind).build());
            return new RelayConnection(relayConn, peerSignPubKey, peerId, rHost + ":" + rPort);
        } catch (IOException e) {
            relayConn.close();
            throw e;
        }
    }

    private static Rendezvous.RendezvousMessage receiveNonKeyExchange(FramedStream sock) throws IOException {
        for (int i = 0; i < 4; i++) {
            Rendezvous.RendezvousMessage msg = sock.receiveRendezvous();
            if (!msg.hasKeyExchange()) {
                return msg;
            }
        }
        throw new IOException("No se recibio respuesta valida del servidor Rendezvous");
    }

    public static String[] splitHostPort(String spec, int defaultPort) {
        int colon = spec.lastIndexOf(':');
        if (colon > 0 && colon < spec.length() - 1 && !spec.endsWith("]")) {
            try {
                int p = Integer.parseInt(spec.substring(colon + 1));
                return new String[]{spec.substring(0, colon), String.valueOf(p)};
            } catch (NumberFormatException ignored) {
            }
        }
        return new String[]{spec, String.valueOf(defaultPort)};
    }

    private static void notify(StatusCallback cb, String msg) {
        if (cb != null) cb.onStatus(msg);
    }

    /**
     * Pure Java Base64 decoder (works identically in Android API 19 and JVM JUnit tests).
     */
    private static byte[] decodeBase64Pure(String s) {
        String clean = s.replaceAll("\\s+", "");
        int len = clean.length();
        if (len == 0 || (len % 4) != 0) return null;
        int pad = 0;
        if (clean.endsWith("==")) pad = 2;
        else if (clean.endsWith("=")) pad = 1;
        int outLen = (len / 4) * 3 - pad;
        byte[] out = new byte[outLen];
        int o = 0;
        for (int i = 0; i < len; i += 4) {
            int c0 = b64Val(clean.charAt(i));
            int c1 = b64Val(clean.charAt(i + 1));
            int c2 = clean.charAt(i + 2) == '=' ? 0 : b64Val(clean.charAt(i + 2));
            int c3 = clean.charAt(i + 3) == '=' ? 0 : b64Val(clean.charAt(i + 3));
            if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) return null;
            int v = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
            if (o < outLen) out[o++] = (byte) ((v >>> 16) & 0xFF);
            if (o < outLen) out[o++] = (byte) ((v >>> 8) & 0xFF);
            if (o < outLen) out[o++] = (byte) (v & 0xFF);
        }
        return out;
    }

    private static int b64Val(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+' || c == '-') return 62;
        if (c == '/' || c == '_') return 63;
        return -1;
    }
}
