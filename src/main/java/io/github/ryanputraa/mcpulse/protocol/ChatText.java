package io.github.ryanputraa.mcpulse.protocol;

import com.fasterxml.jackson.databind.JsonNode;

/** Turns a server's MOTD, which may be a plain string or a chat component tree, into plain text. */
public final class ChatText {
    private ChatText() {}

    public static String plain(JsonNode node) {
        StringBuilder out = new StringBuilder();
        append(node, out);
        return stripFormatting(out.toString()).strip();
    }

    private static void append(JsonNode node, StringBuilder out) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isTextual()) {
            out.append(node.asText());
        } else if (node.isArray()) {
            node.forEach(child -> append(child, out));
        } else if (node.isObject()) {
            if (node.has("text")) {
                out.append(node.get("text").asText());
            } else if (node.has("translate")) {
                out.append(node.get("translate").asText());
            }
            append(node.get("extra"), out);
        }
    }

    /** Removes legacy section-sign colour and style codes such as {@code §a} and {@code §l}. */
    public static String stripFormatting(String text) {
        return text.replaceAll("(?i)§[0-9a-fk-orx]", "");
    }
}
