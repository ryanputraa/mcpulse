package io.github.ryanputraa.mcpulse.exporter;

import io.github.ryanputraa.mcpulse.protocol.BedrockStatus;
import io.github.ryanputraa.mcpulse.protocol.JavaStatus;
import io.github.ryanputraa.mcpulse.protocol.QueryResult;
import java.time.Duration;

/** One probe of one target. Exactly one of java/bedrock is set when {@code up}. */
public record ProbeResult(
        Target target,
        boolean up,
        String error,
        JavaStatus java,
        BedrockStatus bedrock,
        QueryResult query,
        String queryError,
        Duration took) {}
