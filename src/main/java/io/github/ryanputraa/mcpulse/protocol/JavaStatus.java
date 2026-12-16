package io.github.ryanputraa.mcpulse.protocol;

import java.time.Duration;
import java.util.List;

/**
 * What a Java Edition server says about itself in the status ping.
 *
 * @param address where the status came from, after following SRV records
 * @param favicon the {@code data:image/png;base64,...} URI the server sent, or null
 * @param raw the status JSON, or for a legacy ping the kick message text
 * @param legacy true when the server only spoke the pre-1.7 ping
 */
public record JavaStatus(
        HostPort address,
        String versionName,
        int protocol,
        int playersOnline,
        int playersMax,
        List<String> playerSample,
        String motd,
        String favicon,
        Duration latency,
        String raw,
        boolean legacy) {

    public boolean hasFavicon() {
        return favicon != null;
    }
}
