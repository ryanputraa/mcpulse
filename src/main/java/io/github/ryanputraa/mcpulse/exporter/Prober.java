package io.github.ryanputraa.mcpulse.exporter;

import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.BedrockStatus;
import io.github.ryanputraa.mcpulse.protocol.JavaPinger;
import io.github.ryanputraa.mcpulse.protocol.JavaStatus;
import io.github.ryanputraa.mcpulse.protocol.ProbeException;
import io.github.ryanputraa.mcpulse.protocol.QueryClient;
import io.github.ryanputraa.mcpulse.protocol.QueryResult;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Probes targets and turns the results into metrics. */
public final class Prober {
    private final JavaPinger java;
    private final BedrockPinger bedrock;
    private final QueryClient query;

    public Prober(JavaPinger java, BedrockPinger bedrock, QueryClient query) {
        this.java = java;
        this.bedrock = bedrock;
        this.query = query;
    }

    public ProbeResult probe(Target target) {
        long start = System.nanoTime();
        JavaStatus js = null;
        BedrockStatus bs = null;
        QueryResult qr = null;
        String error = null;
        String queryError = null;
        try {
            if (target.edition() == Target.Edition.BEDROCK) {
                bs = bedrock.ping(target.address());
            } else {
                js = java.ping(target.address());
            }
        } catch (ProbeException e) {
            error = e.getMessage();
        }
        if (target.queryAddress() != null && error == null) {
            try {
                qr = query.query(target.queryAddress());
            } catch (ProbeException e) {
                queryError = e.getMessage();
            }
        }
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        return new ProbeResult(target, error == null, error, js, bs, qr, queryError, took);
    }

    /** Probes all targets at once, one virtual thread each, so a slow server doesn't hold up the rest. */
    public List<ProbeResult> probeAll(List<Target> targets) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ProbeResult>> futures = targets.stream().map(t -> pool.submit(() -> probe(t))).toList();
            return futures.stream().map(f -> {
                try {
                    return f.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                } catch (ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }).toList();
        }
    }

    public static void write(MetricsWriter m, ProbeResult r) {
        String name = r.target().name();
        String edition = r.target().edition().name().toLowerCase();
        m.gauge("minecraft_up", "1 if the server answered the status ping.", r.up() ? 1 : 0,
                "target", name, "edition", edition);
        m.gauge("minecraft_probe_duration_seconds", "Time taken by the whole probe.", seconds(r.took()),
                "target", name);
        if (r.java() != null) {
            JavaStatus s = r.java();
            m.gauge("minecraft_players_online", "Players online.", s.playersOnline(), "target", name);
            m.gauge("minecraft_players_max", "Player slots.", s.playersMax(), "target", name);
            m.gauge("minecraft_latency_seconds", "Round trip of the ping packet.", seconds(s.latency()),
                    "target", name);
            m.gauge("minecraft_protocol_version", "Protocol version the server reports.", s.protocol(),
                    "target", name);
            m.gauge("minecraft_server_info", "Version and MOTD as labels; always 1.", 1,
                    "target", name, "version", s.versionName(), "motd", s.motd());
        }
        if (r.bedrock() != null) {
            BedrockStatus s = r.bedrock();
            m.gauge("minecraft_players_online", "Players online.", s.playersOnline(), "target", name);
            m.gauge("minecraft_players_max", "Player slots.", s.playersMax(), "target", name);
            m.gauge("minecraft_latency_seconds", "Round trip of the ping packet.", seconds(s.latency()),
                    "target", name);
            m.gauge("minecraft_protocol_version", "Protocol version the server reports.", s.protocol(),
                    "target", name);
            m.gauge("minecraft_server_info", "Version and MOTD as labels; always 1.", 1,
                    "target", name, "version", s.version(), "motd", s.motd());
        }
        if (r.target().queryAddress() != null) {
            m.gauge("minecraft_query_up", "1 if the UDP query answered.", r.query() != null ? 1 : 0,
                    "target", name);
        }
        if (r.query() != null) {
            m.gauge("minecraft_plugins", "Plugins the server reports through query.", r.query().plugins().size(),
                    "target", name, "software", r.query().software());
        }
    }

    private static double seconds(Duration d) {
        return d.toNanos() / 1e9;
    }
}
