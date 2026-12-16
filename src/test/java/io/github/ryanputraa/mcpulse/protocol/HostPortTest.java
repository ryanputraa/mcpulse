package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class HostPortTest {

    @Test
    void parsesTheUsualForms() {
        HostPort plain = HostPort.parse("play.example.net", 25565);
        assertEquals("play.example.net", plain.host());
        assertEquals(25565, plain.port());
        assertFalse(plain.portGiven());

        HostPort withPort = HostPort.parse(" 10.0.0.5:25566 ", 25565);
        assertEquals(new HostPort("10.0.0.5", 25566, true), withPort);

        assertEquals(new HostPort("2001:db8::1", 25565, true), HostPort.parse("[2001:db8::1]:25565", 1));
        assertEquals(new HostPort("2001:db8::1", 19132, false), HostPort.parse("2001:db8::1", 19132));
        assertEquals(new HostPort("::1", 7, false), HostPort.parse("[::1]", 7));
        assertEquals(new HostPort("fe80::1%eth0", 7, true), HostPort.parse("[fe80::1%eth0]:7", 1));
        assertEquals("[2001:db8::1]:19132", HostPort.parse("2001:db8::1", 19132).toString());
        assertEquals("play.example.net:25565", plain.toString());
        assertTrue(HostPort.parse("a:1", 2).portGiven());
        assertEquals("mc_1.example-host.net", HostPort.parse("mc_1.example-host.net", 1).host());
        assertEquals("münchen.example", HostPort.parse("münchen.example", 1).host());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "host:abc", "host:70000", "host:0", ":25565", "host:", "[::1", "[::1]x",
        "[nothost]:1", "[]:1", "a b", "host/path", "user@host", "host?x", "1:2:3:zz", "\u001b[2J"})
    void rejectsNonsense(String address) {
        assertThrows(IllegalArgumentException.class, () -> HostPort.parse(address, 1));
    }

    @Test
    void knowsAnIpLiteralFromAName() {
        assertTrue(HostPort.parse("10.0.0.5", 1).isIpLiteral());
        assertTrue(HostPort.parse("[::1]:1", 1).isIpLiteral());
        assertFalse(HostPort.parse("play.example.net", 1).isIpLiteral());
        assertFalse(HostPort.parse("10.0.0.5.example.net", 1).isIpLiteral());
    }
}
