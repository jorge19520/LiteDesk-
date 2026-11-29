package com.litedesk.app.protocol;

import com.litedesk.app.crypto.RustDeskCrypto;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

/**
 * Framed TCP stream compatible with RustDesk's hbb_common::tcp::FramedStream.
 */
public class FramedStream {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Object sendLock = new Object();
    private volatile RustDeskCrypto.StreamCipher cipher;

    public FramedStream(String host, int port, int connectTimeoutMs) throws IOException {
        this.socket = new Socket();
        this.socket.setTcpNoDelay(true);
        this.socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
        this.in = new BufferedInputStream(socket.getInputStream(), 65536);
        this.out = new BufferedOutputStream(socket.getOutputStream(), 16384);
    }

    public void setSoTimeout(int timeoutMs) throws IOException {
        this.socket.setSoTimeout(timeoutMs);
    }

    public void setCipher(RustDeskCrypto.StreamCipher cipher) {
        this.cipher = cipher;
    }

    public boolean isSecured() {
        return cipher != null;
    }

    public void send(MessageOuterClass.Message msg) throws IOException {
        sendRaw(msg.toByteArray());
    }

    public void sendRendezvous(Rendezvous.RendezvousMessage msg) throws IOException {
        sendRaw(msg.toByteArray());
    }

    public void sendRaw(byte[] payload) throws IOException {
        synchronized (sendLock) {
            byte[] toSend = payload;
            RustDeskCrypto.StreamCipher c = this.cipher;
            if (c != null) {
                toSend = c.encrypt(payload);
            }
            BytesCodec.writeFrame(out, toSend);
        }
    }

    public byte[] receiveRaw() throws IOException {
        byte[] frame = BytesCodec.readFrame(in);
        RustDeskCrypto.StreamCipher c = this.cipher;
        if (c != null) {
            try {
                frame = c.decrypt(frame);
            } catch (SecurityException e) {
                throw new IOException("Stream decryption error", e);
            }
        }
        return frame;
    }

    public MessageOuterClass.Message receive() throws IOException {
        while (true) {
            byte[] raw = receiveRaw();
            if (raw.length == 0) {
                continue;
            }
            return MessageOuterClass.Message.parseFrom(raw);
        }
    }

    public Rendezvous.RendezvousMessage receiveRendezvous() throws IOException {
        while (true) {
            byte[] raw = receiveRaw();
            if (raw.length == 0) {
                continue;
            }
            return Rendezvous.RendezvousMessage.parseFrom(raw);
        }
    }

    public void close() {
        try {
            socket.close();
        } catch (Exception ignored) {
        }
    }
}
