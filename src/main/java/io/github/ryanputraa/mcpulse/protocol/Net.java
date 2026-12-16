package io.github.ryanputraa.mcpulse.protocol;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;

/** Address resolution and error wording shared by the clients. */
final class Net {
    private Net() {}

    static InetSocketAddress resolve(HostPort target, AddressGuard guard) throws ProbeException {
        InetAddress address;
        try {
            address = InetAddress.getByName(target.host());
        } catch (UnknownHostException e) {
            throw new ProbeException("unknown host " + target.host(), e);
        } catch (SecurityException | IllegalArgumentException e) {
            throw new ProbeException("can't resolve " + target.host() + ": " + e.getMessage(), e);
        }
        guard.check(target.host(), address);
        return new InetSocketAddress(address, target.port());
    }

    static String describe(IOException e) {
        String name = e.getClass().getSimpleName();
        return switch (name) {
            // "Connection refused", but also "Network is unreachable" and friends.
            case "ConnectException" -> {
                String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.ROOT);
                yield m.isEmpty() || m.startsWith("connection refused") ? "connection refused" : m;
            }
            case "UnknownHostException" -> "unknown host " + e.getMessage();
            case "NoRouteToHostException" -> "no route to host";
            case "PortUnreachableException" -> "port unreachable";
            default -> e.getMessage() == null ? name : e.getMessage();
        };
    }
}
