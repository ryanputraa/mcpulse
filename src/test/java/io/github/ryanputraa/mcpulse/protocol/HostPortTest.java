package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertEquals("[2001:db8::1]:19132", HostPort.parse("2001:db8::1", 19132).toString());
        assertTrue(HostPort.parse("a:1", 2).portGiven());
    }

    @Test
    void rejectsNonsense() {
        assertThrows(IllegalArgumentException.class, () -> HostPort.parse("", 1));
        assertThrows(IllegalArgumentException.class, () -> HostPort.parse("host:abc", 1));
        assertThrows(IllegalArgumentException.class, () -> HostPort.parse("host:70000", 1));
        assertThrows(IllegalArgumentException.class, () -> HostPort.parse(":25565", 1));
        assertThrows(IllegalArgumentException.class, () -> HostPort.parse("[::1", 1));
    }
}
