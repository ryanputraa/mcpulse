package io.github.ryanputraa.mcpulse.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Java Edition Server List Ping (1.7 and later): handshake, status request, then a ping for
 * latency. This is what the multiplayer screen does, so it needs nothing enabled on the server.
 * Servers older than 1.7 don't understand it; for them the pinger falls back to the legacy
 * {@code 0xFE} ping on a fresh connection.
 */
public final class JavaPinger {
    public static final int DEFAULT_PORT = 25565;
    /**
     * Largest status packet accepted. Vanilla caps the JSON at 32767 characters (under 100 KB of
     * UTF-8); some modded servers and proxies send more, so leave room, but never let a server
     * make us allocate whatever length it claims.
     */
    static final int MAX_PACKET_BYTES = 256 * 1024;
    /** Protocol number of 1.6.x, which the legacy ping announces. */
    private static final int LEGACY_PROTOCOL = 74;
    private static final byte[] STATUS_REQUEST = {0x01, 0x00}; // length 1, packet 0x00
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Duration timeout;
    private final SrvResolver srv;
    private final AddressGuard guard;

    public JavaPinger(Duration timeout, SrvResolver srv) {
        this(timeout, srv, AddressGuard.ALLOW_ALL);
    }

    public JavaPinger(Duration timeout, SrvResolver srv, AddressGuard guard) {
        this.timeout = timeout;
        this.srv = srv;
        this.guard = guard;
    }

    /** Pings an address as a player would type it; the whole exchange fits in the timeout. */
    public JavaStatus ping(String address) throws ProbeException {
        Deadline deadline = Deadline.after(timeout);
        HostPort typed = HostPort.parse(address, DEFAULT_PORT);
        return ping(typed, locate(typed, deadline), deadline);
    }

    /**
     * Where the game would connect for {@code typed}. Like the client, SRV records are only
     * followed when no port was typed, and never for an IP address.
     */
    public HostPort locate(HostPort typed, Deadline deadline) {
        if (typed.portGiven() || typed.isIpLiteral()) {
            return typed;
        }
        return srv.lookup(typed.host(), deadline.remaining()).orElse(typed);
    }

    /**
     * Pings {@code target}, telling it in the handshake that the player typed {@code typed}, since
     * proxies such as Velocity and BungeeCord route on that name.
     */
    public JavaStatus ping(HostPort typed, HostPort target, Deadline deadline) throws ProbeException {
        try {
            return modern(typed, target, deadline);
        } catch (NotModernException e) {
            try {
                return legacy(typed, target, deadline);
            } catch (ProbeException legacyFailed) {
                // The modern attempt's reason is the more useful one to show.
                throw new ProbeException(e.getMessage(), e.getCause());
            }
        }
    }

    private JavaStatus modern(HostPort typed, HostPort target, Deadline deadline) throws ProbeException {
        InetSocketAddress to = Net.resolve(target, guard);
        try (Socket socket = new Socket()) {
            socket.connect(to, deadline.remainingMillis());
            socket.setTcpNoDelay(true);
            DeadlineInputStream raw = new DeadlineInputStream(socket, deadline);
            DataInputStream in = new DataInputStream(raw);
            OutputStream out = socket.getOutputStream();
            try {
                long started = System.nanoTime();
                ByteArrayOutputStream request = new ByteArrayOutputStream();
                request.writeBytes(handshake(typed.host(), target.port()));
                request.writeBytes(STATUS_REQUEST);
                out.write(request.toByteArray());
                out.flush();

                String json = statusJson(readPacket(in, MAX_PACKET_BYTES));
                Duration latency = Duration.ofNanos(System.nanoTime() - started);
                JavaStatus status = parse(target, json, latency);
                return withLatency(status, pong(in, out).orElse(latency));
            } catch (EOFException e) {
                if (raw.count() == 0) {
                    throw new NotModernException("the server closed the connection before answering", e);
                }
                if (raw.first() == 0xFF) {
                    throw new NotModernException("the server answered with an old-style kick packet", e);
                }
                throw new ProbeException("the server closed the connection partway through its answer", e);
            } catch (ProbeException e) {
                // A pre-1.7 server kicks with 0xFF, which can also start a status packet's length.
                if (raw.first() == 0xFF) {
                    throw new NotModernException(e.getMessage(), e);
                }
                throw e;
            } catch (SocketTimeoutException e) {
                throw e;
            } catch (IOException e) {
                // An old server that closes with our handshake still unread makes the OS send a
                // reset rather than a clean close.
                if (raw.count() == 0) {
                    throw new NotModernException("the server reset the connection before answering", e);
                }
                throw e;
            }
        } catch (ProbeException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw deadline.timedOut(e);
        } catch (IOException e) {
            throw new ProbeException(Net.describe(e), e);
        }
    }

