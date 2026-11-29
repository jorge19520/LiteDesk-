package com.litedesk.app;

import org.junit.Test;
import static org.junit.Assert.*;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

public class ProtoSmokeTest {

    @Test
    public void testMessageRoundTrip() throws Exception {
        MessageOuterClass.LoginRequest req = MessageOuterClass.LoginRequest.newBuilder()
                .setUsername("test")
                .setMyId("litedesk-kitkat")
                .setMyName("LiteDesk")
                .setVersion("1.4.0")
                .build();
        MessageOuterClass.Message msg = MessageOuterClass.Message.newBuilder()
                .setLoginRequest(req)
                .build();

        byte[] bytes = msg.toByteArray();
        MessageOuterClass.Message parsed = MessageOuterClass.Message.parseFrom(bytes);
        assertTrue(parsed.hasLoginRequest());
        assertEquals("litedesk-kitkat", parsed.getLoginRequest().getMyId());
        assertEquals("LiteDesk", parsed.getLoginRequest().getMyName());
    }

    @Test
    public void testRendezvousRoundTrip() throws Exception {
        Rendezvous.PunchHoleRequest phr = Rendezvous.PunchHoleRequest.newBuilder()
                .setId("123456789")
                .setVersion("1.4.0")
                .build();
        Rendezvous.RendezvousMessage rmsg = Rendezvous.RendezvousMessage.newBuilder()
                .setPunchHoleRequest(phr)
                .build();

        byte[] bytes = rmsg.toByteArray();
        Rendezvous.RendezvousMessage parsed = Rendezvous.RendezvousMessage.parseFrom(bytes);
        assertTrue(parsed.hasPunchHoleRequest());
        assertEquals("123456789", parsed.getPunchHoleRequest().getId());
    }
}
