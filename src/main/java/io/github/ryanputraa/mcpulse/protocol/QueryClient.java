package io.github.ryanputraa.mcpulse.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** Client for the UDP query protocol that Java Edition servers offer with {@code enable-query}. */
public final class QueryClient {
    private static final byte TYPE_HANDSHAKE = 0x09;
    private static final byte TYPE_STAT = 0x00;
    /** "splitnum\0\x80\0" before the key/value section. */
    private static final int KV_PADDING = 11;
    /** "\x01player_\0\0" before the player list. */
    private static final byte[] PLAYER_MARKER = "\u0001player_\u0000\u0000".getBytes(StandardCharsets.ISO_8859_1);

    private final Duration timeout;

    public QueryClient(Duration timeout) {
        this.timeout = timeout;
    }

    public QueryResult query(String address) throws ProbeException {
        HostPort target = HostPort.parse(address, JavaPinger.DEFAULT_PORT);
        int session = ThreadLocalRandom.current().nextInt() & 0x0F0F0F0F;
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout((int) Math.max(1, timeout.toMillis()));
            InetSocketAddress to = new InetSocketAddress(target.host(), target.port());
            if (to.isUnresolved()) {
                throw new ProbeException("unknown host " + target.host());
            }
            byte[] handshake = exchange(socket, to, request(TYPE_HANDSHAKE, session, null));
            int token = parseToken(handshake, session);
            byte[] stat = exchange(socket, to, request(TYPE_STAT, session, token));
            return parseFullStat(target, stat, session);
        } catch (SocketTimeoutException e) {
            throw new ProbeException("no query answer; is enable-query=true and the UDP port open?", e);
        } catch (ProbeException e) {
            throw e;
        } catch (IOException e) {
            throw new ProbeException(JavaPinger.describe(e), e);
        }
    }

    private static byte[] exchange(DatagramSocket socket, InetSocketAddress to, byte[] request) throws IOException {
        socket.send(new DatagramPacket(request, request.length, to));
        byte[] buf = new byte[8192];
        DatagramPacket reply = new DatagramPacket(buf, buf.length);
        socket.receive(reply);
        return Arrays.copyOf(buf, reply.getLength());
    }

    static byte[] request(byte type, int session, Integer token) {
        ByteBuffer b = ByteBuffer.allocate(token == null ? 7 : 15);
        b.put((byte) 0xFE).put((byte) 0xFD).put(type).putInt(session);
        if (token != null) {
            b.putInt(token).putInt(0); // the four zero bytes ask for the full stat, not the basic one
        }
        return b.array();
    }

    static int parseToken(byte[] packet, int session) throws ProbeException {
        ByteBuffer b = ByteBuffer.wrap(packet);
        if (packet.length < 6 || b.get() != TYPE_HANDSHAKE || b.getInt() != session) {
            throw new ProbeException("unexpected query handshake answer");
        }
        String text = cString(packet, 5)[0];
        try {
            // The token is sent as decimal text and may not fit an unsigned int, so parse as long.
            return (int) Long.parseLong(text.strip());
        } catch (NumberFormatException e) {
            throw new ProbeException("bad query challenge token " + text);
        }
    }

    static QueryResult parseFullStat(HostPort address, byte[] packet, int session) throws ProbeException {
        ByteBuffer b = ByteBuffer.wrap(packet);
        if (packet.length < 5 + KV_PADDING || b.get() != TYPE_STAT || b.getInt() != session) {
            throw new ProbeException("unexpected query stat answer");
        }
        int pos = 5 + KV_PADDING;
        Map<String, String> kv = new LinkedHashMap<>();
        while (pos < packet.length) {
            String[] key = cString(packet, pos);
            pos = Integer.parseInt(key[1]);
            if (key[0].isEmpty()) {
                break;
            }
            String[] value = cString(packet, pos);
            pos = Integer.parseInt(value[1]);
            kv.put(key[0], value[0]);
        }
        List<String> players = new ArrayList<>();
        int marker = indexOf(packet, PLAYER_MARKER, Math.max(0, pos - 1));
        if (marker >= 0) {
            pos = marker + PLAYER_MARKER.length;
            while (pos < packet.length) {
                String[] name = cString(packet, pos);
                pos = Integer.parseInt(name[1]);
                if (name[0].isEmpty()) {
                    break;
                }
                players.add(name[0]);
            }
        }
        String pluginsField = kv.getOrDefault("plugins", "");
        String software = "";
        List<String> plugins = new ArrayList<>();
        if (!pluginsField.isBlank()) {
            // Bukkit-family servers send "Paper on 1.21.4: LuckPerms 5.4; EssentialsX 2.21".
            int colon = pluginsField.indexOf(':');
            software = (colon < 0 ? pluginsField : pluginsField.substring(0, colon)).strip();
            if (colon >= 0) {
                for (String p : pluginsField.substring(colon + 1).split(";")) {
                    if (!p.isBlank()) {
                        plugins.add(p.strip());
                    }
                }
            }
        }
        return new QueryResult(
                address,
                ChatText.stripFormatting(kv.getOrDefault("hostname", "")).strip(),
                kv.getOrDefault("gametype", ""),
                kv.getOrDefault("version", ""),
                software,
                List.copyOf(plugins),
                kv.getOrDefault("map", ""),
                toInt(kv.get("numplayers")),
                toInt(kv.get("maxplayers")),
                List.copyOf(players),
                Map.copyOf(kv));
    }

    /** Reads a NUL-terminated string at {@code from}; returns the text and the index after the NUL. */
    private static String[] cString(byte[] data, int from) {
        int end = from;
        while (end < data.length && data[end] != 0) {
            end++;
        }
        String text = new String(data, from, end - from, StandardCharsets.UTF_8);
        return new String[] {text, Integer.toString(Math.min(end + 1, data.length))};
    }

    private static int indexOf(byte[] data, byte[] needle, int from) {
        outer:
        for (int i = from; i <= data.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static int toInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Builds a full-stat answer; used by tests and handy for anyone writing a fake server. */
    public static byte[] encodeFullStat(int session, Map<String, String> kv, List<String> players) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TYPE_STAT);
        out.writeBytes(ByteBuffer.allocate(4).putInt(session).array());
        out.writeBytes("splitnum\u0000\u0080\u0000".getBytes(StandardCharsets.ISO_8859_1));
        kv.forEach((k, v) -> {
            out.writeBytes(k.getBytes(StandardCharsets.UTF_8));
            out.write(0);
            out.writeBytes(v.getBytes(StandardCharsets.UTF_8));
            out.write(0);
        });
        out.write(0);
        out.writeBytes(PLAYER_MARKER);
        for (String p : players) {
            out.writeBytes(p.getBytes(StandardCharsets.UTF_8));
            out.write(0);
        }
        out.write(0);
        return out.toByteArray();
    }
}
