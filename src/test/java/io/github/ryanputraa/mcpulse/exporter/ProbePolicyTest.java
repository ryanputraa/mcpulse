package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.ProbeException;
import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProbePolicyTest {

    private static InetAddress ip(String literal) throws Exception {
        return InetAddress.getByName(literal);
    }

    @Test
    void byDefaultOnlyConfiguredTargets() throws Exception {
        assertFalse(ProbePolicy.CONFIGURED_ONLY.allowsUnlisted());
        assertFalse(ProbePolicy.allow(List.of()).allowsUnlisted());
        assertFalse(ProbePolicy.allow(List.of(" ", "")).allowsUnlisted());
        assertFalse(ProbePolicy.CONFIGURED_ONLY.permits("a", ip("10.0.0.1")));
        assertEquals("configured targets only", ProbePolicy.CONFIGURED_ONLY.toString());
    }

    @Test
    void anyMeansAny() throws Exception {
        assertTrue(ProbePolicy.ANY.allowsUnlisted());
        assertTrue(ProbePolicy.ANY.permits("x", ip("192.0.2.1")));
        assertTrue(ProbePolicy.ANY.admits(new HostPort("no-such-host.invalid", 1, true)));
        assertDoesNotThrow(() -> ProbePolicy.ANY.guard().check("x", ip("192.0.2.1")));
    }

    @Test
    void matchesCidrRanges() throws Exception {
        ProbePolicy p = ProbePolicy.allow(List.of("10.0.0.0/8", "192.168.1.7", "2001:db8::/32", "172.16.0.0/12"));
        assertTrue(p.permits("x", ip("10.200.3.4")));
        assertFalse(p.permits("x", ip("11.0.0.1")));
        assertTrue(p.permits("x", ip("192.168.1.7")));
        assertFalse(p.permits("x", ip("192.168.1.8")));
        assertTrue(p.permits("x", ip("2001:db8:ffff::1")));
        assertFalse(p.permits("x", ip("2001:db9::1")));
        assertTrue(p.permits("x", ip("172.31.255.255")));
        assertFalse(p.permits("x", ip("172.32.0.0")));
        // An IPv4 range doesn't cover IPv6 addresses.
        assertFalse(p.permits("x", ip("::ffff:0:a00:1")));
        assertEquals("10.0.0.0/8, 192.168.1.7, 2001:db8::/32, 172.16.0.0/12", p.toString());
    }

    @Test
    void matchesNamesAndWildcards() throws Exception {
        ProbePolicy p = ProbePolicy.allow(List.of("play.example.net", "*.mc.example.org."));
        InetAddress anywhere = ip("203.0.113.9");
        assertTrue(p.permits("play.example.net", anywhere));
        assertTrue(p.permits("PLAY.example.net.", anywhere));
        assertFalse(p.permits("evil.play.example.net", anywhere));
        assertTrue(p.permits("a.mc.example.org", anywhere));
        assertTrue(p.permits("a.b.mc.example.org", anywhere));
        assertFalse(p.permits("mc.example.org", anywhere));
        assertFalse(p.permits("xmc.example.org", anywhere));
        assertTrue(p.admits(new HostPort("unresolvable.mc.example.org", 1, true)));
        assertFalse(p.admits(new HostPort("no-such-host.invalid", 1, true)));
    }

    @Test
    void admitsChecksTheResolvedAddress() {
        ProbePolicy loopback = ProbePolicy.allow(List.of("127.0.0.0/8", "::1"));
        assertTrue(loopback.admits(new HostPort("127.0.0.1", 1, true)));
        assertFalse(ProbePolicy.allow(List.of("10.0.0.0/8")).admits(new HostPort("127.0.0.1", 1, true)));
    }

    @Test
    void theGuardExplainsARefusal() throws Exception {
        ProbePolicy p = ProbePolicy.allow(List.of("10.0.0.0/8"));
        ProbeException e = assertThrows(ProbeException.class, () -> p.guard().check("evil.example", ip("127.0.0.1")));
        assertEquals("evil.example (127.0.0.1) is not in the --allow-target list", e.getMessage());
        assertDoesNotThrow(() -> p.guard().check("ok", ip("10.1.2.3")));
    }

    @Test
    void rejectsBadPatterns() {
        for (String bad : List.of("10.0.0.0/33", "10.0.0.0/x", "300.1.1.1", "not a host", "*.", "a/b", "::1/129", "zz:1")) {
            assertThrows(IllegalArgumentException.class, () -> ProbePolicy.allow(List.of(bad)), bad);
        }
    }
}