    /** Sends the ping packet and times the pong; empty when the server doesn't answer it. */
    private static Optional<Duration> pong(DataInputStream in, OutputStream out) {
        try {
            long token = System.nanoTime();
            byte[] ping = ByteBuffer.allocate(10).put((byte) 9).put((byte) 0x01).putLong(token).array();
            long sent = System.nanoTime();
            out.write(ping);
            out.flush();
            byte[] pong = readPacket(in, 64);
            long received = System.nanoTime();
            if (pong.length == 9 && pong[0] == 0x01 && ByteBuffer.wrap(pong, 1, 8).getLong() == token) {
                return Optional.of(Duration.ofNanos(received - sent));
            }
        } catch (IOException e) {
            // Some proxies close the connection after the status; the status round trip will do.
        }
        return Optional.empty();
    }

    private static JavaStatus withLatency(JavaStatus s, Duration latency) {
        return new JavaStatus(s.address(), s.versionName(), s.protocol(), s.playersOnline(), s.playersMax(),
                s.playerSample(), s.motd(), s.favicon(), latency, s.raw(), s.legacy());
    }

    static byte[] handshake(String host, int port) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        VarInt.write(body, 0x00); // packet id
        VarInt.write(body, -1); // protocol version: -1 by convention when only asking for status
        byte[] hostBytes = host.getBytes(StandardCharsets.UTF_8);
        VarInt.write(body, hostBytes.length);
        body.writeBytes(hostBytes);
        body.write((port >> 8) & 0xFF);
        body.write(port & 0xFF);
        VarInt.write(body, 1); // next state: status
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        VarInt.write(packet, body.size());
        packet.writeBytes(body.toByteArray());
        return packet.toByteArray();
    }

    /** Reads one length-prefixed packet (id and payload), refusing lengths over {@code max}. */
    static byte[] readPacket(DataInputStream in, int max) throws IOException {
        int length = VarInt.read(in);
        if (length <= 0 || length > max) {
            throw new ProbeException("not a Minecraft status response (packet length " + length + ")");
        }
        byte[] body = new byte[length];
        in.readFully(body);
        return body;
    }

    /** The JSON string inside a status response packet. */
    static String statusJson(byte[] packet) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(packet));
        try {
            int id = VarInt.read(in);
            if (id != 0x00) {
                throw new ProbeException("not a Minecraft status response (packet id " + id + ")");
            }
            int size = VarInt.read(in);
            if (size < 0 || size > in.available()) {
                throw new ProbeException("status JSON length " + size + " doesn't fit its packet");
            }
            byte[] bytes = new byte[size];
            in.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (EOFException e) {
            throw new ProbeException("the status packet was cut short", e);
        }
    }

    static JavaStatus parse(HostPort address, String json, Duration latency) throws ProbeException {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (IOException | UncheckedIOException e) {
            throw new ProbeException("the server sent status that isn't valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new ProbeException("the server sent an empty status");
        }
        JsonNode version = root.path("version");
        JsonNode players = root.path("players");
        List<String> sample = new ArrayList<>();
        if (players.path("sample").isArray()) {
            players.path("sample").forEach(p -> {
                String name = ChatText.clean(p.path("name").asText(""));
                if (!name.isEmpty()) {
                    sample.add(name);
                }
            });
        }
        JsonNode favicon = root.get("favicon");
        return new JavaStatus(
                address,
                ChatText.clean(version.path("name").asText("")),
                version.path("protocol").asInt(-1),
                players.path("online").asInt(0),
                players.path("max").asInt(0),
                List.copyOf(sample),
                ChatText.plain(root.get("description")),
                favicon != null && favicon.isTextual() ? favicon.asText() : null,
                latency,
                json,
                false);
    }

    private JavaStatus legacy(HostPort typed, HostPort target, Deadline deadline) throws ProbeException {
        InetSocketAddress to = Net.resolve(target, guard);
        try (Socket socket = new Socket()) {
            socket.connect(to, deadline.remainingMillis());
            socket.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(new DeadlineInputStream(socket, deadline));
            long sent = System.nanoTime();
            socket.getOutputStream().write(legacyPing(typed.host(), target.port()));
            socket.getOutputStream().flush();
            if (in.readUnsignedByte() != 0xFF) {
                throw new ProbeException("not a Minecraft server");
            }
            // The length is in UTF-16 units, so it can't exceed 128 KiB of bytes.
            byte[] text = new byte[in.readUnsignedShort() * 2];
            in.readFully(text);
            Duration latency = Duration.ofNanos(System.nanoTime() - sent);
            return parseLegacy(target, new String(text, StandardCharsets.UTF_16BE), latency);
        } catch (ProbeException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw deadline.timedOut(e);
        } catch (IOException e) {
            throw new ProbeException(Net.describe(e), e);
        }
    }

    /** The 1.6 ping: {@code FE 01}, then an {@code MC|PingHost} plugin message with the address. */
    static byte[] legacyPing(String host, int port) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        try {
            out.writeByte(0xFE);
            out.writeByte(0x01);
            out.writeByte(0xFA);
            String channel = "MC|PingHost";
            out.writeShort(channel.length());
            out.writeChars(channel);
            out.writeShort(7 + 2 * host.length());
            out.writeByte(LEGACY_PROTOCOL);
            out.writeShort(host.length());
            out.writeChars(host);
            out.writeInt(port);
        } catch (IOException e) {
            throw new UncheckedIOException(e); // can't happen writing to memory
        }
        return bytes.toByteArray();
    }

    /**
     * The kick message a pre-1.7 server answers a ping with: {@code §1\0protocol\0version\0motd\0
     * online\0max} from 1.4 on, or {@code motd§online§max} from Beta 1.8 to 1.3.
     */
    static JavaStatus parseLegacy(HostPort address, String text, Duration latency) throws ProbeException {
        if (text.startsWith("§1\0")) {
            String[] f = text.split("\0", -1);
            if (f.length < 6) {
                throw new ProbeException("unexpected legacy ping answer");
            }
            return new JavaStatus(address, ChatText.clean(f[2]), toInt(f[1], -1), toInt(f[4], 0), toInt(f[5], 0),
                    List.of(), ChatText.clean(f[3]), null, latency, text, true);
        }
        int max = text.lastIndexOf('§');
        int online = max > 0 ? text.lastIndexOf('§', max - 1) : -1;
        if (online < 0) {
            throw new ProbeException("unexpected legacy ping answer");
        }
        return new JavaStatus(address, "", -1, toInt(text.substring(online + 1, max), 0),
                toInt(text.substring(max + 1), 0), List.of(), ChatText.clean(text.substring(0, online)), null,
                latency, text, true);
    }

    private static int toInt(String s, int fallback) {
        try {
            return Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Reached the server, but it doesn't speak the 1.7+ protocol; worth a legacy ping. */
    private static final class NotModernException extends ProbeException {
        private static final long serialVersionUID = 1L;

        NotModernException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Applies what is left of the deadline as the socket timeout before every read. */
    private static final class DeadlineInputStream extends FilterInputStream {
        private final Socket socket;
        private final Deadline deadline;
        private long count;
        private int first = -1;

        DeadlineInputStream(Socket socket, Deadline deadline) throws IOException {
            super(socket.getInputStream());
            this.socket = socket;
            this.deadline = deadline;
        }

        long count() {
            return count;
        }

        int first() {
            return first;
        }

        @Override
        public int read() throws IOException {
            socket.setSoTimeout(deadline.remainingMillis());
            int b = super.read();
            if (b >= 0) {
                if (count == 0) {
                    first = b;
                }
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            socket.setSoTimeout(deadline.remainingMillis());
            int n = super.read(buf, off, len);
            if (n > 0) {
                if (count == 0) {
                    first = buf[off] & 0xFF;
                }
                count += n;
            }
            return n;
        }
    }
}
