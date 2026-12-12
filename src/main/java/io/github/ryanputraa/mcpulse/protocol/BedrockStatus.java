package io.github.ryanputraa.mcpulse.protocol;

import java.time.Duration;

/** What a Bedrock Edition server says in its RakNet unconnected pong. */
public record BedrockStatus(
        HostPort address,
        String edition,
        String motd,
        int protocol,
        String version,
        int playersOnline,
        int playersMax,
        String levelName,
        String gameMode,
        Duration latency,
        String raw) {}
