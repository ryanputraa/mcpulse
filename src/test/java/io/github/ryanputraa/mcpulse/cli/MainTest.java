package io.github.ryanputraa.mcpulse.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ryanputraa.mcpulse.FakeJavaServer;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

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

    @Test
    void printsAReadableStatus() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(2, 10, "\"§bSkyblock\""))) {
            assertEquals(0, run("status", mc.address()));
            String text = out();
            assertTrue(text.contains("(Java Edition)"), text);
            assertTrue(text.contains("Paper 1.21.4 (protocol 769)"), text);
            assertTrue(text.contains("2 / 10: Steve, Alex"), text);
            assertTrue(text.contains("Skyblock"), text);
        }
    }

    @Test
    void printsJson() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(2, 10, "\"hi\""))) {
            assertEquals(0, run("status", mc.address(), "--json", "--timeout", "2"));
            JsonNode doc = new ObjectMapper().readTree(out());
            assertEquals("java", doc.get("edition").asText());
            assertEquals(2, doc.get("online").asInt());
            assertEquals("Alex", doc.get("sample").get(1).asText());
            assertTrue(doc.get("favicon").asBoolean());
        }
    }

    @Test
    void reportsQueryFailureWithoutFailingTheStatus() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(0, 10, "\"hi\""))) {
            assertEquals(0, run("status", mc.address(), "--query", "--json", "--timeout", "0.3"));
            assertTrue(new ObjectMapper().readTree(out()).get("queryError").asText().contains("enable-query"));
        }
    }

    @Test
    void exitsTwoWhenTheServerIsDown() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        assertEquals(2, run("status", "127.0.0.1:" + port));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("connection refused"));

        out.reset();
        assertEquals(2, run("status", "127.0.0.1:" + port, "--json"));
        JsonNode doc = new ObjectMapper().readTree(out());
        assertEquals(false, doc.get("online").asBoolean());
    }

    @Test
    void exitsOneOnUsageMistakes() {
        assertEquals(1, run());
        assertEquals(1, run("status"));
        assertEquals(1, run("status", "a", "b"));
        assertEquals(1, run("status", "a", "--bogus"));
        assertEquals(1, run("status", "bedrock://a", "--query"));
        assertEquals(1, run("serve"));
        assertEquals(1, run("serve", "--target", "a=x", "--target", "a=y"));
        assertEquals(1, run("frobnicate"));
    }

    @Test
    void printsTheVersion() {
        assertEquals(0, run("--version"));
        assertEquals("mcpulse 0.1.0", out().strip());
    }
}
