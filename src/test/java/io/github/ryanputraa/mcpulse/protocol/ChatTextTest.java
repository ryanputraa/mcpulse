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
    }

    @Test
    void stripsHexAndStyleCodes() {
        assertEquals("Hello", ChatText.stripFormatting("§x§f§f§0§0§0§0Hello§r"));
    }
}
