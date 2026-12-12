package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.FakeUdpServer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueryClientTest {
    static final int TOKEN = -1234567; // servers send tokens that overflow a signed int as text

    static FakeUdpServer server(Map<String, String> kv, List<String> players) throws Exception {
        return new FakeUdpServer(req -> {
            ByteBuffer b = ByteBuffer.wrap(req);
            if (b.get() != (byte) 0xFE || b.get() != (byte) 0xFD) {
                return null;
            }
            byte type = b.get();
            int session = b.getInt();
            if (type == 0x09) {
                byte[] token = (Integer.toUnsignedString(TOKEN) + "\0").getBytes(StandardCharsets.US_ASCII);
                return ByteBuffer.allocate(5 + token.length).put((byte) 0x09).putInt(session).put(token).array();
            }
            if (type == 0x00 && b.getInt() == TOKEN) {
                return QueryClient.encodeFullStat(session, kv, players);
            }
            return null;
        });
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
            assertEquals("Paper on 1.21.4-R0.1-SNAPSHOT", q.software());
            assertEquals(List.of("LuckPerms 5.4.141", "EssentialsX 2.21.0"), q.plugins());
            assertEquals(List.of("Steve", "Alex"), q.players());
            assertEquals(2, q.playersOnline());
            assertEquals(40, q.playersMax());
            assertEquals("world", q.map());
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
    void explainsAMissingQueryPort() throws Exception {
        try (FakeUdpServer server = new FakeUdpServer(p -> null)) {
            ProbeException e = assertThrows(ProbeException.class,
                    () -> new QueryClient(Duration.ofMillis(300)).query(server.address()));
            assertTrue(e.getMessage().contains("enable-query"), e.getMessage());
        }
    }

    @Test
    void rejectsAnswersForAnotherSession() {
        byte[] reply = ByteBuffer.allocate(8).put((byte) 0x09).putInt(99).put("1\0".getBytes()).array();
        assertThrows(ProbeException.class, () -> QueryClient.parseToken(reply, 7));
    }
}
