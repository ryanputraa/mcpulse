package io.github.ryanputraa.mcpulse.protocol;

/**
 * A host and port as a player would type it: {@code play.example.net}, {@code 10.0.0.5:25566}
 * or {@code [2001:db8::1]:25565}.
 */
public record HostPort(String host, int port, boolean portGiven) {

    public static HostPort parse(String text, int defaultPort) {
        String s = text.strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("address is empty");
        }
        String host;
        String port = null;
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            if (end < 0) {
                throw new IllegalArgumentException("missing ] in " + text);
            }
            host = s.substring(1, end);
            String rest = s.substring(end + 1);
            if (rest.startsWith(":")) {
                port = rest.substring(1);
            } else if (!rest.isEmpty()) {
                throw new IllegalArgumentException("unexpected text after ] in " + text);
            }
        } else if (s.indexOf(':') != s.lastIndexOf(':')) {
            host = s; // a bare IPv6 address
        } else {
            int colon = s.indexOf(':');
            host = colon < 0 ? s : s.substring(0, colon);
            port = colon < 0 ? null : s.substring(colon + 1);
        }
        if (host.isEmpty()) {
            throw new IllegalArgumentException("missing host in " + text);
        }
        if (port == null) {
            return new HostPort(host, defaultPort, false);
        }
        int p;
        try {
            p = Integer.parseInt(port);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad port in " + text);
        }
        if (p < 1 || p > 65535) {
            throw new IllegalArgumentException("port out of range in " + text);
        }
        return new HostPort(host, p, true);
    }

    @Override
    public String toString() {
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }
}
