package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeUdpServer;
import java.net.DatagramSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BedrockPingerTest {
    static final String ID =
            "MCPE;§bBedrock Survival;766;1.21.50;4;30;13253860892328930865;Overworld;Survival;1;19132;19133;";

    static byte[] pong(byte[] ping, String serverId) {
        return pongWithTime(BedrockPinger.pingTime(ping), serverId);
    }

    static byte[] pongWithTime(long time, String serverId) {
        return BedrockPinger.encodePong(time, 42L, serverId);
    }

    @Test
    void readsTheServerId() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> pong(p, ID))) {
            BedrockStatus s = new BedrockPinger(Duration.ofSeconds(2)).ping(server.address());
            assertEquals("MCPE", s.edition());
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
    void ignoresPacketsThatAreNotThePong() throws Exception {
        // Some other RakNet packet first, then the real answer: the pinger must not give up on the first.
        try (FakeUdpServer server = FakeUdpServer.replying(p -> List.of(new byte[] {0x05, 1, 2}, new byte[0], pong(p, ID)))) {
            BedrockStatus s = new BedrockPinger(Duration.ofSeconds(2)).ping(server.address());
            assertEquals("Bedrock Survival", s.motd());
        }
    }

    @Test
    void timesALatePongFromTheFirstPing() throws Exception {
        // The first ping's pong only arrives after the second ping went out. Its echoed time says
        // which ping it answers, so its latency is measured from the first send, not the second.
        AtomicInteger seen = new AtomicInteger();
        byte[][] first = new byte[1][];
        try (FakeUdpServer server = new FakeUdpServer(p -> {
            if (seen.incrementAndGet() == 1) {
                first[0] = p;
                return null;
            }
            return pong(first[0], ID);
        })) {
            BedrockStatus s = new BedrockPinger(Duration.ofMillis(1000)).ping(server.address());
            assertTrue(s.latency().toMillis() >= 400, "latency " + s.latency());
        }
    }

    @Test
    void acceptsAPongThatDoesNotEchoTheTime() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> pongWithTime(-7, ID))) {
            BedrockStatus s = new BedrockPinger(Duration.ofSeconds(2)).ping(server.address());
            assertEquals(30, s.playersMax());
            assertTrue(s.latency().toMillis() < 1000);
        }
    }

    @Test
    void acceptsOldShortServerIds() throws Exception {
        BedrockStatus s = BedrockPinger.fromServerId(new HostPort("h", 1, true), "MCPE;Old;100;1.2;1;5", Duration.ZERO);
        assertEquals("", s.levelName());
        assertEquals(5, s.playersMax());
        ProbeException e = assertThrows(ProbeException.class,
                () -> BedrockPinger.fromServerId(new HostPort("h", 1, true), "MCPE;x\u001b[2J" + "y".repeat(500),
                        Duration.ZERO));
        assertTrue(e.getMessage().length() < 120, e.getMessage());
        assertTrue(!e.getMessage().contains("\u001b"), e.getMessage());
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
        byte[] longerThanSent = good.clone();
        longerThanSent[33] = 0x7f; // claim a 32 KB server ID in a small packet
        assertThrows(ProbeException.class, () -> BedrockPinger.parse(h, longerThanSent, Duration.ZERO));
    }

    @Test
    void failsAtOnceOnAMalformedPong() throws Exception {
        byte[] bad = pongWithTime(0, ID);
        bad[18] = 1; // break the magic
        try (FakeUdpServer server = new FakeUdpServer(p -> bad)) {
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new BedrockPinger(Duration.ofSeconds(2)).ping(server.address()));
            assertTrue(e.getMessage().contains("magic"), e.getMessage());
        }
    }

    @Test
    void givesUpWhenNobodyAnswers() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> null)) {
            long start = System.nanoTime();
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new BedrockPinger(Duration.ofMillis(300)).ping(server.address()));
            assertEquals("no answer after 300 ms", e.getMessage());
            assertTrue((System.nanoTime() - start) / 1_000_000 < 1000);
        }
    }

    @Test
    void saysSoWhenNothingListens() throws Exception {
        int port;
        try (DatagramSocket s = new DatagramSocket()) {
            port = s.getLocalPort();
        }
        ProbeException e = assertThrows(ProbeException.class,
                () -> new BedrockPinger(Duration.ofMillis(500)).ping("127.0.0.1:" + port));
        // Linux reports the ICMP port-unreachable; elsewhere this may just time out.
        assertTrue(e.getMessage().contains("nothing is listening") || e.getMessage().startsWith("no answer"),
                e.getMessage());
    }
}
