package io.github.ryanputraa.mcpulse.protocol;

import java.util.regex.Pattern;

/**
 * A host and port as a player would type it: {@code play.example.net}, {@code 10.0.0.5:25566}
 * or {@code [2001:db8::1]:25565}.
 */
public record HostPort(String host, int port, boolean portGiven) {
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]+(%[\\w.-]+)?");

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
            if (!host.contains(":") || !IPV6.matcher(host).matches()) {
                throw new IllegalArgumentException("not an IPv6 address in brackets: " + text);
            }
        } else if (s.indexOf(':') != s.lastIndexOf(':')) {
            host = s; // a bare IPv6 address; to give a port, use brackets
            if (!IPV6.matcher(host).matches()) {
                throw new IllegalArgumentException("not a host name or address: " + text);
            }
        } else {
            int colon = s.indexOf(':');
            host = colon < 0 ? s : s.substring(0, colon);
            port = colon < 0 ? null : s.substring(colon + 1);
            if (!host.isEmpty() && !isHostName(host)) {
                throw new IllegalArgumentException("not a host name or address: " + text);
            }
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

    /** Letters, digits, dots, hyphens and underscores; that is, something DNS could answer for. */
    private static boolean isHostName(String host) {
        if (host.length() > 253) {
            return false;
        }
        return host.codePoints().allMatch(c -> Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_');
    }

    /** True for {@code 10.0.0.5} or {@code 2001:db8::1}: there is nothing to look up in DNS. */
    public boolean isIpLiteral() {
        return host.contains(":") || IPV4.matcher(host).matches();
    }

    @Override
    public String toString() {
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }
}
