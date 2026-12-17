package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeJavaServer;
import io.github.ryanputraa.mcpulse.protocol.SrvResolver;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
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

    private ExporterServer start(ProbePolicy policy) throws Exception {
        return start(policy, Duration.ofSeconds(1));
    }

    private ExporterServer start(ProbePolicy policy, Duration timeout) throws Exception {
        Prober prober = new Prober(timeout, SrvResolver.NONE);
        List<Target> targets = List.of(
                Target.parse("survival=" + mc.address()),
                Target.parse("down=127.0.0.1:" + deadPort));
        ExporterServer server = new ExporterServer(new InetSocketAddress("127.0.0.1", 0), prober, targets, policy);
        server.start();
        return server;
    }

    private HttpResponse<String> get(ExporterServer server, String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
        if (headers.length > 0) {
            b.headers(headers);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void metricsCoverEveryTarget() throws Exception {
        try (ExporterServer server = start(ProbePolicy.CONFIGURED_ONLY)) {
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
            assertTrue(body.contains("mcpulse_build_info{version=\"0.1.0\"} 1"), body);
            assertFalse(body.contains("minecraft_players_online{target=\"down\""), body);
            assertValidExposition(body);
        }
    }

    /** Every line is a comment or a sample, and every metric has exactly one HELP and TYPE, before its samples. */
    static void assertValidExposition(String body) {
        Pattern sample = Pattern.compile(
                "[a-zA-Z_:][a-zA-Z0-9_:]*(\\{([a-zA-Z_][a-zA-Z0-9_]*=\"([^\"\\\\\\n]|\\\\[\\\\\"n])*\",?)*})? "
                        + "(NaN|[+-]Inf|-?[0-9.]+(e[+-]?[0-9]+)?)");
        java.util.Set<String> seenHelp = new java.util.HashSet<>();
        java.util.Set<String> seenType = new java.util.HashSet<>();
        for (String line : body.split("\n")) {
            if (line.startsWith("# HELP ")) {
                assertTrue(seenHelp.add(line.split(" ")[2]), "second HELP: " + line);
            } else if (line.startsWith("# TYPE ")) {
                assertTrue(seenType.add(line.split(" ")[2]), "second TYPE: " + line);
            } else {
                assertTrue(sample.matcher(line).matches(), "bad sample line: " + line);
                String name = line.split("[{ ]")[0];
                assertTrue(seenType.contains(name), "sample before its TYPE: " + line);
            }
        }
        assertTrue(body.endsWith("\n"));
    }

    @Test
    void probeOneTarget() throws Exception {
        try (ExporterServer server = start(ProbePolicy.CONFIGURED_ONLY)) {
            HttpResponse<String> r = get(server, "/probe?target=survival");
            assertEquals(200, r.statusCode());
            assertTrue(r.body().contains("minecraft_up{target=\"survival\",edition=\"java\"} 1"));
            assertFalse(r.body().contains("down"));
            assertValidExposition(r.body());

            assertEquals(404, get(server, "/probe?target=nope").statusCode());
            assertEquals(400, get(server, "/probe").statusCode());
            assertEquals(400, get(server, "/probe?target=").statusCode());
            assertEquals(404, get(server, "/elsewhere").statusCode());
            assertEquals(404, get(server, "/metricsfoo").statusCode());
            assertEquals(404, get(server, "/probe/x?target=survival").statusCode());
            String index = get(server, "/").body();
            assertTrue(index.contains("/probe?target=survival"), index);
            assertTrue(index.contains("configured targets only"), index);
        }
    }

    @Test
    void malformedQueryStringsGetA400() throws Exception {
        // The JDK's HTTP client won't send such a URL, so write the request by hand.
        try (ExporterServer server = start(ProbePolicy.ANY);
                Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.getOutputStream().write(
                    "GET /probe?target=%zz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(response.startsWith("HTTP/1.1 400"), response);
        }
    }

    @Test
    void onlyGetAndHead() throws Exception {
        try (ExporterServer server = start(ProbePolicy.CONFIGURED_ONLY)) {
            URI uri = URI.create("http://127.0.0.1:" + server.port() + "/metrics");
            HttpResponse<String> post = http.send(HttpRequest.newBuilder(uri)
                    .POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(405, post.statusCode());
            assertEquals("GET, HEAD", post.headers().firstValue("allow").orElse(""));
            HttpResponse<String> head = http.send(HttpRequest.newBuilder(uri)
                    .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, head.statusCode());
            assertEquals("", head.body());
        }
    }

    @Test
    void aBugInAHandlerGetsA500NotADroppedConnection() throws Exception {
        // A target with no address makes the index page throw, standing in for any bug.
        Prober prober = new Prober(Duration.ofSeconds(1), SrvResolver.NONE);
        List<Target> broken = List.of(new Target("broken", Target.Edition.JAVA, null, false, 0));
        try (ExporterServer server = new ExporterServer(new InetSocketAddress("127.0.0.1", 0), prober, broken,
                ProbePolicy.CONFIGURED_ONLY)) {
            server.start();
            HttpResponse<String> r = get(server, "/");
            assertEquals(500, r.statusCode());
            assertEquals("internal error\n", r.body());
        }
    }

    @Test
    void addressesOnlyWhenAllowed() throws Exception {
        String q = URLEncoder.encode(mc.address(), StandardCharsets.UTF_8);
        try (ExporterServer closed = start(ProbePolicy.CONFIGURED_ONLY)) {
            HttpResponse<String> r = get(closed, "/probe?target=" + q);
            assertEquals(404, r.statusCode());
            assertTrue(r.body().contains("--allow-target"), r.body());
        }
        try (ExporterServer open = start(ProbePolicy.ANY)) {
            HttpResponse<String> r = get(open, "/probe?target=" + q);
            assertEquals(200, r.statusCode());
            assertTrue(r.body().contains("minecraft_up{target=\"" + mc.address() + "\",edition=\"java\"} 1"), r.body());
            assertEquals(400, get(open, "/probe?target=" + URLEncoder.encode("x=ftp://a", StandardCharsets.UTF_8))
                    .statusCode());
        }
    }

    @Test
    void anAllowListLetsSomeAddressesThrough() throws Exception {
        String q = URLEncoder.encode(mc.address(), StandardCharsets.UTF_8);
        try (ExporterServer loopback = start(ProbePolicy.allow(List.of("127.0.0.0/8")))) {
            HttpResponse<String> r = get(loopback, "/probe?target=" + q);
            assertEquals(200, r.statusCode());
            assertTrue(r.body().contains("edition=\"java\"} 1"), r.body());
        }
        try (ExporterServer elsewhere = start(ProbePolicy.allow(List.of("10.0.0.0/8")))) {
            int before = mc.connections.get();
            HttpResponse<String> r = get(elsewhere, "/probe?target=" + q);
            assertEquals(403, r.statusCode());
            assertEquals(before, mc.connections.get(), "a refused target must not be contacted");
            // Configured targets don't need to be on the list.
            assertEquals(200, get(elsewhere, "/probe?target=survival").statusCode());
        }
    }

    @Test
    void theScrapeTimeoutHeaderShortensProbes() throws Exception {
        mc.mode = FakeJavaServer.Mode.SILENT;
        try (ExporterServer server = start(ProbePolicy.CONFIGURED_ONLY, Duration.ofSeconds(10))) {
            long start = System.nanoTime();
            HttpResponse<String> r = get(server, "/probe?target=survival", "X-Prometheus-Scrape-Timeout-Seconds", "1");
            long took = (System.nanoTime() - start) / 1_000_000;
            assertEquals(200, r.statusCode());
            assertTrue(r.body().contains("minecraft_up{target=\"survival\",edition=\"java\"} 0"), r.body());
            assertTrue(took < 2500, "took " + took + " ms");
        }
    }

    @Test
    void budgetFollowsTheScrapeTimeout() {
        Duration five = Duration.ofSeconds(5);
        assertEquals(five, ExporterServer.budget(five, null));
        assertEquals(five, ExporterServer.budget(five, "nonsense"));
        assertEquals(five, ExporterServer.budget(five, "-1"));
        assertEquals(five, ExporterServer.budget(five, "NaN"));
        assertEquals(five, ExporterServer.budget(five, "Infinity"));
        assertEquals(five, ExporterServer.budget(five, "10"));
        assertEquals(Duration.ofMillis(2500), ExporterServer.budget(five, "3"));
        assertEquals(Duration.ofMillis(100), ExporterServer.budget(five, "0.2"));
    }

    @Test
    void refusesTwoTargetsWithOneName() {
        Prober prober = new Prober(Duration.ofSeconds(1), SrvResolver.NONE);
        assertThrows(IllegalArgumentException.class, () -> new ExporterServer(new InetSocketAddress("127.0.0.1", 0),
                prober, List.of(Target.parse("a=x.example"), Target.parse("a=y.example")), ProbePolicy.CONFIGURED_ONLY));
    }

    @Test
    void parsesQueryStrings() {
        assertEquals("a b", ExporterServer.params("target=a+b&x=1").get("target"));
        assertEquals("[::1]:25565", ExporterServer.params("target=%5B%3A%3A1%5D%3A25565").get("target"));
        assertEquals("", ExporterServer.params("target").get("target"));
        assertTrue(ExporterServer.params(null).isEmpty());
        assertTrue(ExporterServer.params("").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ExporterServer.params("target=%zz"));
        assertEquals(Map.of("a", "1"), ExporterServer.params("a=1"));
    }

    @Test
    void manyScrapesAtOnce() throws Exception {
        try (ExporterServer server = start(ProbePolicy.CONFIGURED_ONLY)) {
            List<java.util.concurrent.CompletableFuture<HttpResponse<String>>> all = new java.util.ArrayList<>();
            for (int i = 0; i < 20; i++) {
                all.add(http.sendAsync(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + server.port() + "/metrics")).build(),
                        HttpResponse.BodyHandlers.ofString()));
            }
            for (var f : all) {
                HttpResponse<String> r = f.get();
                assertEquals(200, r.statusCode());
                assertTrue(r.body().contains("minecraft_up{target=\"survival\",edition=\"java\"} 1"), r.body());
            }
        }
    }

    @Test
    void closesCleanly() throws Exception {
        ExporterServer server = start(ProbePolicy.CONFIGURED_ONLY);
        int port = server.port();
        server.close();
        assertThrows(java.io.IOException.class, () -> new Socket("127.0.0.1", port).close());
    }
}
