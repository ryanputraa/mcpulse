package io.github.ryanputraa.mcpulse;

import io.github.ryanputraa.mcpulse.protocol.QueryClient;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** Answers each datagram with whatever the handler returns: nothing, one packet or several. */
public final class FakeUdpServer implements AutoCloseable {
    private final DatagramSocket socket;
    private final Thread thread;

    /** {@code handler} returns the answer to each datagram, or null for none. */
    public FakeUdpServer(UnaryOperator<byte[]> handler) throws IOException {
        this(0, single(handler));
    }

    /** Like the plain constructor, on a given port (say, the same number as a TCP server's). */
    public static FakeUdpServer onPort(int port, UnaryOperator<byte[]> handler) throws IOException {
        return new FakeUdpServer(port, single(handler));
    }

    /** {@code handler} returns every datagram to send back, in order. */
    public static FakeUdpServer replying(Function<byte[], List<byte[]>> handler) throws IOException {
        return new FakeUdpServer(0, handler);
    }

    private static Function<byte[], List<byte[]>> single(UnaryOperator<byte[]> handler) {
        return req -> {
            byte[] reply = handler.apply(req);
            return reply == null ? List.of() : List.of(reply);
        };
    }

    private FakeUdpServer(int port, Function<byte[], List<byte[]>> handler) throws IOException {
        socket = new DatagramSocket(port, InetAddress.getLoopbackAddress());
        thread = Thread.ofVirtual().start(() -> {
            byte[] buf = new byte[65536];
            while (!socket.isClosed()) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(p);
                    for (byte[] reply : handler.apply(Arrays.copyOf(buf, p.getLength()))) {
                        socket.send(new DatagramPacket(reply, reply.length, p.getSocketAddress()));
                    }
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    /**
     * What a query server sends back: challenge token 5 for a handshake, and a full stat with
     * {@code kv} and {@code players} for anything else.
     */
    public static byte[] queryReply(byte[] request, Map<String, String> kv, List<String> players) {
        ByteBuffer b = ByteBuffer.wrap(request);
        b.position(2);
        byte type = b.get();
        int session = b.getInt();
        if (type == 0x09) {
            return ByteBuffer.allocate(7).put((byte) 0x09).putInt(session)
                    .put("5\0".getBytes(StandardCharsets.US_ASCII)).array();
        }
        return QueryClient.encodeFullStat(session, kv, players);
    }

    public String address() {
        return "127.0.0.1:" + socket.getLocalPort();
    }

    public int port() {
        return socket.getLocalPort();
    }

    @Override
    public void close() {
        socket.close();
        thread.interrupt();
    }
}
