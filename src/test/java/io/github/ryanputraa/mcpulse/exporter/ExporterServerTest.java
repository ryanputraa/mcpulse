package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeJavaServer;
import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.JavaPinger;
import io.github.ryanputraa.mcpulse.protocol.QueryClient;
import io.github.ryanputraa.mcpulse.protocol.SrvResolver;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExporterServerTest {
    private final HttpClient http = HttpClient.newHttpClient();
    private FakeJavaServer mc;
    private int deadPort;

    @BeforeEach
    void setUp() throws Exception {
        mc = new FakeJavaServer(FakeJavaServer.status(3, 20, "\"Hello \\\"friends\\\"\""));
        try (ServerSocket s = new ServerSocket(0)) {
            deadPort = s.getLocalPort();
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        mc.close();
    }

    private ExporterServer start(boolean allowAny) throws Exception {
        Duration t = Duration.ofSeconds(1);
        Prober prober = new Prober(new JavaPinger(t, SrvResolver.NONE), new BedrockPinger(t), new QueryClient(t));
        List<Target> targets = List.of(
                Target.parse("survival=" + mc.address()),
                Target.parse("down=127.0.0.1:" + deadPort));
        ExporterServer server = new ExporterServer(new InetSocketAddress("127.0.0.1", 0), prober, targets, allowAny);
        server.start();
        return server;
    }

    private HttpResponse<String> get(ExporterServer server, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void metricsCoverEveryTarget() throws Exception {
        try (ExporterServer server = start(false)) {
            HttpResponse<String> r = get(server, "/metrics");
            assertEquals(200, r.statusCode());
            assertTrue(r.headers().firstValue("content-type").orElse("").startsWith("text/plain; version=0.0.4"));
            String body = r.body();
            assertTrue(body.contains("minecraft_up{target=\"survival\",edition=\"java\"} 1"), body);
            assertTrue(body.contains("minecraft_up{target=\"down\",edition=\"java\"} 0"), body);
            assertTrue(body.contains("minecraft_players_online{target=\"survival\"} 3"), body);
            assertTrue(body.contains("minecraft_players_max{target=\"survival\"} 20"), body);
            assertTrue(body.contains("minecraft_protocol_version{target=\"survival\"} 769"), body);
            assertTrue(body.contains("motd=\"Hello \\\"friends\\\"\""), body);
            assertTrue(body.contains("mcpulse_build_info{version=\""), body);
            assertFalse(body.contains("minecraft_players_online{target=\"down\""), body);
        }
    }

    @Test
    void probeOneTarget() throws Exception {
        try (ExporterServer server = start(false)) {
            HttpResponse<String> r = get(server, "/probe?target=survival");
            assertEquals(200, r.statusCode());
            assertTrue(r.body().contains("minecraft_up{target=\"survival\",edition=\"java\"} 1"));
            assertFalse(r.body().contains("down"));

            assertEquals(404, get(server, "/probe?target=nope").statusCode());
            assertEquals(400, get(server, "/probe").statusCode());
            assertEquals(404, get(server, "/elsewhere").statusCode());
            assertTrue(get(server, "/").body().contains("/probe?target=survival"));
        }
    }

    @Test
    void anyTargetOnlyWhenAllowed() throws Exception {
        String q = URLEncoder.encode(mc.address(), StandardCharsets.UTF_8);
        try (ExporterServer closed = start(false)) {
            assertEquals(404, get(closed, "/probe?target=" + q).statusCode());
        }
        try (ExporterServer open = start(true)) {
            HttpResponse<String> r = get(open, "/probe?target=" + q);
            assertEquals(200, r.statusCode());
            assertTrue(r.body().contains("minecraft_up{target=\"" + mc.address() + "\",edition=\"java\"} 1"), r.body());
            assertEquals(400, get(open, "/probe?target=" + URLEncoder.encode("x=ftp://a", StandardCharsets.UTF_8))
                    .statusCode());
        }
    }

    @Test
    void parsesQueryStrings() {
        assertEquals("a b", ExporterServer.params("target=a+b&x=1").get("target"));
        assertEquals("[::1]:25565", ExporterServer.params("target=%5B%3A%3A1%5D%3A25565").get("target"));
        assertTrue(ExporterServer.params(null).isEmpty());
    }
}
