package io.github.ryanputraa.mcpulse.protocol;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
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

    public BedrockPinger(Duration timeout) {
        this.timeout = timeout;
    }

    public BedrockStatus ping(String address) throws ProbeException {
        HostPort target = HostPort.parse(address, DEFAULT_PORT);
        // UDP can lose a packet, so give it a second try inside the same overall timeout.
        int perTry = (int) Math.max(1, timeout.toMillis() / ATTEMPTS);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(perTry);
            InetSocketAddress to = new InetSocketAddress(target.host(), target.port());
            if (to.isUnresolved()) {
                throw new ProbeException("unknown host " + target.host());
            }
            for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                long time = System.currentTimeMillis();
                byte[] ping = ping(time, ThreadLocalRandom.current().nextLong());
                long sent = System.nanoTime();
                socket.send(new DatagramPacket(ping, ping.length, to));
                byte[] buf = new byte[2048];
                DatagramPacket reply = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(reply);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                Duration latency = Duration.ofNanos(System.nanoTime() - sent);
                return parse(target, Arrays.copyOf(buf, reply.getLength()), latency);
            }
            throw new ProbeException("no answer after " + timeout.toMillis() + " ms");
        } catch (ProbeException e) {
            throw e;
        } catch (IOException e) {
            throw new ProbeException(JavaPinger.describe(e), e);
        }
    }

    static byte[] ping(long time, long clientGuid) {
        ByteBuffer b = ByteBuffer.allocate(1 + 8 + MAGIC.length + 8);
        b.put(UNCONNECTED_PING).putLong(time).put(MAGIC).putLong(clientGuid);
        return b.array();
    }

    static BedrockStatus parse(HostPort address, byte[] packet, Duration latency) throws ProbeException {
        try {
            ByteBuffer b = ByteBuffer.wrap(packet);
            if (b.get() != UNCONNECTED_PONG) {
                throw new ProbeException("not a RakNet unconnected pong");
            }
            b.getLong(); // echoed time
            b.getLong(); // server GUID
            byte[] magic = new byte[MAGIC.length];
            b.get(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new ProbeException("RakNet magic bytes don't match");
            }
            int length = Short.toUnsignedInt(b.getShort());
            byte[] text = new byte[length];
            b.get(text);
            return fromServerId(address, new String(text, StandardCharsets.UTF_8), latency);
        } catch (BufferUnderflowException e) {
            throw new ProbeException("the pong was cut short", e);
        }
    }

    /**
     * The server ID string: {@code MCPE;motd;protocol;version;online;max;guid;level;gamemode;...}.
     * Older servers stop after the player counts, so every field past those is optional.
     */
    static BedrockStatus fromServerId(HostPort address, String raw, Duration latency) throws ProbeException {
        String[] f = raw.split(";", -1);
        if (f.length < 6) {
            throw new ProbeException("unexpected server ID: " + raw);
        }
        return new BedrockStatus(
                address,
                f[0],
                ChatText.stripFormatting(f[1]).strip(),
                parseInt(f[2]),
                f[3],
                parseInt(f[4]),
                parseInt(f[5]),
                f.length > 7 ? ChatText.stripFormatting(f[7]).strip() : "",
                f.length > 8 ? f[8] : "",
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
