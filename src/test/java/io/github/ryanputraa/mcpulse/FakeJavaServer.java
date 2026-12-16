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
import java.util.concurrent.atomic.AtomicInteger;

/** A tiny Java Edition server that answers the status handshake, for tests. */
public final class FakeJavaServer implements AutoCloseable {
    public record Handshake(int protocol, String host, int port, int nextState) {}

    public enum Mode {
        /** Status, then pong. */
        NORMAL,
        /** Status, then close without answering the ping. */
        NO_PONG,
        /** Accept the connection and say nothing. */
        SILENT,
        /** Answer with an HTTP error, as a web server on the wrong port would. */
        GARBAGE,
        /** Send {@link #raw} after the handshake, whatever it is, then close. */
        RAW,
        /** Send the status one byte at a time, each just inside the socket timeout. */
        TRICKLE,
        /** A server from before 1.7: close on a modern handshake, answer 0xFE with {@link #legacyReply}. */
        LEGACY
    }

    private final ServerSocket socket;
    private final Thread thread;
    public final CopyOnWriteArrayList<Handshake> handshakes = new CopyOnWriteArrayList<>();
    public final AtomicInteger connections = new AtomicInteger();
    public volatile String statusJson;
    public volatile Mode mode = Mode.NORMAL;
    public volatile byte[] raw = new byte[0];
    public volatile String legacyReply = "§1\u000074\u00001.6.4\u0000A Legacy Server\u00003\u000020";
    public volatile long trickleDelayMillis = 150;
    /** In LEGACY mode, reset a modern handshake's connection instead of closing it cleanly. */
    public volatile boolean resetModernHandshakes;

    public FakeJavaServer(String statusJson) throws IOException {
        this(statusJson, 0);
    }

    public FakeJavaServer(String statusJson, int port) throws IOException {
        this.statusJson = statusJson;
        this.socket = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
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
                connections.incrementAndGet();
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
            if (mode == Mode.LEGACY) {
                legacy(client, in, out);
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

            if (mode == Mode.RAW) {
                out.write(raw);
                out.flush();
                return;
            }
            byte[] packet = statusPacket(statusJson);
            if (mode == Mode.TRICKLE) {
                for (byte b : packet) {
                    out.write(b);
                    out.flush();
                    Thread.sleep(trickleDelayMillis);
                }
                return;
            }
            out.write(packet);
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

    /** Pre-1.7 servers: a modern handshake gets the connection closed; 0xFE gets a kick with the status. */
    private void legacy(Socket client, DataInputStream in, DataOutputStream out) throws IOException {
        int first = in.readUnsignedByte();
        if (first != 0xFE) {
            if (resetModernHandshakes) {
                client.setSoLinger(true, 0); // close() now sends RST
            }
            return; // what a 1.6 server does with a packet it doesn't know
        }
        out.writeByte(0xFF);
        out.writeShort(legacyReply.length());
        out.writeChars(legacyReply);
        out.flush();
    }

    /** A status response packet: length, id 0x00, then the JSON as a length-prefixed string. */
    public static byte[] statusPacket(String json) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        VarInt.write(body, 0x00);
        VarInt.write(body, bytes.length);
        body.writeBytes(bytes);
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        VarInt.write(packet, body.size());
        packet.writeBytes(body.toByteArray());
        return packet.toByteArray();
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
                 "favicon":"data:image/png;base64,iVBORw0KGgo=",
                 "enforcesSecureChat":true}
                """.formatted(max, online, motdJson);
    }
}
