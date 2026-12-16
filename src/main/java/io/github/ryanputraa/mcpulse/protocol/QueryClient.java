package io.github.ryanputraa.mcpulse.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.PortUnreachableException;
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

    private static final int ATTEMPTS = 2;

    private final Duration timeout;
    private final AddressGuard guard;

    public QueryClient(Duration timeout) {
        this(timeout, AddressGuard.ALLOW_ALL);
    }

    public QueryClient(Duration timeout, AddressGuard guard) {
        this.timeout = timeout;
        this.guard = guard;
    }

    public QueryResult query(String address) throws ProbeException {
        return query(HostPort.parse(address, JavaPinger.DEFAULT_PORT), Deadline.after(timeout));
    }

    /** Asks for a challenge token, then for the full stat; both must arrive before the deadline. */
    public QueryResult query(HostPort target, Deadline deadline) throws ProbeException {
        InetSocketAddress to = Net.resolve(target, guard);
        int session = ThreadLocalRandom.current().nextInt() & 0x0F0F0F0F;
        // Connecting a UDP socket makes the OS drop datagrams from anyone but the server.
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(to);
            byte[] handshake = exchange(socket, request(TYPE_HANDSHAKE, session, null), TYPE_HANDSHAKE, session,
                    deadline);
            int token = parseToken(handshake, session);
            byte[] stat = exchange(socket, request(TYPE_STAT, session, token), TYPE_STAT, session, deadline);
            return parseFullStat(target, stat, session);
        } catch (SocketTimeoutException e) {
            throw new ProbeException("no query answer; is enable-query=true and the UDP port open?", e);
        } catch (PortUnreachableException e) {
            throw new ProbeException("nothing is listening on UDP port " + target.port()
                    + "; is enable-query=true?", e);
        } catch (ProbeException e) {
            throw e;
        } catch (IOException e) {
            throw new ProbeException(Net.describe(e), e);
        }
    }

    /**
     * Sends {@code request} and waits for an answer of the same type and session, sending it once
     * more halfway through the time left in case either packet was lost. Datagrams that don't
     * match are ignored.
     */
    private static byte[] exchange(DatagramSocket socket, byte[] request, byte type, int session,
            Deadline deadline) throws IOException {
        byte[] buf = new byte[65536]; // a full stat is one datagram, however many players are online
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            long sent = System.nanoTime();
            socket.send(new DatagramPacket(request, request.length));
            long waitUntil = sent + deadline.remaining().toNanos() / (ATTEMPTS - attempt);
            while (true) {
                long left = waitUntil - System.nanoTime();
                if (left <= 0) {
                    break;
                }
                socket.setSoTimeout((int) Math.max(1, left / 1_000_000));
                DatagramPacket reply = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(reply);
                } catch (SocketTimeoutException e) {
                    break;
                }
                byte[] packet = Arrays.copyOf(buf, reply.getLength());
                if (packet.length >= 5 && packet[0] == type && ByteBuffer.wrap(packet, 1, 4).getInt() == session) {
                    return packet;
                }
            }
        }
        throw new SocketTimeoutException("no answer");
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
        String text = cString(packet, 5).text();
        try {
            // The token is sent as decimal text and may not fit an unsigned int, so parse as long.
            return (int) Long.parseLong(text.strip());
        } catch (NumberFormatException e) {
            throw new ProbeException("bad query challenge token " + ChatText.oneLine(text, 20));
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
            CString key = cString(packet, pos);
            pos = key.next();
            if (key.text().isEmpty()) {
                break;
            }
            CString value = cString(packet, pos);
            pos = value.next();
            kv.put(key.text(), value.text());
        }
        List<String> players = new ArrayList<>();
        int marker = indexOf(packet, PLAYER_MARKER, Math.max(0, pos - 1));
        if (marker >= 0) {
            pos = marker + PLAYER_MARKER.length;
            while (pos < packet.length) {
                CString name = cString(packet, pos);
                pos = name.next();
                if (name.text().isEmpty()) {
                    break;
                }
                players.add(ChatText.clean(name.text()));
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
                ChatText.clean(kv.getOrDefault("hostname", "")),
                ChatText.clean(kv.getOrDefault("gametype", "")),
                ChatText.clean(kv.getOrDefault("version", "")),
                ChatText.clean(software),
                plugins.stream().map(ChatText::clean).toList(),
                ChatText.clean(kv.getOrDefault("map", "")),
                toInt(kv.get("numplayers")),
                toInt(kv.get("maxplayers")),
                List.copyOf(players),
                Map.copyOf(kv));
    }

    /** A NUL-terminated string and the index just after its NUL. */
    private record CString(String text, int next) {}

    private static CString cString(byte[] data, int from) {
        int end = from;
        while (end < data.length && data[end] != 0) {
            end++;
        }
        String text = new String(data, from, end - from, StandardCharsets.UTF_8);
        return new CString(text, Math.min(end + 1, data.length));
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
