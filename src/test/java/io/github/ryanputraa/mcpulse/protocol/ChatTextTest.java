package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class ChatTextTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void flattensComponentsAndStripsCodes() throws Exception {
        String component = """
                {"text":"","extra":[{"text":"Survival ","color":"green","bold":true},
                  {"text":"§6Season 3","extra":[" - ", {"translate":"open"}]}]}
                """;
        assertEquals("Survival Season 3 - open", ChatText.plain(json.readTree(component)));
        assertEquals("A Minecraft Server", ChatText.plain(json.readTree("\"§lA Minecraft Server\"")));
        assertEquals("", ChatText.plain(null));
        assertEquals("ab", ChatText.plain(json.readTree("[\"a\", {\"text\":\"b\"}]")));
        assertEquals("7", ChatText.plain(json.readTree("{\"text\":7}")));
        assertEquals("Welcome!", ChatText.plain(json.readTree("{\"translate\":\"my.key\",\"fallback\":\"Welcome!\"}")));
    }

    @Test
    void keepsTheSecondMotdLine() throws Exception {
        assertEquals("Line one\nLine two", ChatText.plain(json.readTree("\"§aLine one\\n§bLine two\"")));
        assertEquals("a\nb", ChatText.clean("a\r\nb"));
    }

    @Test
    void stripsHexAndStyleCodes() {
        assertEquals("Hello", ChatText.stripFormatting("§x§f§f§0§0§0§0Hello§r"));
        assertEquals("Hello", ChatText.stripFormatting("§LHello"));
    }

    @Test
    void dropsControlCharacters() {
        assertEquals("[2Jcleared", ChatText.clean("\u001b[2Jcleared"));
        assertEquals("bell", ChatText.clean("be\u0007ll\u0000"));
        assertEquals("abc", ChatText.clean("a‮b⁦c"));
        assertEquals("", ChatText.clean(null));
    }

    @Test
    void oneLineCollapsesAndCuts() {
        assertEquals("a b c", ChatText.oneLine("a\n b\t\tc", 10));
        assertEquals("abc...", ChatText.oneLine("abcdef", 3));
        // Never cuts a surrogate pair in half.
        assertEquals("😀...", ChatText.oneLine("😀😀", 1));
    }
}
