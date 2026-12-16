package io.github.ryanputraa.mcpulse.exporter;

import com.sun.net.httpserver.HttpExchange;
import io.github.ryanputraa.mcpulse.Version;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * A Prometheus exporter over the JDK's built-in HTTP server.
 *
 * <ul>
 *   <li>{@code /metrics} probes every configured target.</li>
 *   <li>{@code /probe?target=name} probes one configured target, for per-target scrape intervals.
 *       With {@code --allow-any-target}, {@code target} may also be any address, blackbox-exporter
 *       style; it is off by default so the exporter can't be used to scan other hosts.</li>
 * </ul>
 */
public final class ExporterServer implements AutoCloseable {
    private final HttpServer http;
    private final Prober prober;
    private final List<Target> targets;
    private final boolean allowAnyTarget;

    public ExporterServer(InetSocketAddress listen, Prober prober, List<Target> targets, boolean allowAnyTarget)
            throws IOException {
        this.prober = prober;
        this.targets = List.copyOf(targets);
        this.allowAnyTarget = allowAnyTarget;
        this.http = HttpServer.create(listen, 0);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/metrics", this::metrics);
        http.createContext("/probe", this::probe);
        http.createContext("/", this::index);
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
    }

    private void metrics(HttpExchange ex) throws IOException {
        MetricsWriter m = new MetricsWriter();
        m.gauge("mcpulse_build_info", "mcpulse version; always 1.", 1, "version", Version.get());
        prober.probeAll(targets).forEach(r -> Prober.write(m, r));
        send(ex, 200, "text/plain; version=0.0.4; charset=utf-8", m.render());
    }

    private void probe(HttpExchange ex) throws IOException {
        String wanted = params(ex.getRequestURI().getRawQuery()).get("target");
        if (wanted == null || wanted.isBlank()) {
            send(ex, 400, "text/plain; charset=utf-8", "missing ?target=\n");
            return;
        }
        Target target = targets.stream().filter(t -> t.name().equals(wanted)).findFirst().orElse(null);
        if (target == null) {
            if (!allowAnyTarget) {
                send(ex, 404, "text/plain; charset=utf-8",
                        "unknown target " + wanted + " (start with --allow-any-target to probe any address)\n");
                return;
            }
            try {
                target = Target.parse(wanted);
            } catch (IllegalArgumentException e) {
                send(ex, 400, "text/plain; charset=utf-8", e.getMessage() + "\n");
                return;
            }
        }
        MetricsWriter m = new MetricsWriter();
        Prober.write(m, prober.probe(target));
        send(ex, 200, "text/plain; version=0.0.4; charset=utf-8", m.render());
    }

    private void index(HttpExchange ex) throws IOException {
        if (!ex.getRequestURI().getPath().equals("/")) {
            send(ex, 404, "text/plain; charset=utf-8", "not found\n");
            return;
        }
        StringBuilder html = new StringBuilder("<!doctype html><title>mcpulse</title><h1>mcpulse " + Version.get()
                + "</h1><p><a href=\"/metrics\">/metrics</a></p><ul>");
        for (Target t : targets) {
            String n = t.name().replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
            String q = java.net.URLEncoder.encode(t.name(), java.nio.charset.StandardCharsets.UTF_8);
            html.append("<li><a href=\"/probe?target=").append(q).append("\">").append(n).append("</a></li>");
        }
        send(ex, 200, "text/html; charset=utf-8", html.append("</ul>").toString());
    }

    static Map<String, String> params(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) {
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
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
