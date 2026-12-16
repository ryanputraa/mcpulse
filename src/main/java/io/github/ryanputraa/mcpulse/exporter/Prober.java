package io.github.ryanputraa.mcpulse.exporter;

import io.github.ryanputraa.mcpulse.protocol.AddressGuard;
import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.BedrockStatus;
import io.github.ryanputraa.mcpulse.protocol.Deadline;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.JavaPinger;
import io.github.ryanputraa.mcpulse.protocol.JavaStatus;
import io.github.ryanputraa.mcpulse.protocol.ProbeException;
import io.github.ryanputraa.mcpulse.protocol.QueryClient;
import io.github.ryanputraa.mcpulse.protocol.QueryResult;
import io.github.ryanputraa.mcpulse.protocol.SrvResolver;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/** Probes targets and turns the results into metrics. Safe to use from many threads at once. */
public final class Prober {
    /** Longest MOTD or version text put in a label, so one odd server can't bloat every scrape. */
    static final int MAX_LABEL_LENGTH = 200;

    private final Duration timeout;
    private final SrvResolver srv;

    public Prober(Duration timeout, SrvResolver srv) {
        this.timeout = timeout;
        this.srv = srv;
    }

    public Duration timeout() {
        return timeout;
    }

    public ProbeResult probe(Target target) {
        return probe(target, timeout, AddressGuard.ALLOW_ALL);
    }

    /**
     * Probes one target within {@code budget}. For a query target the status ping and the query
     * run side by side (they are different sockets on the server), so a probe takes at most one
     * budget, never two.
     */
    public ProbeResult probe(Target target, Duration budget, AddressGuard guard) {
        long start = System.nanoTime();
        Deadline deadline = Deadline.after(budget);
        JavaStatus js = null;
        BedrockStatus bs = null;
        QueryResult qr = null;
        String error = null;
        String queryError = null;
        try {
            HostPort typed = target.hostPort();
            if (target.edition() == Target.Edition.BEDROCK) {
                bs = new BedrockPinger(budget, guard).ping(typed, deadline);
            } else {
                JavaPinger pinger = new JavaPinger(budget, srv, guard);
                HostPort located = pinger.locate(typed, deadline);
                FutureTask<QueryResult> query = null;
                if (target.query()) {
                    // Query lives on the host the game connects to, on the game port unless told otherwise.
                    HostPort queryAt = new HostPort(located.host(),
                            target.queryPort() > 0 ? target.queryPort() : located.port(), true);
                    QueryClient client = new QueryClient(budget, guard);
                    query = new FutureTask<>(() -> client.query(queryAt, deadline));
                    Thread.ofVirtual().name("query-" + target.name()).start(query);
                }
                try {
                    js = pinger.ping(typed, located, deadline);
                } finally {
                    if (query != null) {
                        try {
                            qr = query.get();
                        } catch (ExecutionException e) {
                            queryError = message(e.getCause());
                        }
                    }
                }
            }
        } catch (ProbeException e) {
            error = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "interrupted";
        } catch (RuntimeException e) {
            // A bug here must cost one target its metrics, not fail the whole scrape.
            error = "internal error: " + e;
        }
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        return new ProbeResult(target, error == null, error, js, bs, qr, queryError, took);
    }

    private static String message(Throwable t) {
        return t.getMessage() != null ? t.getMessage() : t.toString();
    }

    /** Probes all targets at once, one virtual thread each, so a slow server doesn't hold up the rest. */
    public List<ProbeResult> probeAll(List<Target> targets, Duration budget) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ProbeResult>> futures = targets.stream()
                    .map(t -> pool.submit(() -> probe(t, budget, AddressGuard.ALLOW_ALL)))
                    .toList();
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
        m.gauge("minecraft_up", "1 if the server answered the status ping, 0 if not.", r.up() ? 1 : 0,
                "target", name, "edition", r.target().edition().label());
        m.gauge("minecraft_probe_duration_seconds", "How long the whole probe took, query included.",
                seconds(r.took()), "target", name);
        if (r.java() != null) {
            JavaStatus s = r.java();
            players(m, name, s.playersOnline(), s.playersMax(), s.latency(), s.protocol());
            m.gauge("minecraft_server_info", "Version and MOTD as labels; always 1.", 1,
                    "target", name, "version", label(s.versionName()), "motd", label(s.motd()));
        }
        if (r.bedrock() != null) {
            BedrockStatus s = r.bedrock();
            players(m, name, s.playersOnline(), s.playersMax(), s.latency(), s.protocol());
            m.gauge("minecraft_server_info", "Version and MOTD as labels; always 1.", 1,
                    "target", name, "version", label(s.version()), "motd", label(s.motd()));
        }
        if (r.target().query()) {
            m.gauge("minecraft_query_up", "1 if the UDP query answered, 0 if not.", r.query() != null ? 1 : 0,
                    "target", name);
        }
        if (r.query() != null) {
            m.gauge("minecraft_plugins", "Plugins the server lists through query.", r.query().plugins().size(),
                    "target", name, "software", label(r.query().software()));
        }
    }

    private static void players(MetricsWriter m, String name, int online, int max, Duration latency, int protocol) {
        m.gauge("minecraft_players_online", "Players online.", online, "target", name);
        m.gauge("minecraft_players_max", "Player slots.", max, "target", name);
        m.gauge("minecraft_latency_seconds", "Round trip of the ping packet.", seconds(latency), "target", name);
        m.gauge("minecraft_protocol_version", "Protocol version the server reports.", protocol, "target", name);
    }

    static String label(String text) {
        String s = text == null ? "" : text;
        if (s.codePointCount(0, s.length()) <= MAX_LABEL_LENGTH) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, MAX_LABEL_LENGTH)) + "...";
    }

    private static double seconds(Duration d) {
        return d.toNanos() / 1e9;
    }
}
