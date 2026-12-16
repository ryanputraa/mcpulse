package io.github.ryanputraa.mcpulse.exporter;

import io.github.ryanputraa.mcpulse.protocol.AddressGuard;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.ProbeException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Which addresses {@code /probe?target=} may reach besides the configured targets. By default
 * none: an exporter that pings whatever it is asked to is a tool for scanning other people's
 * networks. Patterns are host names ({@code play.example.net}), wildcards for subdomains
 * ({@code *.example.net}), IP addresses or CIDR ranges ({@code 10.0.0.0/8}, {@code 2001:db8::/32}).
 *
 * <p>Names are matched against the host actually connected to, after SRV records, and addresses
 * against the IP that host resolved to at connection time.
 */
public final class ProbePolicy {
    public static final ProbePolicy CONFIGURED_ONLY = new ProbePolicy(false, List.of(), List.of());
    public static final ProbePolicy ANY = new ProbePolicy(true, List.of(), List.of());

    private final boolean any;
    private final List<String> names;
    private final List<Cidr> ranges;

    private ProbePolicy(boolean any, List<String> names, List<Cidr> ranges) {
        this.any = any;
        this.names = List.copyOf(names);
        this.ranges = List.copyOf(ranges);
    }

    public static ProbePolicy allow(List<String> patterns) {
        List<String> names = new ArrayList<>();
        List<Cidr> ranges = new ArrayList<>();
        for (String raw : patterns) {
            String p = raw.strip().toLowerCase(Locale.ROOT);
            if (p.isEmpty()) {
                continue;
            }
            if (p.contains("/") || looksLikeIp(p)) {
                ranges.add(Cidr.parse(p));
            } else {
                String bare = p.startsWith("*.") ? p.substring(2) : p;
                if (bare.isEmpty() || !bare.matches("[a-z0-9_-]+(\\.[a-z0-9_-]+)*\\.?")) {
                    throw new IllegalArgumentException("not a host name, *.domain, IP or CIDR range: " + raw);
                }
                names.add(stripDot(p));
            }
        }
        return names.isEmpty() && ranges.isEmpty() ? CONFIGURED_ONLY : new ProbePolicy(false, names, ranges);
    }

    /** True when {@code /probe} may take addresses that aren't configured targets. */
    public boolean allowsUnlisted() {
        return any || !names.isEmpty() || !ranges.isEmpty();
    }

    public boolean permits(String host, InetAddress address) {
        if (any) {
            return true;
        }
        return nameMatches(host) || ranges.stream().anyMatch(r -> r.contains(address));
    }

    /** The guard the clients apply at connection time. */
    public AddressGuard guard() {
        if (any) {
            return AddressGuard.ALLOW_ALL;
        }
        return (host, address) -> {
            if (!permits(host, address)) {
                throw new ProbeException(host + " (" + address.getHostAddress() + ") is not in the --allow-target list");
            }
        };
    }

    /**
     * A quick check before probing, so a request for an address that is plainly not allowed gets
     * a 403 instead of a failed probe. The guard still checks again when connecting.
     */
    public boolean admits(HostPort target) {
        if (any) {
            return true;
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(target.host())) {
                if (permits(target.host(), address)) {
                    return true;
                }
            }
            return false;
        } catch (UnknownHostException e) {
            // An allowed name that doesn't resolve is the probe's to report as down.
            return nameMatches(target.host());
        }
    }

    private boolean nameMatches(String host) {
        String h = stripDot(host.toLowerCase(Locale.ROOT));
        return names.stream().anyMatch(n -> n.startsWith("*.") ? h.endsWith(n.substring(1)) : h.equals(n));
    }

    private static boolean looksLikeIp(String p) {
        return (p.contains(":") && p.matches("[0-9a-fA-F:.]+")) || p.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    private static String stripDot(String s) {
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    @Override
    public String toString() {
        if (any) {
            return "any address";
        }
        List<String> all = new ArrayList<>(names);
        ranges.forEach(r -> all.add(r.toString()));
        return all.isEmpty() ? "configured targets only" : String.join(", ", all);
    }

    /** An address range such as {@code 10.0.0.0/8}; a bare address is a range of one. */
    record Cidr(byte[] network, int prefix, String text) {

        static Cidr parse(String text) {
            int slash = text.indexOf('/');
            String ip = slash < 0 ? text : text.substring(0, slash);
            if (!looksLikeIp(ip) || (!ip.contains(":") && !validIpv4(ip))) {
                throw new IllegalArgumentException("not an IP address or CIDR range: " + text);
            }
            byte[] network;
            try {
                // Only well-formed IPv4 literals and strings with a colon get here, and Java treats
                // both as literals, so this never goes to DNS.
                network = InetAddress.getByName(ip).getAddress();
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("not an IP address or CIDR range: " + text);
            }
            int bits = network.length * 8;
            int prefix = bits;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(text.substring(slash + 1));
                } catch (NumberFormatException e) {
                    prefix = -1;
                }
                if (prefix < 0 || prefix > bits) {
                    throw new IllegalArgumentException("bad prefix length in " + text);
                }
            }
            return new Cidr(network, prefix, text);
        }

        private static boolean validIpv4(String ip) {
            for (String octet : ip.split("\\.")) {
                if (Integer.parseInt(octet) > 255) {
                    return false;
                }
            }
            return true;
        }

        boolean contains(InetAddress address) {
            byte[] a = address.getAddress();
            if (a.length != network.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (a[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = 0xFF << (8 - rest) & 0xFF;
            return (a[full] & mask) == (network[full] & mask);
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
