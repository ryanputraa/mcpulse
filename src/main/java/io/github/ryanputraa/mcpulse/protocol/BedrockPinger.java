package io.github.ryanputraa.mcpulse.protocol;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/** Bedrock Edition status through RakNet's unconnected ping, the same packet the server list uses. */
public final class BedrockPinger {
    public static final int DEFAULT_PORT = 19132;
    static final byte[] MAGIC = {
        0x00, (byte) 0xff, (byte) 0xff, 0x00, (byte) 0xfe, (byte) 0xfe, (byte) 0xfe, (byte) 0xfe,
        (byte) 0xfd, (byte) 0xfd, (byte) 0xfd, (byte) 0xfd, 0x12, 0x34, 0x56, 0x78
    };
    private static final byte UNCONNECTED_PING = 0x01;
    private static final byte UNCONNECTED_PONG = 0x1c;
    private static final int ATTEMPTS = 2;

    private final Duration timeout;
    private final AddressGuard guard;

    public BedrockPinger(Duration timeout) {
        this(timeout, AddressGuard.ALLOW_ALL);
    }

    public BedrockPinger(Duration timeout, AddressGuard guard) {
        this.timeout = timeout;
        this.guard = guard;
    }

    public BedrockStatus ping(String address) throws ProbeException {
        return ping(HostPort.parse(address, DEFAULT_PORT), Deadline.after(timeout));
    }

    /**
     * Pings {@code target}, sending a second ping halfway through the time left if the first gets
     * no answer, since UDP can lose a packet. Each ping carries its own number in the time field,
     * which the server echoes, so a late answer to the first ping is still timed correctly.
     */
    public BedrockStatus ping(HostPort target, Deadline deadline) throws ProbeException {
        InetSocketAddress to = Net.resolve(target, guard);
        // Connecting a UDP socket makes the OS drop datagrams from anyone but the server.
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(to);
            long base = ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE / 2);
            long guid = ThreadLocalRandom.current().nextLong();
            long[] sentAt = new long[ATTEMPTS];
            byte[] buf = new byte[65536];
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                byte[] ping = ping(base + attempt, guid);
                sentAt[attempt] = System.nanoTime();
                socket.send(new DatagramPacket(ping, ping.length));
                long waitUntil = sentAt[attempt] + deadline.remaining().toNanos() / (ATTEMPTS - attempt);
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
                    long received = System.nanoTime();
                    byte[] packet = Arrays.copyOf(buf, reply.getLength());
                    if (packet.length == 0 || packet[0] != UNCONNECTED_PONG) {
                        continue; // something else the server sent; keep waiting for the pong
                    }
                    Pong pong = readPong(packet);
                    long which = pong.time() - base;
                    // Servers are meant to echo the time; if one doesn't, time from the last ping.
                    long sent = which >= 0 && which <= attempt ? sentAt[(int) which] : sentAt[attempt];
                    return fromServerId(target, pong.serverId(), Duration.ofNanos(received - sent));
                }
            }
            throw new ProbeException("no answer after " + deadline.budget().toMillis() + " ms");
        } catch (ProbeException e) {
            throw e;
        } catch (PortUnreachableException e) {
            throw new ProbeException("nothing is listening on UDP port " + target.port(), e);
        } catch (IOException e) {
            throw new ProbeException(Net.describe(e), e);
        }
    }

    static byte[] ping(long time, long clientGuid) {
        ByteBuffer b = ByteBuffer.allocate(1 + 8 + MAGIC.length + 8);
        b.put(UNCONNECTED_PING).putLong(time).put(MAGIC).putLong(clientGuid);
        return b.array();
    }

    /** Builds a pong; used by tests and handy for anyone writing a fake server. */
    public static byte[] encodePong(long time, long serverGuid, String serverId) {
        byte[] id = serverId.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(1 + 8 + 8 + MAGIC.length + 2 + id.length);
        b.put(UNCONNECTED_PONG).putLong(time).putLong(serverGuid).put(MAGIC).putShort((short) id.length).put(id);
        return b.array();
    }

    /** The time field of a ping, which the pong must echo. */
    public static long pingTime(byte[] ping) {
        return ByteBuffer.wrap(ping, 1, 8).getLong();
    }

    private record Pong(long time, String serverId) {}

    private static Pong readPong(byte[] packet) throws ProbeException {
        try {
            ByteBuffer b = ByteBuffer.wrap(packet);
            if (b.get() != UNCONNECTED_PONG) {
                throw new ProbeException("not a RakNet unconnected pong");
            }
            long time = b.getLong(); // echoed from the ping
            b.getLong(); // server GUID
            byte[] magic = new byte[MAGIC.length];
            b.get(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new ProbeException("RakNet magic bytes don't match");
            }
            int length = Short.toUnsignedInt(b.getShort());
            byte[] text = new byte[length];
            b.get(text);
            return new Pong(time, new String(text, StandardCharsets.UTF_8));
        } catch (BufferUnderflowException e) {
            throw new ProbeException("the pong was cut short", e);
        }
    }

    static BedrockStatus parse(HostPort address, byte[] packet, Duration latency) throws ProbeException {
        return fromServerId(address, readPong(packet).serverId(), latency);
    }

    /**
     * The server ID string: {@code MCPE;motd;protocol;version;online;max;guid;level;gamemode;...}.
     * Older servers stop after the player counts, so every field past those is optional.
     */
    static BedrockStatus fromServerId(HostPort address, String raw, Duration latency) throws ProbeException {
        String[] f = raw.split(";", -1);
        if (f.length < 6) {
            throw new ProbeException("unexpected server ID: " + ChatText.oneLine(raw, 80));
        }
        return new BedrockStatus(
                address,
                ChatText.clean(f[0]),
                ChatText.clean(f[1]),
                parseInt(f[2]),
                ChatText.clean(f[3]),
                parseInt(f[4]),
                parseInt(f[5]),
                f.length > 7 ? ChatText.clean(f[7]) : "",
                f.length > 8 ? ChatText.clean(f[8]) : "",
                latency,
                raw);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
