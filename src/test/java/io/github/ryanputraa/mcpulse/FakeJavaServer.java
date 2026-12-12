package io.github.ryanputraa.mcpulse;

import io.github.ryanputraa.mcpulse.protocol.VarInt;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;

/** A tiny Java Edition server that answers the status handshake, for tests. */
public final class FakeJavaServer implements AutoCloseable {
    public record Handshake(int protocol, String host, int port, int nextState) {}

    public enum Mode { NORMAL, NO_PONG, SILENT, GARBAGE }

    private final ServerSocket socket;
    private final Thread thread;
    public final CopyOnWriteArrayList<Handshake> handshakes = new CopyOnWriteArrayList<>();
    public volatile String statusJson;
    public volatile Mode mode = Mode.NORMAL;

    public FakeJavaServer(String statusJson) throws IOException {
        this.statusJson = statusJson;
        this.socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        this.thread = Thread.ofVirtual().start(this::loop);
    }

    public int port() {
        return socket.getLocalPort();
    }

    public String address() {
        return "127.0.0.1:" + port();
    }

    private void loop() {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                Thread.ofVirtual().start(() -> handle(client));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void handle(Socket client) {
        try (client) {
            DataInputStream in = new DataInputStream(client.getInputStream());
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            if (mode == Mode.SILENT) {
                Thread.sleep(10_000);
                return;
            }
            if (mode == Mode.GARBAGE) {
                out.write("HTTP/1.1 400 Bad Request\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            VarInt.read(in); // length
            VarInt.read(in); // id 0x00
            int protocol = VarInt.read(in);
            byte[] host = new byte[VarInt.read(in)];
            in.readFully(host);
            int port = in.readUnsignedShort();
            int next = VarInt.read(in);
            handshakes.add(new Handshake(protocol, new String(host, StandardCharsets.UTF_8), port, next));
            VarInt.read(in); // status request length
            VarInt.read(in); // status request id

            byte[] json = statusJson.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            VarInt.write(body, 0x00);
            VarInt.write(body, json.length);
            body.writeBytes(json);
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
            VarInt.write(packet, body.size());
            packet.writeBytes(body.toByteArray());
            out.write(packet.toByteArray());
            out.flush();
            if (mode == Mode.NO_PONG) {
                return;
            }
            VarInt.read(in);
            VarInt.read(in);
            long token = in.readLong();
            out.write(9);
            out.write(0x01);
            out.writeLong(token);
            out.flush();
        } catch (IOException | InterruptedException e) {
            // the test client went away
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
        thread.interrupt();
    }

    public static String status(int online, int max, String motdJson) {
        return """
                {"version":{"name":"Paper 1.21.4","protocol":769},
                 "players":{"max":%d,"online":%d,"sample":[{"name":"Steve","id":"00000000-0000-0000-0000-000000000001"},
                                                          {"name":"§aAlex","id":"00000000-0000-0000-0000-000000000002"}]},
                 "description":%s,
                 "favicon":"data:image/png;base64,AAAA",
                 "enforcesSecureChat":true}
                """.formatted(max, online, motdJson);
    }
}
