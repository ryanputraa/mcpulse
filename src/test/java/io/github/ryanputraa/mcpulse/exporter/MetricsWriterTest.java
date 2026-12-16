package io.github.ryanputraa.mcpulse.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MetricsWriterTest {

    @Test
    void groupsSamplesUnderOneHelpLine() {
        String text = new MetricsWriter()
                .gauge("minecraft_up", "1 if the server answered.", 1, "target", "a")
                .gauge("minecraft_players_online", "Players online.", 12, "target", "a")
                .gauge("minecraft_up", "1 if the server answered.", 0, "target", "b")
                .render();
        assertEquals("""
                # HELP minecraft_up 1 if the server answered.
                # TYPE minecraft_up gauge
                minecraft_up{target="a"} 1
                minecraft_up{target="b"} 0
                # HELP minecraft_players_online Players online.
                # TYPE minecraft_players_online gauge
                minecraft_players_online{target="a"} 12
                """, text);
    }

    @Test
    void escapesLabelValues() {
        String text = new MetricsWriter().gauge("m", "h", 1, "motd", "say \"hi\"\\\nnow").render();
        assertEquals("m{motd=\"say \\\"hi\\\"\\\\\\nnow\"} 1\n", text.lines().skip(2).findFirst().orElseThrow() + "\n");
    }

    @Test
    void escapesHelpText() {
        String text = new MetricsWriter().gauge("m", "back\\slash\nnewline", 1).render();
        assertEquals("# HELP m back\\\\slash\\nnewline\n# TYPE m gauge\nm 1\n", text);
    }

    @Test
    void formatsNumbersTheWayPrometheusReadsThem() {
        assertEquals("0.0123", MetricsWriter.format(0.0123));
        assertEquals("25565", MetricsWriter.format(25565));
        assertEquals("-1", MetricsWriter.format(-1));
        assertEquals("1.5", MetricsWriter.format(1.5));
        assertEquals("NaN", MetricsWriter.format(Double.NaN));
        assertEquals("+Inf", MetricsWriter.format(Double.POSITIVE_INFINITY));
        assertEquals("-Inf", MetricsWriter.format(Double.NEGATIVE_INFINITY));
        assertEquals("1e+20", MetricsWriter.format(1e20));
        assertEquals("1.25e-07", MetricsWriter.format(1.25e-7));
        assertEquals("100.5", MetricsWriter.format(100.5));
    }

    @Test
    void labelsComeInPairs() {
        assertThrows(IllegalArgumentException.class, () -> new MetricsWriter().gauge("m", "h", 1, "lonely"));
    }
}
