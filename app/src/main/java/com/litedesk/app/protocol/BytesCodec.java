package com.litedesk.app.protocol;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Exact Java implementation of RustDesk's hbb_common::bytes_codec::BytesCodec.
 *
 * Frame header is 1..4 bytes little-endian:
 *   headLen = (b0 & 0x03) + 1
 *   payloadLen = headerUint32LE >>> 2
 */
public final class BytesCodec {

    public static final int MAX_FRAME_LENGTH = 0x3FFF_FFFF;
    public static final int DEFAULT_MAX_PACKET_LENGTH = 32 * 1024 * 1024; // 32 MB safety cap

    private BytesCodec() {
    }

    public static byte[] encodeHeader(int len) throws IOException {
        if (len < 0 || len > MAX_FRAME_LENGTH) {
            throw new IOException("Frame length out of range: " + len);
        }
        if (len <= 0x3F) {
            return new byte[]{(byte) (len << 2)};
        } else if (len <= 0x3FFF) {
            int h = (len << 2) | 0x01;
            return new byte[]{(byte) (h & 0xFF), (byte) ((h >>> 8) & 0xFF)};
        } else if (len <= 0x3FFFFF) {
            int h = (len << 2) | 0x02;
            return new byte[]{
                    (byte) (h & 0xFF),
                    (byte) ((h >>> 8) & 0xFF),
                    (byte) ((h >>> 16) & 0xFF)
            };
        } else {
            int h = (len << 2) | 0x03;
            return new byte[]{
                    (byte) (h & 0xFF),
                    (byte) ((h >>> 8) & 0xFF),
                    (byte) ((h >>> 16) & 0xFF),
                    (byte) ((h >>> 24) & 0xFF)
            };
        }
    }

    public static void writeFrame(OutputStream out, byte[] payload) throws IOException {
        byte[] header = encodeHeader(payload.length);
        out.write(header);
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    public static byte[] readFrame(InputStream in) throws IOException {
        return readFrame(in, DEFAULT_MAX_PACKET_LENGTH);
    }

    public static byte[] readFrame(InputStream in, int maxPacketLength) throws IOException {
        int b0 = in.read();
        if (b0 < 0) {
            throw new EOFException("Stream closed while reading frame header");
        }
        int headLen = (b0 & 0x03) + 1;
        int raw = b0 & 0xFF;
        for (int i = 1; i < headLen; i++) {
            int bi = in.read();
            if (bi < 0) {
                throw new EOFException("Stream closed mid-header");
            }
            raw |= (bi & 0xFF) << (8 * i);
        }
        int len = raw >>> 2;
        if (len > maxPacketLength) {
            throw new IOException("Packet too large: " + len);
        }
        byte[] payload = new byte[len];
        readFully(in, payload, 0, len);
        return payload;
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int pos = 0;
        while (pos < len) {
            int n = in.read(buf, off + pos, len - pos);
            if (n < 0) {
                throw new EOFException("Stream closed while reading frame body (" + pos + "/" + len + ")");
            }
            pos += n;
        }
    }
}
