package io.github.ryanputraa.mcpulse.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The Java Edition Server List Ping (1.7 and later): handshake, status request, then a ping for
 * latency. This is what the multiplayer screen does, so it needs nothing enabled on the server.
 */
public final class JavaPinger {
    public static final int DEFAULT_PORT = 25565;
    private static final int MAX_STATUS_BYTES = 32767 * 4;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Duration timeout;
    private final SrvResolver srv;

    public JavaPinger(Duration timeout, SrvResolver srv) {
        this.timeout = timeout;
        this.srv = srv;
    }

    public JavaStatus ping(String address) throws ProbeException {
        HostPort typed = HostPort.parse(address, DEFAULT_PORT);
        // Like the game client, only follow SRV records when no port was typed.
        HostPort target = typed.portGiven() ? typed : srv.lookup(typed.host()).orElse(typed);
        return ping(typed, target);
    }

    JavaStatus ping(HostPort typed, HostPort target) throws ProbeException {
        int millis = (int) Math.max(1, timeout.toMillis());
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.host(), target.port()), millis);
            socket.setSoTimeout(millis);
            socket.setTcpNoDelay(true);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());

            long started = System.nanoTime();
            out.write(handshake(typed.host(), target.port()));
            out.write(new byte[] {0x01, 0x00}); // status request: length 1, packet 0x00
            out.flush();

            String json = readStatus(in);
            long statusNanos = System.nanoTime() - started;

            Duration latency = Duration.ofNanos(statusNanos);
            try {
                long token = System.currentTimeMillis();
                long sent = System.nanoTime();
                ByteArrayOutputStream ping = new ByteArrayOutputStream();
                ping.write(9); // length: packet id + 8-byte long
                ping.write(0x01);
                new DataOutputStream(ping).writeLong(token);
                out.write(ping.toByteArray());
                out.flush();
                VarInt.read(in);
                if (VarInt.read(in) == 0x01 && in.readLong() == token) {
                    latency = Duration.ofNanos(System.nanoTime() - sent);
                }
            } catch (IOException e) {
                // Some proxies close the connection after the status; the status round trip will do.
            }
            return parse(target, json, latency);
        } catch (ProbeException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            throw new ProbeException("timed out after " + millis + " ms", e);
        } catch (EOFException e) {
            throw new ProbeException("the server closed the connection before answering", e);
        } catch (IOException e) {
            throw new ProbeException(describe(e), e);
        }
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

    private static String readStatus(DataInputStream in) throws IOException {
        int length = VarInt.read(in);
        if (length <= 0 || length > MAX_STATUS_BYTES + 10) {
            throw new ProbeException("not a Minecraft status response (packet length " + length + ")");
        }
        int id = VarInt.read(in);
        if (id != 0x00) {
            throw new ProbeException("not a Minecraft status response (packet id " + id + ")");
        }
        int size = VarInt.read(in);
        if (size < 0 || size > MAX_STATUS_BYTES) {
            throw new ProbeException("status JSON has an impossible length " + size);
        }
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static JavaStatus parse(HostPort address, String json, Duration latency) throws ProbeException {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (IOException e) {
            throw new ProbeException("the server sent status that isn't valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new ProbeException("the server sent an empty status");
        }
        JsonNode version = root.path("version");
        JsonNode players = root.path("players");
        List<String> sample = new ArrayList<>();
        players.path("sample").forEach(p -> {
            String name = ChatText.stripFormatting(p.path("name").asText("")).strip();
            if (!name.isEmpty()) {
                sample.add(name);
            }
        });
        return new JavaStatus(
                address,
                ChatText.stripFormatting(version.path("name").asText("")).strip(),
                version.path("protocol").asInt(-1),
                players.path("online").asInt(0),
                players.path("max").asInt(0),
                List.copyOf(sample),
                ChatText.plain(root.get("description")),
                root.hasNonNull("favicon"),
                latency,
                json);
    }

    static String describe(IOException e) {
        String name = e.getClass().getSimpleName();
        return switch (name) {
            case "ConnectException" -> "connection refused";
            case "UnknownHostException" -> "unknown host " + e.getMessage();
            case "NoRouteToHostException" -> "no route to host";
            default -> e.getMessage() == null ? name : e.getMessage();
        };
    }
}
