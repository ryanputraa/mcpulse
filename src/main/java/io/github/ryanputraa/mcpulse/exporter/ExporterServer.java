package io.github.ryanputraa.mcpulse.exporter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.ryanputraa.mcpulse.Version;
import io.github.ryanputraa.mcpulse.protocol.AddressGuard;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A Prometheus exporter over the JDK's built-in HTTP server.
 *
 * <ul>
 *   <li>{@code /metrics} probes every configured target.</li>
 *   <li>{@code /probe?target=name} probes one configured target, for per-target scrape intervals.
 *       With a {@link ProbePolicy} that allows it, {@code target} may also be an address,
 *       blackbox-exporter style; that is off by default so the exporter can't be used to scan
 *       other hosts.</li>
 * </ul>
 *
 * <p>Prometheus sends its scrape timeout in a header; probes are cut short to fit inside it, so a
 * slow server shows up as {@code minecraft_up 0} rather than as a failed scrape.
 */
public final class ExporterServer implements AutoCloseable {
    static final String METRICS_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    private static final String TEXT = "text/plain; charset=utf-8";
    /** Taken off Prometheus' scrape timeout to leave room for the HTTP round trip, as blackbox_exporter does. */
    static final Duration SCRAPE_TIMEOUT_OFFSET = Duration.ofMillis(500);
    private static final Duration MIN_BUDGET = Duration.ofMillis(100);

    private final HttpServer http;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Prober prober;
    private final List<Target> targets;
    private final ProbePolicy policy;

    public ExporterServer(InetSocketAddress listen, Prober prober, List<Target> targets, ProbePolicy policy)
            throws IOException {
        Set<String> names = new HashSet<>();
        for (Target t : targets) {
            if (!names.add(t.name())) {
                throw new IllegalArgumentException("two targets are named " + t.name());
            }
        }
        this.prober = prober;
        this.targets = List.copyOf(targets);
        this.policy = policy;
        this.http = HttpServer.create(listen, 0);
        http.setExecutor(executor);
        http.createContext("/metrics", handler("/metrics", this::metrics));
        http.createContext("/probe", handler("/probe", this::probe));
        http.createContext("/", handler("/", this::index));
    }

    public void start() {
        http.start();
    }

    public int port() {
        return http.getAddress().getPort();
    }

    @Override
    public void close() {
        http.stop(0);
        executor.shutdownNow();
    }

    private interface Handler {
        void handle(HttpExchange ex) throws IOException;
    }

    /** Exact paths only, GET and HEAD only, and a 500 instead of a dropped connection on a bug. */
    private static HttpHandler handler(String path, Handler h) {
        return ex -> {
            // The catch sits inside the try-with-resources: its resource is closed before an outer
            // catch would run, and a closed exchange can't send the 500.
            try (ex) {
                try {
                    if (!ex.getRequestURI().getPath().equals(path)) {
                        send(ex, 404, TEXT, "not found\n");
                    } else if (!ex.getRequestMethod().equals("GET") && !ex.getRequestMethod().equals("HEAD")) {
                        ex.getResponseHeaders().set("Allow", "GET, HEAD");
                        send(ex, 405, TEXT, "method not allowed\n");
                    } else {
                        h.handle(ex);
                    }
                } catch (RuntimeException e) {
                    send(ex, 500, TEXT, "internal error\n");
                }
            }
        };
    }

    private void metrics(HttpExchange ex) throws IOException {
        MetricsWriter m = new MetricsWriter();
        m.gauge("mcpulse_build_info", "mcpulse version; always 1.", 1, "version", Version.get());
        prober.probeAll(targets, budget(ex)).forEach(r -> Prober.write(m, r));
        send(ex, 200, METRICS_TYPE, m.render());
    }

    private void probe(HttpExchange ex) throws IOException {
        Map<String, String> params;
        try {
            params = params(ex.getRequestURI().getRawQuery());
        } catch (IllegalArgumentException e) {
            send(ex, 400, TEXT, "malformed query string\n");
            return;
        }
        String wanted = params.get("target");
        if (wanted == null || wanted.isBlank()) {
            send(ex, 400, TEXT, "missing ?target=\n");
            return;
        }
        Target target = targets.stream().filter(t -> t.name().equals(wanted)).findFirst().orElse(null);
        ProbeResult result;
        if (target != null) {
            result = prober.probe(target, budget(ex), AddressGuard.ALLOW_ALL);
        } else {
            if (!policy.allowsUnlisted()) {
                send(ex, 404, TEXT, "unknown target " + wanted
                        + " (list it with --target, or allow addresses with --allow-target)\n");
                return;
            }
            try {
                target = Target.parse(wanted);
            } catch (IllegalArgumentException e) {
                send(ex, 400, TEXT, e.getMessage() + "\n");
                return;
            }
            if (!policy.admits(target.hostPort())) {
                send(ex, 403, TEXT, target.address() + " is not in the --allow-target list\n");
                return;
            }
            result = prober.probe(target, budget(ex), policy.guard());
        }
        MetricsWriter m = new MetricsWriter();
        Prober.write(m, result);
        send(ex, 200, METRICS_TYPE, m.render());
    }

    /** The configured timeout, or less when Prometheus says it will give up sooner. */
    Duration budget(HttpExchange ex) {
        return budget(prober.timeout(), ex.getRequestHeaders().getFirst("X-Prometheus-Scrape-Timeout-Seconds"));
    }

    static Duration budget(Duration configured, String scrapeTimeoutHeader) {
        if (scrapeTimeoutHeader == null) {
            return configured;
        }
        try {
            double seconds = Double.parseDouble(scrapeTimeoutHeader.strip());
            if (!(seconds > 0) || Double.isInfinite(seconds)) {
                return configured;
            }
            Duration scrape = Duration.ofNanos((long) (seconds * 1e9)).minus(SCRAPE_TIMEOUT_OFFSET);
            if (scrape.compareTo(MIN_BUDGET) < 0) {
                scrape = MIN_BUDGET;
            }
            return scrape.compareTo(configured) < 0 ? scrape : configured;
        } catch (NumberFormatException e) {
            return configured;
        }
    }

    private void index(HttpExchange ex) throws IOException {
        StringBuilder html = new StringBuilder("<!doctype html><meta charset=\"utf-8\"><title>mcpulse</title>")
                .append("<h1>mcpulse ").append(html(Version.get())).append("</h1>")
                .append("<p><a href=\"/metrics\">/metrics</a> probes every target. ")
                .append("<code>/probe?target=NAME</code> probes one:</p><ul>");
        for (Target t : targets) {
            String q = URLEncoder.encode(t.name(), StandardCharsets.UTF_8);
            html.append("<li><a href=\"/probe?target=").append(q).append("\">").append(html(t.name()))
                    .append("</a> ").append(html(t.edition().label())).append(' ').append(html(t.address()))
                    .append("</li>");
        }
        html.append("</ul><p>Addresses /probe may also reach: ").append(html(policy.toString())).append("</p>");
        send(ex, 200, "text/html; charset=utf-8", html.toString());
    }

    private static String html(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Decodes a query string; throws IllegalArgumentException on bad percent-encoding. */
    static Map<String, String> params(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            out.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        return out;
    }

    private static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        if (ex.getRequestMethod().equals("HEAD")) {
            ex.sendResponseHeaders(status, -1);
            return;
        }
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
