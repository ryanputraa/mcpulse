package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeJavaServer;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JavaPingerTest {
    private static final String MOTD = "{\"text\":\"\",\"extra\":[{\"text\":\"§aMy \"},{\"text\":\"Server\"}]}";

    @Test
    void readsStatusAndLatency() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(7, 50, MOTD))) {
            JavaStatus s = new JavaPinger(Duration.ofSeconds(2), SrvResolver.NONE).ping(server.address());
            assertEquals("Paper 1.21.4", s.versionName());
            assertEquals(769, s.protocol());
            assertEquals(7, s.playersOnline());
            assertEquals(50, s.playersMax());
            assertEquals(List.of("Steve", "Alex"), s.playerSample());
            assertEquals("My Server", s.motd());
            assertTrue(s.hasFavicon());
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
            SrvResolver srv = host -> host.equals("play.example.net")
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
    void usesTheStatusRoundTripWhenThereIsNoPong() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer(FakeJavaServer.status(0, 20, "\"hi\""))) {
            server.mode = FakeJavaServer.Mode.NO_PONG;
            JavaStatus s = new JavaPinger(Duration.ofSeconds(2), SrvResolver.NONE).ping(server.address());
            assertEquals("hi", s.motd());
            assertFalse(s.latency().isNegative());
        }
    }

    @Test
    void timesOutOnASilentServer() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.SILENT;
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new JavaPinger(Duration.ofMillis(300), SrvResolver.NONE).ping(server.address()));
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
        }
    }

    @Test
    void rejectsSomethingThatIsNotMinecraft() throws Exception {
        try (FakeJavaServer server = new FakeJavaServer("{}")) {
            server.mode = FakeJavaServer.Mode.GARBAGE;
            assertThrows(ProbeException.class,
                    () -> new JavaPinger(Duration.ofSeconds(1), SrvResolver.NONE).ping(server.address()));
        }
    }

    @Test
    void reportsRefusedConnections() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        ProbeException e = assertThrows(ProbeException.class,
                () -> new JavaPinger(Duration.ofSeconds(1), SrvResolver.NONE).ping("127.0.0.1:" + port));
        assertEquals("connection refused", e.getMessage());
    }

    @Test
    void parsesOddButValidStatus() throws Exception {
        JavaStatus s = JavaPinger.parse(new HostPort("h", 1, true),
                "{\"version\":{\"name\":\"Velocity 3.4\"},\"players\":{},\"description\":\"\"}", Duration.ZERO);
        assertEquals(-1, s.protocol());
        assertEquals(0, s.playersMax());
        assertEquals(List.of(), s.playerSample());
        assertThrows(ProbeException.class, () -> JavaPinger.parse(new HostPort("h", 1, true), "nope", Duration.ZERO));
    }
}
