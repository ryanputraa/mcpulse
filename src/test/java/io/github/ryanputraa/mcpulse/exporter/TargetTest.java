package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.ryanputraa.mcpulse.exporter.Target.Edition;
import org.junit.jupiter.api.Test;

class TargetTest {

    @Test
    void parsesNamesSchemesAndQuery() {
        assertEquals(new Target("survival", Edition.JAVA, "play.example.net", null), Target.parse("survival=play.example.net"));
        assertEquals(new Target("play.example.net", Edition.JAVA, "play.example.net", null), Target.parse("play.example.net"));
        assertEquals(new Target("lobby", Edition.JAVA, "10.0.0.5:25566", 25570),
                Target.parse("lobby=java://10.0.0.5:25566?query=25570"));
        assertEquals(25566, Target.parse("lobby=10.0.0.5:25566?query").queryPort());
        assertEquals("10.0.0.5:25570", Target.parse("lobby=10.0.0.5:25566?query=25570").queryAddress());
        assertNull(Target.parse("x=10.0.0.5").queryAddress());

        Target pe = Target.parse("pe = bedrock://play.example.net:19133");
        assertEquals(Edition.BEDROCK, pe.edition());
        assertEquals("pe", pe.name());
        assertEquals("play.example.net:19133", pe.address());
    }

    @Test
    void anIpv6AddressIsNotAName() {
        Target t = Target.parse("[2001:db8::1]:25565");
        assertEquals("[2001:db8::1]:25565", t.name());
    }

    @Test
    void rejectsMistakes() {
        assertThrows(IllegalArgumentException.class, () -> Target.parse("x=http://example.net"));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("x=bedrock://example.net?query"));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("x=example.net?qeury=1"));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("x=example.net?query=0"));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("x=example.net:99999"));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("x="));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("a".repeat(101) + "=example.net"));
    }
}
