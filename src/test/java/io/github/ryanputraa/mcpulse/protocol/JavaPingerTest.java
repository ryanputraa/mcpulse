package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeJavaServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class JavaPingerTest {
    private static final String MOTD = "{\"text\":\"\",\"extra\":[{\"text\":\"§aMy \"},{\"text\":\"Server\"}]}";

    private static JavaPinger pinger(long millis) {
        return new JavaPinger(Duration.ofMillis(millis), SrvResolver.NONE);
    }

    @Test
    void readsStatusAndLatency() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(7, 50, MOTD))) {
            JavaStatus s = pinger(2000).ping(server.address());
            assertEquals("Paper 1.21.4", s.versionName());
            assertEquals(769, s.protocol());
            assertEquals(7, s.playersOnline());
            assertEquals(50, s.playersMax());
            assertEquals(List.of("Steve", "Alex"), s.playerSample());
            assertEquals("My Server", s.motd());
            assertTrue(s.hasFavicon());
            assertEquals("data:image/png;base64,iVBORw0KGgo=", s.favicon());
            assertFalse(s.legacy());
            assertTrue(s.latency().compareTo(Duration.ofSeconds(2)) < 0);

            FakeJavaServer.Handshake h = server.handshakes.getFirst();
            assertEquals(-1, h.protocol());
            assertEquals("127.0.0.1", h.host());
            assertEquals(server.port(), h.port());
            assertEquals(1, h.nextState());
        }
    }

    @Test
    void followsSrvOnlyWhenNoPortIsTyped() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(1, 2, "\"x\""))) {
            SrvResolver srv = (host, timeout) -> host.equals("play.example.net")
                    ? Optional.of(new HostPort("127.0.0.1", server.port(), true))
                    : Optional.empty();
            JavaStatus s = new JavaPinger(Duration.ofSeconds(2), srv).ping("play.example.net");
            assertEquals(server.port(), s.address().port());
            // The handshake carries the name the player typed, as the game does.
            assertEquals("play.example.net", server.handshakes.getFirst().host());

            assertThrows(ProbeException.class,
                    () -> new JavaPinger(Duration.ofMillis(500), srv).ping("play.example.net:1"));
        }
    }

    @Test
    void doesNotLookUpSrvForAnIpAddress() throws Exception {
        List<String> lookups = new CopyOnWriteArrayList<>();
        SrvResolver srv = (host, timeout) -> {
            lookups.add(host);
            return Optional.empty();
        };
        JavaPinger pinger = new JavaPinger(Duration.ofSeconds(1), srv);
        Deadline d = Deadline.after(Duration.ofSeconds(1));
        assertEquals(new HostPort("10.0.0.5", 25565, false), pinger.locate(HostPort.parse("10.0.0.5", 25565), d));
        pinger.locate(HostPort.parse("2001:db8::1", 25565), d);
        assertEquals(List.of(), lookups);
        pinger.locate(HostPort.parse("play.example.net", 25565), d);
        assertEquals(List.of("play.example.net"), lookups);
    }

    @Test
    void usesTheStatusRoundTripWhenThereIsNoPong() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(0, 20, "\"hi\""))) {
            server.mode = FakeJavaServer.Mode.NO_PONG;
            JavaStatus s = pinger(2000).ping(server.address());
            assertEquals("hi", s.motd());
            assertFalse(s.latency().isNegative());
        }
    }

    @Test
    void timesOutOnASilentServer() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.SILENT;
            ProbeException e = assertThrows(ProbeException.class, () -> pinger(300).ping(server.address()));
            assertEquals("timed out after 300 ms", e.getMessage());
        }
    }

    @Test
    void aServerTricklingBytesCannotOutlastTheTimeout() throws Exception {
        // Each byte arrives well inside the socket timeout, so only an overall deadline stops this.
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(1, 2, "\"slow\""))) {
            server.mode = FakeJavaServer.Mode.TRICKLE;
            server.trickleDelayMillis = 100;
            long start = System.nanoTime();
            ProbeException e = assertThrows(ProbeException.class, () -> pinger(600).ping(server.address()));
            long tookMillis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
            assertTrue(tookMillis < 1500, "took " + tookMillis + " ms");
        }
    }

    @Test
    void rejectsAHugeClaimedLengthWithoutAllocatingIt() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.RAW;
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            VarInt.write(raw, Integer.MAX_VALUE);
            server.raw = raw.toByteArray();
            ProbeException e = assertThrows(ProbeException.class, () -> pinger(1000).ping(server.address()));
            assertTrue(e.getMessage().contains("packet length"), e.getMessage());

            raw.reset();
            VarInt.write(raw, -5);
            server.raw = raw.toByteArray();
            assertThrows(ProbeException.class, () -> pinger(1000).ping(server.address()));
        }
    }

    @Test
    void rejectsAStringLongerThanItsPacket() throws Exception {
        // Packet of 4 bytes claiming a 1000-byte string inside it.
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        VarInt.write(body, 0x00);
        VarInt.write(body, 1000);
        body.write('{');
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        VarInt.write(packet, body.size());
        packet.writeBytes(body.toByteArray());
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(packet.toByteArray()));
        ProbeException e = assertThrows(ProbeException.class,
                () -> JavaPinger.statusJson(JavaPinger.readPacket(in, 100)));
        assertTrue(e.getMessage().contains("doesn't fit"), e.getMessage());
    }

    @Test
    void reportsAConnectionClosedPartwayThroughTheStatus() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.RAW;
            byte[] full = FakeJavaServer.statusPacket(FakeJavaServer.status(1, 2, "\"x\""));
            server.raw = java.util.Arrays.copyOf(full, 20);
            ProbeException e = assertThrows(ProbeException.class, () -> pinger(1000).ping(server.address()));
            assertTrue(e.getMessage().contains("partway"), e.getMessage());
        }
    }

    @Test
    void aStatusPacketStartingWith0xFFIsStillAModernStatus() throws Exception {
        // A packet length of 127 + 128n encodes with 0xFF first, like an old server's kick packet.
        String base = FakeJavaServer.status(1, 2, "\"x\"");
        String json = base;
        for (int pad = 0; FakeJavaServer.statusPacket(json)[0] != (byte) 0xFF; pad++) {
            json = base.replace("\"enforcesSecureChat\"", "\"pad\":\"" + "p".repeat(pad) + "\",\"enforcesSecureChat\"");
        }
        try (FakeJavaServer server = new FakeJavaServer(json)) {
            JavaStatus s = pinger(2000).ping(server.address());
            assertFalse(s.legacy());
            assertEquals("x", s.motd());
        }
    }

    @Test
    void fallsBackToTheLegacyPingForPre17Servers() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.LEGACY;
            JavaStatus s = pinger(2000).ping(server.address());
            assertTrue(s.legacy());
            assertEquals("1.6.4", s.versionName());
            assertEquals(74, s.protocol());
            assertEquals("A Legacy Server", s.motd());
            assertEquals(3, s.playersOnline());
            assertEquals(20, s.playersMax());
            assertNull(s.favicon());
            assertEquals(2, server.connections.get());

            server.legacyReply = "§eBeta§r server§5§10";
            s = pinger(2000).ping(server.address());
            assertEquals("Beta server", s.motd());
            assertEquals(5, s.playersOnline());
            assertEquals(10, s.playersMax());
            assertEquals(-1, s.protocol());
        }
    }

    @Test
    void fallsBackWhenTheOldServerResetsTheConnection() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.LEGACY;
            server.resetModernHandshakes = true;
            for (int i = 0; i < 5; i++) {
                JavaStatus s = pinger(2000).ping(server.address());
                assertTrue(s.legacy());
                assertEquals("A Legacy Server", s.motd());
            }
        }
    }

    @Test
    void writesTheLegacyPingTheWay16ClientsDid() {
        byte[] ping = JavaPinger.legacyPing("ab", 25565);
        byte[] expected = {
            (byte) 0xFE, 0x01, (byte) 0xFA,
            0x00, 0x0B, 0, 'M', 0, 'C', 0, '|', 0, 'P', 0, 'i', 0, 'n', 0, 'g', 0, 'H', 0, 'o', 0, 's', 0, 't',
            0x00, 0x0B, 74, 0x00, 0x02, 0, 'a', 0, 'b', 0x00, 0x00, 0x63, (byte) 0xDD
        };
        assertArrayEquals(expected, ping);
    }

    @Test
    void rejectsLegacyAnswersItCannotRead() {
        HostPort h = new HostPort("h", 1, true);
        assertThrows(ProbeException.class, () -> JavaPinger.parseLegacy(h, "§1\u000074\u0000short", Duration.ZERO));
        assertThrows(ProbeException.class, () -> JavaPinger.parseLegacy(h, "no separators", Duration.ZERO));
    }

    @Test
    void reportsTheModernFailureWhenTheLegacyPingFailsToo() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.LEGACY;
            server.legacyReply = "garbage";
            ProbeException e = assertThrows(ProbeException.class, () -> pinger(1000).ping(server.address()));
            assertEquals("the server closed the connection before answering", e.getMessage());
        }
    }

    @Test
    void rejectsSomethingThatIsNotMinecraft() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.GARBAGE;
            assertThrows(ProbeException.class, () -> pinger(1000).ping(server.address()));
        }
    }

    @Test
    void reportsRefusedConnections() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        ProbeException e = assertThrows(ProbeException.class, () -> pinger(1000).ping("127.0.0.1:" + port));
        assertEquals("connection refused", e.getMessage());
    }

    @Test
    void reportsUnknownHosts() {
        ProbeException e = assertThrows(ProbeException.class, () -> pinger(1000).ping("no-such-host.invalid:25565"));
        assertTrue(e.getMessage().startsWith("unknown host"), e.getMessage());
    }

    @Test
    void theGuardStopsTheConnectionBeforeItIsMade() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(1, 2, "\"x\""))) {
            AddressGuard deny = (host, address) -> {
                throw new ProbeException("not allowed: " + address.getHostAddress());
            };
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new JavaPinger(Duration.ofSeconds(1), SrvResolver.NONE, deny).ping(server.address()));
            assertEquals("not allowed: 127.0.0.1", e.getMessage());
            assertEquals(0, server.connections.get());
        }
    }

    @Test
    void parsesOddButValidStatus() throws Exception {
        HostPort h = new HostPort("h", 1, true);
        JavaStatus s = JavaPinger.parse(h,
                "{\"version\":{\"name\":\"Velocity 3.4\"},\"players\":{\"sample\":{}},\"description\":\"\"}",
                Duration.ZERO);
        assertEquals(-1, s.protocol());
        assertEquals(0, s.playersMax());
        assertEquals(List.of(), s.playerSample());
        assertNull(s.favicon());
        assertThrows(ProbeException.class, () -> JavaPinger.parse(h, "nope", Duration.ZERO));
        assertThrows(ProbeException.class, () -> JavaPinger.parse(h, "[1]", Duration.ZERO));
        assertThrows(ProbeException.class, () -> JavaPinger.parse(h, "", Duration.ZERO));

        // Counts sent as strings, a numeric MOTD and a favicon that isn't a string.
        s = JavaPinger.parse(h, "{\"players\":{\"online\":\"4\",\"max\":\"8\"},\"description\":42,\"favicon\":{}}",
                Duration.ZERO);
        assertEquals(4, s.playersOnline());
        assertEquals(8, s.playersMax());
        assertEquals("42", s.motd());
        assertNull(s.favicon());
    }

    @Test
    void stripsTerminalEscapesFromWhatTheServerSays() throws Exception {
        String json = "{\"version\":{\"name\":\"\\u001b[31mPaper\"},\"players\":{\"sample\":[{\"name\":\"\\u001b[2JEve\"}]},"
                + "\"description\":\"line one\\r\\nline\\u0007 two\"}";
        JavaStatus s = JavaPinger.parse(new HostPort("h", 1, true), json, Duration.ZERO);
        assertEquals("[31mPaper", s.versionName());
        assertEquals(List.of("[2JEve"), s.playerSample());
        assertEquals("line one\nline two", s.motd());
    }

    @Test
    void handshakeMatchesTheProtocol() {
        byte[] h = JavaPinger.handshake("a", 25565);
        // length 11: id 0, protocol -1 as a 5-byte VarInt, host "a", port 25565, next state 1
        byte[] expected = {
            11, 0x00, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x0f, 1, 'a', 0x63, (byte) 0xdd, 1
        };
        assertArrayEquals(expected, h);
        assertEquals("a", new String(h, 8, 1, StandardCharsets.UTF_8));
    }
}
