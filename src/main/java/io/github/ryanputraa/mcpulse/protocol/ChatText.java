package io.github.ryanputraa.mcpulse.protocol;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Turns server-supplied text into something safe to print: chat components flattened to plain
 * text, legacy {@code §} codes removed, and control characters (which a hostile server could use
 * to send escape sequences to a terminal) dropped.
 */
public final class ChatText {
    private ChatText() {}

    /** A MOTD or other text component, which may be a plain string, an object or an array. */
    public static String plain(JsonNode node) {
        StringBuilder out = new StringBuilder();
        append(node, out);
        return clean(out.toString());
    }

    private static void append(JsonNode node, StringBuilder out) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isValueNode()) {
            out.append(node.asText());
        } else if (node.isArray()) {
            node.forEach(child -> append(child, out));
        } else if (node.isObject()) {
            if (node.has("text")) {
                out.append(node.get("text").asText());
            } else if (node.has("translate")) {
                // Translation keys can't be resolved without the game's language files; a fallback,
                // when the server sends one, is the best plain-text stand-in.
                out.append(node.path("fallback").asText(node.get("translate").asText()));
            }
            append(node.get("extra"), out);
        }
    }

    /** Removes legacy section-sign colour and style codes such as {@code §a} and {@code §l}. */
    public static String stripFormatting(String text) {
        return text.replaceAll("(?i)§[0-9a-fk-orx]", "");
    }

    /**
     * Formatting codes and control characters removed, line breaks normalised to {@code \n} and
     * surrounding blanks trimmed. Use this on anything a server sends before showing it.
     */
    public static String clean(String text) {
        if (text == null) {
            return "";
        }
        String s = stripFormatting(text).replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ');
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints()
                .filter(c -> c == '\n' || !(Character.isISOControl(c) || isBidiControl(c)))
                .forEach(out::appendCodePoint);
        return out.toString().strip();
    }

    /** One line, for error messages and labels: runs of whitespace collapsed and long text cut. */
    public static String oneLine(String text, int maxLength) {
        String s = clean(text).replaceAll("\\s+", " ");
        if (s.codePointCount(0, s.length()) <= maxLength) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, maxLength)) + "...";
    }

    private static boolean isBidiControl(int c) {
        return (c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069);
    }
}
