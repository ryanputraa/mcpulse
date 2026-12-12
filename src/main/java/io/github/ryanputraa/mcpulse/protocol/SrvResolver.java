package io.github.ryanputraa.mcpulse.protocol;

import java.util.Hashtable;
import java.util.Optional;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.InitialDirContext;

/**
 * Looks up {@code _minecraft._tcp.<host>} SRV records, which Java Edition clients follow when a
 * player types an address without a port.
 */
@FunctionalInterface
public interface SrvResolver {

    Optional<HostPort> lookup(String host);

    SrvResolver NONE = host -> Optional.empty();

    /** The system DNS, through JNDI. Any lookup failure counts as "no record". */
    static SrvResolver dns() {
        return host -> {
            Hashtable<String, String> env = new Hashtable<>();
            env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
            env.put("com.sun.jndi.dns.timeout.initial", "2000");
            env.put("com.sun.jndi.dns.timeout.retries", "1");
            try {
                InitialDirContext ctx = new InitialDirContext(env);
                try {
                    Attribute srv = ctx.getAttributes("_minecraft._tcp." + host, new String[] {"SRV"}).get("SRV");
                    if (srv == null || srv.size() == 0) {
                        return Optional.empty();
                    }
                    // "priority weight port target." - take the first record.
                    String[] parts = srv.get(0).toString().split(" ");
                    String target = parts[3].endsWith(".") ? parts[3].substring(0, parts[3].length() - 1) : parts[3];
                    return Optional.of(new HostPort(target, Integer.parseInt(parts[2]), true));
                } finally {
                    ctx.close();
                }
            } catch (NamingException | RuntimeException e) {
                return Optional.empty();
            }
        };
    }
}
