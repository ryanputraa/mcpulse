package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ryanputraa.mcpulse.exporter.Target.Edition;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class TargetTest {

    @Test
    void parsesNamesSchemesAndQuery() {
        assertEquals(new Target("survival", Edition.JAVA, "play.example.net", false, 0),
                Target.parse("survival=play.example.net"));
        assertEquals(new Target("play.example.net", Edition.JAVA, "play.example.net", false, 0),
                Target.parse("play.example.net"));
        assertEquals(new Target("lobby", Edition.JAVA, "10.0.0.5:25566", true, 25570),
                Target.parse("lobby=java://10.0.0.5:25566?query=25570"));

        Target sameAsGame = Target.parse("lobby=10.0.0.5:25566?query");
        assertTrue(sameAsGame.query());
        assertEquals(0, sameAsGame.queryPort(), "0 means the game port, worked out after SRV");
        assertFalse(Target.parse("x=10.0.0.5").query());

        Target pe = Target.parse("pe = bedrock://play.example.net:19133");
        assertEquals(Edition.BEDROCK, pe.edition());
        assertEquals("pe", pe.name());
        assertEquals("play.example.net:19133", pe.address());
        assertEquals(new HostPort("play.example.net", 19133, true), pe.hostPort());
        assertEquals(new HostPort("play.example.net", 19132, false), Target.parse("bedrock://play.example.net").hostPort());
        assertEquals("bedrock", pe.edition().label());
    }

    @Test
    void anUnnamedTargetWithQueryKeepsItsOptions() {
        Target t = Target.parse("play.example.net?query=25570");
        assertEquals("play.example.net", t.name());
        assertEquals(25570, t.queryPort());
    }

    @Test
    void anIpv6AddressIsNotAName() {
        Target t = Target.parse("[2001:db8::1]:25565");
        assertEquals("[2001:db8::1]:25565", t.name());
    }

    @ParameterizedTest
    @ValueSource(strings = {"x=http://example.net", "x=bedrock://example.net?query", "x=example.net?qeury=1",
        "x=example.net?query=0", "x=example.net?query=abc", "x=example.net:99999", "x=", "x=example.net/path",
        "x=two words"})
    void rejectsMistakes(String spec) {
        assertThrows(IllegalArgumentException.class, () -> Target.parse(spec));
    }

    @Test
    void rejectsLongNames() {
        assertThrows(IllegalArgumentException.class, () -> Target.parse("a".repeat(101) + "=example.net"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Target.parse("x=example.net?query=abc"));
        assertTrue(e.getMessage().contains("1 to 65535"), e.getMessage());
    }
}
