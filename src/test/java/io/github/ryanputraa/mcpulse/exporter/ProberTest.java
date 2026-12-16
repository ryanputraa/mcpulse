package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeJavaServer;
import io.github.ryanputraa.mcpulse.FakeUdpServer;
import io.github.ryanputraa.mcpulse.protocol.AddressGuard;
import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.SrvResolver;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ProberTest {

    static byte[] query(byte[] req, Map<String, String> kv, List<String> players) {
        return FakeUdpServer.queryReply(req, kv, players);
    }

    private static final Map<String, String> KV = Map.of(
            "hostname", "Hi", "plugins", "Paper on 1.21.4: LuckPerms 5.4; Vault 1.7", "numplayers", "1");

    @Test
    void queriesTheHostAndPortThatSrvLeadsTo() throws Exception {
        // play.example.net has an SRV record pointing at a server on a non-default port. Query
        // must go there too, on the same port by default, not to play.example.net:25565.
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 10, "\"x\""));
                FakeUdpServer q = FakeUdpServer.onPort(mc.port(), req -> query(req, KV, List.of("Steve")))) {
            assertEquals(mc.port(), q.port(), "TCP for the game and UDP for query share a port number");
            SrvResolver srv = (host, timeout) -> host.equals("play.example.net")
                    ? Optional.of(new HostPort("127.0.0.1", mc.port(), true))
                    : Optional.empty();
            ProbeResult r = new Prober(Duration.ofSeconds(2), srv).probe(Target.parse("s=play.example.net?query"));
            assertTrue(r.up(), r.error());
            assertNull(r.queryError());
            assertEquals(List.of("Steve"), r.query().players());
            assertEquals(new HostPort("127.0.0.1", mc.port(), true), r.query().address());
        }
    }

    @Test
    void anExplicitQueryPortWins() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 10, "\"x\""));
                FakeUdpServer q = new FakeUdpServer(req -> query(req, KV, List.of()))) {
            ProbeResult r = new Prober(Duration.ofSeconds(2), SrvResolver.NONE)
                    .probe(Target.parse("s=" + mc.address() + "?query=" + q.port()));
            assertNotNull(r.query(), r.queryError());
            assertEquals(List.of("LuckPerms 5.4", "Vault 1.7"), r.query().plugins());
        }
    }

    @Test
    void statusAndQueryShareOneBudget() throws Exception {
        // Both silent: the probe takes one timeout, not one for each.
        try (FakeJavaServer mc = new FakeJavaServer("{}");
                FakeUdpServer q = new FakeUdpServer(req -> null)) {
            mc.mode = FakeJavaServer.Mode.SILENT;
            long start = System.nanoTime();
            ProbeResult r = new Prober(Duration.ofMillis(600), SrvResolver.NONE)
                    .probe(Target.parse("s=" + mc.address() + "?query=" + q.port()));
            long took = (System.nanoTime() - start) / 1_000_000;
            assertFalse(r.up());
            assertNotNull(r.queryError());
            assertTrue(took < 1100, "took " + took + " ms");
            assertTrue(r.took().toMillis() >= 500, r.took().toString());
        }
    }

    @Test
    void theGuardAppliesAfterSrv() throws Exception {
        // The name typed is allowed, but its SRV record points somewhere that isn't.
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 10, "\"x\""))) {
            SrvResolver srv = (host, timeout) -> Optional.of(new HostPort("127.0.0.1", mc.port(), true));
            AddressGuard guard = ProbePolicy.allow(List.of("play.example.net")).guard();
            ProbeResult r = new Prober(Duration.ofSeconds(1), srv)
                    .probe(Target.parse("play.example.net"), Duration.ofSeconds(1), guard);
            assertFalse(r.up());
            assertTrue(r.error().contains("not in the --allow-target list"), r.error());
            assertEquals(0, mc.connections.get());
        }
    }

    @Test
    void writesQueryAndBedrockMetrics() throws Exception {
        try (FakeJavaServer mc = new FakeJavaServer(FakeJavaServer.status(1, 10, "\"x\""));
                FakeUdpServer q = new FakeUdpServer(req -> query(req, KV, List.of()));
                FakeUdpServer pe = new FakeUdpServer(req -> BedrockPinger.encodePong(BedrockPinger.pingTime(req), 1,
                        "MCPE;Bedrock;766;1.21.50;2;30;1;World;Survival;1;19132;19133;"))) {
            Prober prober = new Prober(Duration.ofSeconds(2), SrvResolver.NONE);
            MetricsWriter m = new MetricsWriter();
            Prober.write(m, prober.probe(Target.parse("java=" + mc.address() + "?query=" + q.port())));
            Prober.write(m, prober.probe(Target.parse("pe=bedrock://" + pe.address())));
            Prober.write(m, prober.probe(Target.parse("noquery=" + mc.address() + "?query=1")));
            String text = m.render();
            assertTrue(text.contains("minecraft_query_up{target=\"java\"} 1"), text);
            assertTrue(text.contains("minecraft_plugins{target=\"java\",software=\"Paper on 1.21.4\"} 2"), text);
            assertTrue(text.contains("minecraft_up{target=\"pe\",edition=\"bedrock\"} 1"), text);
            assertTrue(text.contains("minecraft_players_online{target=\"pe\"} 2"), text);
            assertTrue(text.contains("minecraft_server_info{target=\"pe\",version=\"1.21.50\",motd=\"Bedrock\"} 1"), text);
            assertTrue(text.contains("minecraft_query_up{target=\"noquery\"} 0"), text);
            ExporterServerTest.assertValidExposition(text);
        }
    }

    @Test
    void longLabelsAreCut() {
        assertEquals("short", Prober.label("short"));
        assertEquals("", Prober.label(null));
        String cut = Prober.label("x".repeat(500));
        assertEquals(Prober.MAX_LABEL_LENGTH + 3, cut.length());
        assertTrue(cut.endsWith("..."));
    }
}
