package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeUdpServer;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class QueryClientTest {
    static final int TOKEN = -1234567; // servers send tokens that overflow a signed int as text

    /** A query server; {@code extra} may add packets before the real answer. */
    static FakeUdpServer server(Map<String, String> kv, List<String> players,
            Function<Integer, List<byte[]>> extra) throws Exception {
        return FakeUdpServer.replying(req -> {
            ByteBuffer b = ByteBuffer.wrap(req);
            if (b.get() != (byte) 0xFE || b.get() != (byte) 0xFD) {
                return List.of();
            }
            byte type = b.get();
            int session = b.getInt();
            List<byte[]> out = new ArrayList<>(extra.apply(session));
            if (type == 0x09) {
                byte[] token = (Integer.toUnsignedString(TOKEN) + "\0").getBytes(StandardCharsets.US_ASCII);
                out.add(ByteBuffer.allocate(5 + token.length).put((byte) 0x09).putInt(session).put(token).array());
            } else if (type == 0x00 && b.getInt() == TOKEN) {
                out.add(QueryClient.encodeFullStat(session, kv, players));
            }
            return out;
        });
    }

    static FakeUdpServer server(Map<String, String> kv, List<String> players) throws Exception {
        return server(kv, players, session -> List.of());
    }

    static Map<String, String> paperKv() {
        Map<String, String> kv = new LinkedHashMap<>();
        kv.put("hostname", "§aA Paper Server");
        kv.put("gametype", "SMP");
        kv.put("game_id", "MINECRAFT");
        kv.put("version", "1.21.4");
        kv.put("plugins", "Paper on 1.21.4-R0.1-SNAPSHOT: LuckPerms 5.4.141; EssentialsX 2.21.0");
        kv.put("map", "world");
        kv.put("numplayers", "2");
        kv.put("maxplayers", "40");
        kv.put("hostport", "25565");
        kv.put("hostip", "0.0.0.0");
        return kv;
    }

    @Test
    void readsPlayersAndPlugins() throws Exception {
        try (FakeUdpServer server = server(paperKv(), List.of("Steve", "Alex"))) {
            QueryResult q = new QueryClient(Duration.ofSeconds(2)).query(server.address());
            assertEquals("A Paper Server", q.motd());
            assertEquals("SMP", q.gameType());
            assertEquals("1.21.4", q.version());
            assertEquals("Paper on 1.21.4-R0.1-SNAPSHOT", q.software());
            assertEquals(List.of("LuckPerms 5.4.141", "EssentialsX 2.21.0"), q.plugins());
            assertEquals(List.of("Steve", "Alex"), q.players());
            assertEquals(2, q.playersOnline());
            assertEquals(40, q.playersMax());
            assertEquals("world", q.map());
            assertEquals("MINECRAFT", q.raw().get("game_id"));
        }
    }

    @Test
    void readsAFullStatLargerThanEightKilobytes() throws Exception {
        // 1000 players make a stat of about 17 KB, all in one datagram.
        List<String> players = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            players.add("Player_" + String.format("%05d", i));
        }
        Map<String, String> kv = paperKv();
        kv.put("numplayers", "1000");
        try (FakeUdpServer server = server(kv, players)) {
            QueryResult q = new QueryClient(Duration.ofSeconds(2)).query(server.address());
            assertEquals(1000, q.players().size());
            assertEquals("Player_00999", q.players().getLast());
        }
    }

    @Test
    void vanillaServersHaveNoPluginList() throws Exception {
        Map<String, String> kv = paperKv();
        kv.put("plugins", "");
        try (FakeUdpServer server = server(kv, List.of())) {
            QueryResult q = new QueryClient(Duration.ofSeconds(2)).query(server.address());
            assertEquals("", q.software());
            assertEquals(List.of(), q.plugins());
            assertEquals(List.of(), q.players());
        }
    }

    @Test
    void softwareWithoutPlugins() throws Exception {
        Map<String, String> kv = paperKv();
        kv.put("plugins", "CraftBukkit on Bukkit 1.21");
        try (FakeUdpServer server = server(kv, List.of())) {
            QueryResult q = new QueryClient(Duration.ofSeconds(2)).query(server.address());
            assertEquals("CraftBukkit on Bukkit 1.21", q.software());
            assertEquals(List.of(), q.plugins());
        }
    }

    @Test
    void ignoresAnswersForAnotherSession() throws Exception {
        // A stray answer for some other session arrives first and must not be mistaken for ours.
        try (FakeUdpServer server = server(paperKv(), List.of("Steve"), session -> List.of(
                ByteBuffer.allocate(8).put((byte) 0x09).putInt(session ^ 0x01010101).put("1\0".getBytes()).array(),
                new byte[] {0x09}))) {
            QueryResult q = new QueryClient(Duration.ofSeconds(2)).query(server.address());
            assertEquals(List.of("Steve"), q.players());
        }
    }

    @Test
    void retriesALostHandshake() throws Exception {
        AtomicInteger handshakes = new AtomicInteger();
        FakeUdpServer real = server(paperKv(), List.of("Alex"));
        // A relay that drops the first handshake and forwards everything else to the real server.
        try (real; DatagramSocket relay = new DatagramSocket();
                FakeUdpServer lossy = FakeUdpServer.replying(req -> {
                    if (req.length > 2 && req[2] == 0x09 && handshakes.incrementAndGet() == 1) {
                        return List.of();
                    }
                    try {
                        relay.setSoTimeout(1000);
                        relay.send(new java.net.DatagramPacket(req, req.length,
                                java.net.InetAddress.getLoopbackAddress(), real.port()));
                        java.net.DatagramPacket answer = new java.net.DatagramPacket(new byte[65536], 65536);
                        relay.receive(answer);
                        return List.of(java.util.Arrays.copyOf(answer.getData(), answer.getLength()));
                    } catch (java.io.IOException e) {
                        return List.of();
                    }
                })) {
            QueryResult q = new QueryClient(Duration.ofSeconds(2)).query(lossy.address());
            assertEquals(List.of("Alex"), q.players());
            assertEquals(2, handshakes.get());
        }
    }

    @Test
    void explainsAMissingQueryPort() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> null)) {
            long start = System.nanoTime();
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new QueryClient(Duration.ofMillis(300)).query(server.address()));
            assertTrue(e.getMessage().contains("enable-query"), e.getMessage());
            assertTrue((System.nanoTime() - start) / 1_000_000 < 1000);
        }
    }

    @Test
    void theWholeQueryFitsInTheTimeout() throws Exception {
        // The handshake is answered, the stat never is: the timeout covers both, not each.
        try (FakeUdpServer silentStat = FakeUdpServer.replying(req -> req[2] == 0x09
                ? List.of(ByteBuffer.allocate(8).put((byte) 0x09).put(req, 3, 4).put("5\0".getBytes()).array())
                : List.of())) {
            long start = System.nanoTime();
            assertThrows(ProbeException.class,
                    () -> new QueryClient(Duration.ofMillis(400)).query(silentStat.address()));
            long took = (System.nanoTime() - start) / 1_000_000;
            assertTrue(took < 700, "took " + took + " ms");
        }
    }

    @Test
    void rejectsAnswersForAnotherSession() {
        byte[] reply = ByteBuffer.allocate(8).put((byte) 0x09).putInt(99).put("1\0".getBytes()).array();
        assertThrows(ProbeException.class, () -> QueryClient.parseToken(reply, 7));
        byte[] notANumber = ByteBuffer.allocate(8).put((byte) 0x09).putInt(7).put("x\0".getBytes()).array();
        assertThrows(ProbeException.class, () -> QueryClient.parseToken(notANumber, 7));
        assertThrows(ProbeException.class,
                () -> QueryClient.parseFullStat(new HostPort("h", 1, true), new byte[] {0, 0, 0, 0, 7}, 7));
    }

    @Test
    void survivesATruncatedStat() throws Exception {
        byte[] full = QueryClient.encodeFullStat(7, paperKv(), List.of("Steve", "Alex"));
        for (int cut = 16; cut < full.length; cut += 7) {
            byte[] part = java.util.Arrays.copyOf(full, cut);
            QueryResult q = QueryClient.parseFullStat(new HostPort("h", 1, true), part, 7);
            assertTrue(q.players().size() <= 2);
        }
    }
}
