package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeUdpServer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BedrockPingerTest {
    static final String ID =
            "MCPE;§bBedrock Survival;766;1.21.50;4;30;13253860892328930865;Overworld;Survival;1;19132;19133;";

    static byte[] pong(byte[] ping, String serverId) {
        ByteBuffer in = ByteBuffer.wrap(ping);
        in.get();
        long time = in.getLong();
        byte[] id = serverId.getBytes(StandardCharsets.UTF_8);
        ByteBuffer out = ByteBuffer.allocate(1 + 8 + 8 + 16 + 2 + id.length);
        out.put((byte) 0x1c).putLong(time).putLong(42L).put(BedrockPinger.MAGIC).putShort((short) id.length).put(id);
        return out.array();
    }

    @Test
    void readsTheServerId() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> pong(p, ID))) {
            BedrockStatus s = new BedrockPinger(Duration.ofSeconds(2)).ping(server.address());
            assertEquals("Bedrock Survival", s.motd());
            assertEquals(766, s.protocol());
            assertEquals("1.21.50", s.version());
            assertEquals(4, s.playersOnline());
            assertEquals(30, s.playersMax());
            assertEquals("Overworld", s.levelName());
            assertEquals("Survival", s.gameMode());
        }
    }

    @Test
    void retriesALostPacket() throws Exception {
        AtomicInteger seen = new AtomicInteger();
        try (FakeUdpServer server = new FakeUdpServer(p -> seen.incrementAndGet() == 1 ? null : pong(p, ID))) {
            BedrockStatus s = new BedrockPinger(Duration.ofSeconds(2)).ping(server.address());
            assertEquals(2, seen.get());
            assertEquals(4, s.playersOnline());
        }
    }

    @Test
    void acceptsOldShortServerIds() throws Exception {
        BedrockStatus s = BedrockPinger.fromServerId(new HostPort("h", 1, true), "MCPE;Old;100;1.2;1;5", Duration.ZERO);
        assertEquals("", s.levelName());
        assertEquals(5, s.playersMax());
        assertThrows(ProbeException.class,
                () -> BedrockPinger.fromServerId(new HostPort("h", 1, true), "MCPE;x", Duration.ZERO));
    }

    @Test
    void rejectsBadPackets() {
        byte[] ping = BedrockPinger.ping(1, 2);
        byte[] good = pong(ping, ID);
        byte[] badMagic = good.clone();
        badMagic[18] = 1; // the second magic byte is 0xff
        HostPort h = new HostPort("h", 1, true);
        assertThrows(ProbeException.class, () -> BedrockPinger.parse(h, badMagic, Duration.ZERO));
        assertThrows(ProbeException.class, () -> BedrockPinger.parse(h, new byte[] {0x1c, 0, 0}, Duration.ZERO));
        assertThrows(ProbeException.class, () -> BedrockPinger.parse(h, new byte[] {0x05}, Duration.ZERO));
    }

    @Test
    void givesUpWhenNobodyAnswers() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> null)) {
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new BedrockPinger(Duration.ofMillis(300)).ping(server.address()));
            assertTrue(e.getMessage().startsWith("no answer"), e.getMessage());
        }
    }
}
