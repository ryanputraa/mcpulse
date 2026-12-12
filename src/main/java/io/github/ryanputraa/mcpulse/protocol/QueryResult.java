package io.github.ryanputraa.mcpulse.protocol;

import java.util.List;
import java.util.Map;

/**
 * The GameSpy4 "full stat" answer a Java server gives when {@code enable-query=true}. Unlike the
 * status ping it lists every online player and, on Bukkit-family servers, the plugins.
 */
public record QueryResult(
        HostPort address,
        String motd,
        String gameType,
        String version,
        String software,
        List<String> plugins,
        String map,
        int playersOnline,
        int playersMax,
        List<String> players,
        Map<String, String> raw) {}
