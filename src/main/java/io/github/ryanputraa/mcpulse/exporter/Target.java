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
 */
public record Target(String name, Edition edition, String address, Integer queryPort) {

    public enum Edition {
        JAVA,
        BEDROCK
    }

    public static Target parse(String spec) {
        String s = spec.strip();
        String name = null;
        int eq = s.indexOf('=');
        if (eq > 0 && s.substring(0, eq).strip().matches("[A-Za-z0-9_.-]+")) {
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
        Integer queryPort = null;
        int q = s.indexOf('?');
        if (q >= 0) {
            String params = s.substring(q + 1);
            s = s.substring(0, q);
            for (String param : params.split("&")) {
                String[] kv = param.split("=", 2);
                if (kv[0].equals("query")) {
                    int defaultQuery = HostPort.parse(s, JavaPinger.DEFAULT_PORT).port();
                    queryPort = kv.length == 1 || kv[1].isBlank() ? defaultQuery : Integer.parseInt(kv[1]);
                    if (queryPort < 1 || queryPort > 65535) {
                        throw new IllegalArgumentException("query port out of range in " + spec);
                    }
                } else if (!kv[0].isBlank()) {
                    throw new IllegalArgumentException("unknown option " + kv[0] + " in " + spec);
                }
            }
            if (edition == Edition.BEDROCK && queryPort != null) {
                throw new IllegalArgumentException("query is a Java Edition feature: " + spec);
            }
        }
        // Validate the address now rather than at the first scrape.
        HostPort.parse(s, edition == Edition.JAVA ? JavaPinger.DEFAULT_PORT : BedrockPinger.DEFAULT_PORT);
        if (name == null || name.isEmpty()) {
            name = s;
        }
        if (name.length() > 100) {
            throw new IllegalArgumentException("target name is too long: " + name);
        }
        return new Target(name, edition, s, queryPort);
    }

    public String queryAddress() {
        if (queryPort == null) {
            return null;
        }
        return new HostPort(HostPort.parse(address, JavaPinger.DEFAULT_PORT).host(), queryPort, true).toString();
    }
}
