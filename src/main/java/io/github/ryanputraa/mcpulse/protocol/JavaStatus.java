package io.github.ryanputraa.mcpulse.protocol;

import java.time.Duration;
import java.util.List;

/** What a Java Edition server says about itself in the status ping. */
public record JavaStatus(
        HostPort address,
        String versionName,
        int protocol,
        int playersOnline,
        int playersMax,
        List<String> playerSample,
        String motd,
        boolean hasFavicon,
        Duration latency,
        String rawJson) {}
