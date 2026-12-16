package io.github.ryanputraa.mcpulse.exporter;

import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.JavaPinger;

/**
 * A server to watch. Written on the command line as {@code name=address}, where the address can
 * carry a scheme and a query port:
 *
 * <pre>
 *   survival=play.example.net
 *   lobby=java://10.0.0.5:25566?query=25566
 *   pe=bedrock://play.example.net:19132
 * </pre>
 *
 * @param query whether to also use the UDP query protocol (Java Edition only)
 * @param queryPort the query port, or 0 for "the same port as the game", which is the server's
 *     default and is worked out after following SRV records
 */
public record Target(String name, Edition edition, String address, boolean query, int queryPort) {

    public enum Edition {
        JAVA,
        BEDROCK;

        public String label() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        public int defaultPort() {
            return this == JAVA ? JavaPinger.DEFAULT_PORT : BedrockPinger.DEFAULT_PORT;
        }
    }

    static final int MAX_NAME_LENGTH = 100;

    public static Target parse(String spec) {
        String s = spec.strip();
        String name = null;
        int eq = s.indexOf('=');
        int q = s.indexOf('?');
        // "a=b" names the target, but "host?query=1" has an '=' that belongs to the options.
        if (eq > 0 && (q < 0 || eq < q) && s.substring(0, eq).strip().matches("[A-Za-z0-9_.-]+")) {
            name = s.substring(0, eq).strip();
            s = s.substring(eq + 1).strip();
        }
        Edition edition = Edition.JAVA;
        if (s.startsWith("bedrock://")) {
            edition = Edition.BEDROCK;
            s = s.substring("bedrock://".length());
        } else if (s.startsWith("java://")) {
            s = s.substring("java://".length());
        } else if (s.contains("://")) {
            throw new IllegalArgumentException("unknown scheme in " + spec + " (use java:// or bedrock://)");
        }
        boolean query = false;
        int queryPort = 0;
        q = s.indexOf('?');
        if (q >= 0) {
            String params = s.substring(q + 1);
            s = s.substring(0, q);
            for (String param : params.split("&")) {
                String[] kv = param.split("=", 2);
                if (kv[0].equals("query")) {
                    query = true;
                    queryPort = kv.length == 1 || kv[1].isBlank() ? 0 : port(kv[1], spec);
                } else if (!kv[0].isBlank()) {
                    throw new IllegalArgumentException("unknown option " + kv[0] + " in " + spec
                            + " (the only option is ?query or ?query=PORT)");
                }
            }
            if (edition == Edition.BEDROCK && query) {
                throw new IllegalArgumentException("query is a Java Edition feature: " + spec);
            }
        }
        // Validate the address now rather than at the first scrape.
        HostPort.parse(s, edition.defaultPort());
        if (name == null || name.isEmpty()) {
            name = s;
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("target name is too long: " + name);
        }
        return new Target(name, edition, s, query, queryPort);
    }

    private static int port(String text, String spec) {
        try {
            int port = Integer.parseInt(text.strip());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // fall through
        }
        throw new IllegalArgumentException("query port must be 1 to 65535 in " + spec);
    }

    /** The address as typed, with the edition's default port when none was given. */
    public HostPort hostPort() {
        return HostPort.parse(address, edition.defaultPort());
    }
}
