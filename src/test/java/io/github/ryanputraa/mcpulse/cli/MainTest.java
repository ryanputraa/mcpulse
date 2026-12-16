package io.github.ryanputraa.mcpulse.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ryanputraa.mcpulse.FakeJavaServer;
import io.github.ryanputraa.mcpulse.FakeUdpServer;
import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private static final String BEDROCK_ID = "MCPE;Bedrock Survival;766;1.21.50;4;30;1;Overworld;Survival;1;19132;19133;";

    @Test
    void printsAReadableStatus() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(2, 10, "\"§bSkyblock\\n§7Season 2\""))) {
            assertEquals(0, run("status", mc.address()));
            String text = out();
            assertTrue(text.startsWith(mc.address() + " (Java Edition)\n"), text);
            assertTrue(text.contains("  Version   Paper 1.21.4 (protocol 769)\n"), text);
            assertTrue(text.contains("  Players   2 / 10: Steve, Alex\n"), text);
            assertTrue(text.contains("  MOTD      Skyblock\n            Season 2\n"), text);
            assertTrue(text.contains("  Latency   "), text);
        }
    }

    @Test
    void printsJson() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(2, 10, "\"hi\""))) {
            assertEquals(0, run("status", "java://" + mc.address(), "--json", "--timeout", "2"));
            JsonNode doc = new ObjectMapper().readTree(out());
            assertEquals("java", doc.get("edition").asText());
            assertTrue(doc.get("online").asBoolean());
            assertEquals(mc.address(), doc.get("host").asText());
            assertEquals("Paper 1.21.4", doc.at("/version/name").asText());
            assertEquals(769, doc.at("/version/protocol").asInt());
            assertEquals(2, doc.at("/players/online").asInt());
            assertEquals(10, doc.at("/players/max").asInt());
            assertEquals("Alex", doc.at("/players/sample/1").asText());
            assertEquals("hi", doc.get("motd").asText());
            assertTrue(doc.get("latencyMs").isDouble());
            assertTrue(doc.get("favicon").asBoolean());
            assertFalse(doc.get("legacy").asBoolean());
        }
    }

    @Test
    void reportsQueryFailureWithoutFailingTheStatus() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(0, 10, "\"hi\""))) {
            assertEquals(0, run("status", mc.address(), "--query", "--json", "--timeout", "0.3"));
            assertTrue(new ObjectMapper().readTree(out()).get("queryError").asText().contains("enable-query"));
            out.reset();
            assertEquals(0, run("status", mc.address(), "--query", "--timeout=300ms"));
            assertTrue(out().contains("  Query     "), out());
            assertTrue(out().contains("enable-query"), out());
        }
    }

    @Test
    void showsQueryDetails() throws Exception {
        Map<String, String> kv = Map.of("hostname", "Hi", "plugins", "Paper on 1.21.4: LuckPerms 5.4", "map", "world");
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 10, "\"hi\""));
                FakeUdpServer q = new FakeUdpServer(req ->
                        FakeUdpServer.queryReply(req, kv, java.util.List.of("Notch")))) {
            assertEquals(0, run("status", mc.address(), "--query=" + q.port()));
            String text = out();
            assertTrue(text.contains("  Players   1 / 10: Notch\n"), text);
            assertTrue(text.contains("  Software  Paper on 1.21.4\n"), text);
            assertTrue(text.contains("  Plugins   1: LuckPerms 5.4\n"), text);
            assertTrue(text.contains("  Map       world\n"), text);

            out.reset();
            assertEquals(0, run("status", mc.address(), "--query=" + q.port(), "--json"));
            JsonNode doc = new ObjectMapper().readTree(out());
            assertEquals("Notch", doc.at("/query/players/0").asText());
            assertEquals("LuckPerms 5.4", doc.at("/query/plugins/0").asText());
            assertEquals("Paper on 1.21.4", doc.at("/query/software").asText());
        }
    }

    @Test
    void checksBedrockServers() throws Exception {
        try (FakeUdpServer pe = new FakeUdpServer(req ->
                BedrockPinger.encodePong(BedrockPinger.pingTime(req), 1, BEDROCK_ID))) {
            assertEquals(0, run("status", "bedrock://" + pe.address()));
            String text = out();
            assertTrue(text.contains("(Bedrock Edition)"), text);
            assertTrue(text.contains("  Version   1.21.50 (protocol 766)\n"), text);
            assertTrue(text.contains("  Players   4 / 30\n"), text);
            assertTrue(text.contains("  World     Overworld\n"), text);
            assertTrue(text.contains("  Mode      Survival\n"), text);

            out.reset();
            assertEquals(0, run("status", pe.address(), "--bedrock", "--json"));
            JsonNode doc = new ObjectMapper().readTree(out());
            assertEquals("bedrock", doc.get("edition").asText());
            assertEquals(30, doc.at("/players/max").asInt());
            assertEquals("Overworld", doc.get("levelName").asText());
        }
    }

    @Test
    void marksALegacyServer() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer("{}")) {
            mc.mode = FakeJavaServer.Mode.LEGACY;
            assertEquals(0, run("status", mc.address()));
            assertTrue(out().contains("(Java Edition, legacy ping)"), out());
            assertTrue(out().contains("1.6.4 (protocol 74)"), out());
        }
    }

    @Test
    void neverPrintsTheServersControlCharacters() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 2, "\"\\u001b]0;pwned\\u0007\\u001b[2JHi\""))) {
            assertEquals(0, run("status", mc.address()));
            assertFalse(out().contains("\u001b"), out());
            assertFalse(out().contains("\u0007"), out());
        }
    }

    @Test
    void savesTheFavicon(@TempDir Path dir) throws Exception {
        Path png = dir.resolve("icon.png");
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 2, "\"x\""))) {
            assertEquals(0, run("status", mc.address(), "--favicon", png.toString()));
            assertArrayEquals(Base64.getDecoder().decode("iVBORw0KGgo="), Files.readAllBytes(png));

            mc.statusJson = "{\"description\":\"no icon\"}";
            Path none = dir.resolve("none.png");
            assertEquals(0, run("status", mc.address(), "--favicon", none.toString()));
            assertFalse(Files.exists(none));
            assertTrue(err().contains("no icon"), err());

            mc.statusJson = "{\"favicon\":\"data:image/png;base64,!!!\"}";
            assertEquals(0, run("status", mc.address(), "--favicon", none.toString()));
            assertTrue(err().contains("isn't valid base64"), err());

            mc.statusJson = "{\"favicon\":\"http://example.net/x.png\"}";
            assertEquals(0, run("status", mc.address(), "--favicon", none.toString()));
            assertTrue(err().contains("isn't a base64 PNG"), err());
            assertFalse(Files.exists(none));
        }
    }

    @Test
    void exitsTwoWhenTheServerIsDown() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        assertEquals(2, run("status", "127.0.0.1:" + port));
        assertEquals("127.0.0.1:" + port + ": connection refused\n", err());

        out.reset();
        assertEquals(2, run("status", "127.0.0.1:" + port, "--json"));
        JsonNode doc = new ObjectMapper().readTree(out());
        assertFalse(doc.get("online").asBoolean());
        assertEquals("connection refused", doc.get("error").asText());
        assertEquals("java", doc.get("edition").asText());
    }

    @Test
    void exitsOneOnUsageMistakes() {
        String[][] mistakes = {
            {"status"},
            {"status", "a", "b"},
            {"status", "a", "--bogus"},
            {"status", "bedrock://a", "--query"},
            {"status", "a", "--bedrock", "--query"},
            {"status", "a", "--timeout"},
            {"status", "a", "--timeout", "0"},
            {"status", "a", "--timeout", "soon"},
            {"status", "a", "--query=abc"},
            {"status", "a", "--json=yes"},
            {"status", "http://a"},
            {"status", "a b"},
            {"serve"},
            {"serve", "--target", "a=x", "--target", "a=y"},
            {"serve", "--target", "a=x", "stray"},
            {"serve", "--target", "a=x", "--allow-target", "300.0.0.0/8"},
            {"frobnicate"},
        };
        for (String[] args : mistakes) {
            err.reset();
            assertEquals(1, run(args), String.join(" ", args));
            assertTrue(err().startsWith("mcpulse: "), String.join(" ", args) + " -> " + err());
            assertEquals(1, err().lines().count(), String.join(" ", args) + " -> " + err());
        }
    }

    @Test
    void explainsAMissingValue() {
        assertEquals(1, run("status", "a", "--timeout"));
        assertEquals("mcpulse: --timeout needs a value\n", err());
    }

    @Test
    void printsHelp() {
        assertEquals(1, run());
        assertTrue(err().contains("Usage:"), err());
        assertEquals("", out());

        for (String[] args : new String[][] {{"help"}, {"--help"}, {"-h"}}) {
            out.reset();
            assertEquals(0, run(args));
            assertTrue(out().contains("mcpulse status ADDRESS"), out());
        }
        out.reset();
        assertEquals(0, run("status", "--help"));
        assertTrue(out().contains("--favicon FILE"), out());
        out.reset();
        assertEquals(0, run("help", "status"));
        assertTrue(out().contains("Exit status: 0"), out());
        out.reset();
        assertEquals(0, run("serve", "-h"));
        assertTrue(out().contains("MCPULSE_TARGETS"), out());
        out.reset();
        assertEquals(0, run("help", "serve"));
        assertTrue(out().contains("--allow-target PATTERN"), out());
    }

    @Test
    void printsTheVersion() {
        assertEquals(0, run("--version"));
        assertEquals("mcpulse 0.1.0", out().strip());
        out.reset();
        assertEquals(0, run("version"));
        assertEquals("mcpulse 0.1.0", out().strip());
    }

    @Test
    void readsDurations() {
        assertEquals(Duration.ofSeconds(5), Main.duration("t", "5"));
        assertEquals(Duration.ofMillis(2500), Main.duration("t", "2.5s"));
        assertEquals(Duration.ofMillis(500), Main.duration("t", "500ms"));
        assertThrows(IllegalArgumentException.class, () -> Main.duration("t", "0"));
        assertThrows(IllegalArgumentException.class, () -> Main.duration("t", "121"));
        assertThrows(IllegalArgumentException.class, () -> Main.duration("t", "NaN"));
    }

    @Test
    void readsListenAddresses() {
        assertEquals(new HostPort("0.0.0.0", 9940, true), Main.listen(":9940"));
        assertEquals(new HostPort("0.0.0.0", 9100, true), Main.listen("9100"));
        assertEquals(new HostPort("127.0.0.1", 9940, false), Main.listen("127.0.0.1"));
        assertEquals(new HostPort("::", 9940, true), Main.listen("[::]:9940"));
        assertEquals(new HostPort("127.0.0.1", 0, true), Main.listen("127.0.0.1:0"));
        assertThrows(IllegalArgumentException.class, () -> Main.listen("127.0.0.1:99999"));
    }

    @Test
    void servesFromEnvironmentVariables() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(5, 20, "\"env\""))) {
            Map<String, String> env = Map.of(
                    "MCPULSE_TARGETS", "survival=" + mc.address() + ", other=127.0.0.1:1",
                    "MCPULSE_LISTEN", "127.0.0.1:0",
                    "MCPULSE_TIMEOUT", "1s",
                    "MCPULSE_ALLOW_TARGETS", "10.0.0.0/8");
            CountDownLatch stop = new CountDownLatch(1);
            AtomicInteger code = new AtomicInteger(-1);
            PipedOutput log = new PipedOutput();
            Thread serve = Thread.ofVirtual().start(() -> code.set(Main.run(new String[] {"serve"},
                    new PrintStream(log, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8), env, stop)));
            String banner = log.await("/probe also takes");
            Matcher m = Pattern.compile("listening on http://127\\.0\\.0\\.1:(\\d+)/metrics, 2 targets, 1000 ms per probe")
                    .matcher(banner);
            assertTrue(m.find(), banner + " | err: " + err());
            assertTrue(banner.contains("/probe also takes: 10.0.0.0/8"), banner);
            HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + m.group(1) + "/metrics")).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(r.body().contains("minecraft_players_online{target=\"survival\"} 5"), r.body());
            assertTrue(r.body().contains("minecraft_up{target=\"other\",edition=\"java\"} 0"), r.body());
            stop.countDown();
            serve.join(5000);
            assertEquals(0, code.get(), err());
        }
    }

    @Test
    void flagsWinOverTheEnvironment() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(5, 20, "\"env\""))) {
            Map<String, String> env = Map.of("MCPULSE_TARGETS", "fromenv=127.0.0.1:1", "MCPULSE_LISTEN", "127.0.0.1:1",
                    "MCPULSE_ALLOW_ANY_TARGET", "true");
            CountDownLatch stop = new CountDownLatch(1);
            PipedOutput log = new PipedOutput();
            Thread serve = Thread.ofVirtual().start(() -> Main.run(
                    new String[] {"serve", "--target", "fromflag=" + mc.address(), "--listen", "127.0.0.1:0"},
                    new PrintStream(log, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8), env, stop));
            String banner = log.await("/probe also takes");
            assertTrue(banner.contains("fromflag"), banner);
            assertFalse(banner.contains("fromenv"), banner);
            assertTrue(banner.contains("/probe also takes: any address"), banner);
            stop.countDown();
            serve.join(5000);
        }
    }

    @Test
    void saysWhenItCannotListen() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            assertEquals(1, run("serve", "--target", "a=127.0.0.1:1", "--listen", "127.0.0.1:" + taken.getLocalPort()));
            assertTrue(err().startsWith("mcpulse: can't listen on 127.0.0.1:" + taken.getLocalPort()), err());
        }
    }

    /** Collects what serve prints so a test can wait for its banner. */
    private static final class PipedOutput extends ByteArrayOutputStream {
        synchronized String await(String text) throws InterruptedException {
            long end = System.currentTimeMillis() + 5000;
            while (!toString(StandardCharsets.UTF_8).contains(text) && System.currentTimeMillis() < end) {
                wait(50);
            }
            return toString(StandardCharsets.UTF_8);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            super.write(b, off, len);
            notifyAll();
        }
    }
}
