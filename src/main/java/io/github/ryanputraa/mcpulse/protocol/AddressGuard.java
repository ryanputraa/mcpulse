package io.github.ryanputraa.mcpulse.protocol;

import java.net.InetAddress;

/**
 * Decides whether a probe may send packets to an address. The clients resolve each host once,
 * ask the guard, and then connect to exactly the address that was checked, so a DNS answer that
 * changes between the check and the connection can't slip past it.
 */
@FunctionalInterface
public interface AddressGuard {

    /** Throws when the probe must not contact {@code address}, which {@code host} resolved to. */
    void check(String host, InetAddress address) throws ProbeException;

    AddressGuard ALLOW_ALL = (host, address) -> {};
}
