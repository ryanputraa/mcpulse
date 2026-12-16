package io.github.ryanputraa.mcpulse.protocol;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Hashtable;
import java.util.List;
import java.util.Optional;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.InitialDirContext;

/**
 * Looks up {@code _minecraft._tcp.<host>} SRV records, which Java Edition clients follow when a
 * player types an address without a port.
 */
@FunctionalInterface
public interface SrvResolver {

    /** The target for {@code host}, if it has a usable record; give up after about {@code timeout}. */
    Optional<HostPort> lookup(String host, Duration timeout);

    SrvResolver NONE = (host, timeout) -> Optional.empty();

    /** The system DNS, through JNDI. Any lookup failure counts as "no record". */
    static SrvResolver dns() {
        return (host, timeout) -> {
            // JNDI waits timeout.initial, then twice that on the retry.
            long initial = Math.max(100, Math.min(2000, timeout.toMillis() / 3));
            Hashtable<String, String> env = new Hashtable<>();
            env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
            env.put("com.sun.jndi.dns.timeout.initial", Long.toString(initial));
            env.put("com.sun.jndi.dns.timeout.retries", "1");
            try {
                InitialDirContext ctx = new InitialDirContext(env);
                try {
                    Attribute srv = ctx.getAttributes("_minecraft._tcp." + host, new String[] {"SRV"}).get("SRV");
                    if (srv == null) {
                        return Optional.empty();
                    }
                    List<String> records = new ArrayList<>();
                    NamingEnumeration<?> all = srv.getAll();
                    while (all.hasMore()) {
                        records.add(String.valueOf(all.next()));
                    }
                    return pick(records);
                } finally {
                    ctx.close();
                }
            } catch (NamingException | RuntimeException e) {
                return Optional.empty();
            }
        };
    }

    /**
     * Picks the record to use from {@code "priority weight port target."} strings: the lowest
     * priority, then the highest weight. A target of {@code "."} means "no service here".
     */
    static Optional<HostPort> pick(List<String> records) {
        record Srv(int priority, int weight, int port, String target) {}
        List<Srv> parsed = new ArrayList<>();
        for (String record : records) {
            String[] parts = record.strip().split("\\s+");
            if (parts.length != 4) {
                continue;
            }
            try {
                int port = Integer.parseInt(parts[2]);
                String target = parts[3].endsWith(".") ? parts[3].substring(0, parts[3].length() - 1) : parts[3];
                if (port < 1 || port > 65535) {
                    continue;
                }
                parsed.add(new Srv(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), port, target));
            } catch (NumberFormatException e) {
                // skip records we can't read
            }
        }
        return parsed.stream()
                .min(Comparator.comparingInt(Srv::priority).thenComparing(Comparator.comparingInt(Srv::weight).reversed()))
                .filter(s -> !s.target().isEmpty())
                .map(s -> new HostPort(s.target(), s.port(), true));
    }
}
