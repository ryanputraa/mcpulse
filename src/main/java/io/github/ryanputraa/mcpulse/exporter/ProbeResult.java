package io.github.ryanputraa.mcpulse.exporter;

import io.github.ryanputraa.mcpulse.protocol.BedrockStatus;
import io.github.ryanputraa.mcpulse.protocol.JavaStatus;
import io.github.ryanputraa.mcpulse.protocol.QueryResult;
import java.time.Duration;

/**
 * One probe of one target. When {@code up}, exactly one of {@code java} and {@code bedrock} is
 * set; otherwise {@code error} says why. The query fields are only set for query targets.
 */
public record ProbeResult(
        Target target,
        boolean up,
        String error,
        JavaStatus java,
        BedrockStatus bedrock,
        QueryResult query,
        String queryError,
        Duration took) {}
