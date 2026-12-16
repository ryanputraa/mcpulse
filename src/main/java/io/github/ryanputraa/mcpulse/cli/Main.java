package io.github.ryanputraa.mcpulse.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.ryanputraa.mcpulse.Version;
import io.github.ryanputraa.mcpulse.exporter.ExporterServer;
import io.github.ryanputraa.mcpulse.exporter.ProbePolicy;
import io.github.ryanputraa.mcpulse.exporter.ProbeResult;
import io.github.ryanputraa.mcpulse.exporter.Prober;
import io.github.ryanputraa.mcpulse.exporter.Target;
import io.github.ryanputraa.mcpulse.protocol.BedrockStatus;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.JavaStatus;
import io.github.ryanputraa.mcpulse.protocol.QueryResult;
import io.github.ryanputraa.mcpulse.protocol.SrvResolver;
import java.io.IOException;
import java.io.PrintStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** {@code mcpulse status <address>} and {@code mcpulse serve --target ...}. */
public final class Main {
    static final int OK = 0;
    static final int USAGE = 1;
    static final int DOWN = 2;

    static final String HELP = """
            mcpulse %s: check Minecraft servers, or export their status to Prometheus.

            Usage:
              mcpulse status ADDRESS [options]     Ping one server and print what it says
              mcpulse serve --target NAME=ADDRESS  Run the Prometheus exporter
              mcpulse version                      Print the version
              mcpulse help [status|serve]          Show help for a command

            ADDRESS is what a player would type: play.example.net, 10.0.0.5:25566 or
            [2001:db8::1]:25565. Prefix bedrock:// for Bedrock Edition (UDP 19132 by default).
            """;

    static final String STATUS_HELP = """
            Usage: mcpulse status ADDRESS [options]

            Pings a Java Edition server (or a Bedrock one) the way the multiplayer screen does.
            Java addresses without a port follow _minecraft._tcp SRV records. Servers older than
            1.7 are pinged with the legacy protocol automatically.

            Options:
              --bedrock          Bedrock Edition (same as a bedrock:// address)
              --query[=PORT]     Also ask the UDP query protocol for players, software and plugins
                                 (needs enable-query=true; PORT defaults to the game port)
              --json             Print JSON instead of text
              --timeout SECONDS  Give up after this long, for the whole check (default 5)
              --no-srv           Don't look up SRV records
              --favicon FILE     Save the server icon as a PNG
              -h, --help         Show this help

            Exit status: 0 when the server answered, 2 when it didn't, 1 on bad usage.
            A failed query doesn't change the exit status; it is reported next to the status.
            """;

    static final String SERVE_HELP = """
            Usage: mcpulse serve --target NAME=ADDRESS [--target ...] [options]

            Serves Prometheus metrics: /metrics probes every target, /probe?target=NAME one.

            Targets:
              --target NAME=ADDRESS   A server to watch; repeat for more. ADDRESS may start with
                                      java:// or bedrock:// and a Java target may end with ?query
                                      or ?query=PORT to collect query metrics too.

            Options:
              --listen [HOST]:PORT    Where to listen (default 0.0.0.0:9940)
              --timeout SECONDS       Time budget per probe (default 5); Prometheus' own scrape
                                      timeout lowers it when that is shorter
              --allow-target PATTERN  Let /probe?target= take addresses that aren't configured
                                      targets, if they match: a host name, *.domain, an IP or a
                                      CIDR range. Repeat, or separate with commas.
              --allow-any-target      Let /probe?target= take any address. Anyone who can reach
                                      the exporter can then make it send packets anywhere.
              -h, --help              Show this help

            Every option can also come from the environment; flags win:
              MCPULSE_TARGETS             Targets, separated by commas or spaces
              MCPULSE_LISTEN              Like --listen
              MCPULSE_TIMEOUT             Like --timeout
              MCPULSE_ALLOW_TARGETS       Like --allow-target, comma-separated
              MCPULSE_ALLOW_ANY_TARGET    true to act like --allow-any-target
            """;

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private Main() {}

    public static void main(String[] args) {
        int code = run(args, System.out, System.err, System.getenv());
        // After serve, the JVM is already shutting down; exiting again from here would hang.
        if (code != OK || args.length == 0 || !args[0].equals("serve")) {
            System.exit(code);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        return run(args, out, err, Map.of());
    }

    static int run(String[] args, PrintStream out, PrintStream err, Map<String, String> env) {
        return run(args, out, err, env, null);
    }

    /** As {@link #main}, but {@code serve} returns when {@code stop} counts down, if it is given. */
    static int run(String[] args, PrintStream out, PrintStream err, Map<String, String> env, CountDownLatch stop) {
        if (args.length == 0) {
            err.print(HELP.formatted(Version.get()));
            return USAGE;
        }
        List<String> rest = List.of(args).subList(1, args.length);
        try {
            return switch (args[0]) {
                case "status" -> status(rest, out, err);
                case "serve" -> serve(rest, out, env, stop);
                case "version", "--version", "-V" -> {
                    out.println("mcpulse " + Version.get());
                    yield OK;
                }
                case "help", "--help", "-h" -> {
                    String topic = rest.isEmpty() ? "" : rest.getFirst();
                    out.print(switch (topic) {
                        case "status" -> STATUS_HELP;
                        case "serve" -> SERVE_HELP;
                        default -> HELP.formatted(Version.get());
                    });
                    yield OK;
                }
                default -> throw new UsageException("unknown command " + args[0] + " (try mcpulse help)");
            };
        } catch (IllegalArgumentException e) {
            err.println("mcpulse: " + e.getMessage());
            return USAGE;
        } catch (Exception e) {
            err.println("mcpulse: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
            return USAGE;
        }
    }

    /** A mistake on the command line; exits 1 with a one-line message. */
    static final class UsageException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    /**
     * Splits {@code --name value} and {@code --name=value}. Options in {@code valued} take a value,
     * {@code flags} don't, and {@code optional} may have one, but only in the {@code =} form.
     */
    private record Parsed(List<String> positional, Map<String, List<String>> options) {

        static Parsed of(List<String> args, List<String> valued, List<String> flags, List<String> optional) {
            List<String> positional = new ArrayList<>();
            Map<String, List<String>> options = new LinkedHashMap<>();
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (!a.startsWith("-") || a.equals("-")) {
                    positional.add(a);
                    continue;
                }
                String name = a;
                String value = null;
                int eq = a.indexOf('=');
                if (a.startsWith("--") && eq > 0) {
                    name = a.substring(0, eq);
                    value = a.substring(eq + 1);
                }
                if (valued.contains(name)) {
                    if (value == null) {
                        if (i + 1 >= args.size()) {
                            throw new UsageException(name + " needs a value");
                        }
                        value = args.get(++i);
                    }
                } else if (flags.contains(name)) {
                    if (value != null) {
                        throw new UsageException(name + " doesn't take a value");
                    }
                    value = "";
                } else if (optional.contains(name)) {
                    value = value == null ? "" : value;
                } else {
                    throw new UsageException("unknown option " + a);
                }
                options.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            }
            return new Parsed(positional, options);
        }

        boolean has(String name) {
            return options.containsKey(name);
        }

        String last(String name) {
            List<String> values = options.get(name);
            return values == null ? null : values.getLast();
        }

        List<String> all(String name) {
            return options.getOrDefault(name, List.of());
        }
    }

    /** Seconds as {@code 2}, {@code 2.5}, {@code 2s} or {@code 500ms}. */
    static Duration duration(String what, String value) {
        String v = value.strip().toLowerCase(Locale.ROOT);
        double scale = 1;
        if (v.endsWith("ms")) {
            v = v.substring(0, v.length() - 2);
            scale = 0.001;
        } else if (v.endsWith("s")) {
            v = v.substring(0, v.length() - 1);
        }
        try {
            double s = Double.parseDouble(v) * scale;
            if (s >= 0.001 && s <= 120) {
                return Duration.ofNanos((long) (s * 1e9));
            }
        } catch (NumberFormatException e) {
            // fall through
        }
        throw new UsageException(what + " takes seconds from 0.001 to 120, like 5, 2.5 or 500ms, not " + value);
    }

    private static int port(String text, String option) {
        try {
            int port = Integer.parseInt(text);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // fall through
        }
        throw new UsageException(option + " takes a port from 1 to 65535, not " + text);
    }

    // ---------------------------------------------------------------- status

    private static int status(List<String> args, PrintStream out, PrintStream err) throws IOException {
        Parsed p = Parsed.of(args, List.of("--timeout", "--favicon"),
                List.of("--bedrock", "--json", "--no-srv", "-h", "--help"), List.of("--query"));
        if (p.has("-h") || p.has("--help")) {
            out.print(STATUS_HELP);
            return OK;
        }
        if (p.positional().isEmpty()) {
            throw new UsageException("status needs an address (try mcpulse help status)");
        }
        if (p.positional().size() > 1) {
            throw new UsageException("status takes one address, got " + String.join(" ", p.positional()));
        }
        String address = p.positional().getFirst();
        Target.Edition edition = Target.Edition.JAVA;
        if (address.startsWith("bedrock://")) {
            edition = Target.Edition.BEDROCK;
            address = address.substring("bedrock://".length());
        } else if (address.startsWith("java://")) {
            address = address.substring("java://".length());
        } else if (address.contains("://")) {
            throw new UsageException("unknown scheme in " + address + " (use java:// or bedrock://)");
        }
        if (p.has("--bedrock")) {
            edition = Target.Edition.BEDROCK;
        }
        boolean query = p.has("--query");
        int queryPort = 0;
        if (query) {
            if (edition == Target.Edition.BEDROCK) {
                throw new UsageException("--query is for Java Edition servers");
            }
            String port = p.last("--query");
            if (!port.isEmpty()) {
                queryPort = port(port, "--query");
            }
        }
        HostPort.parse(address, edition.defaultPort()); // a bad address is a usage mistake, not a down server
        Duration timeout = p.has("--timeout") ? duration("--timeout", p.last("--timeout")) : Duration.ofSeconds(5);
        boolean json = p.has("--json");
        SrvResolver srv = p.has("--no-srv") ? SrvResolver.NONE : SrvResolver.dns();

        Target target = new Target(address, edition, address, query, queryPort);
        ProbeResult r = new Prober(timeout, srv).probe(target);

        if (!r.up()) {
            if (json) {
                ObjectNode doc = MAPPER.createObjectNode();
                doc.put("address", address).put("edition", edition.label()).put("online", false)
                        .put("error", r.error());
                out.println(MAPPER.writeValueAsString(doc));
            } else {
                err.println(address + ": " + r.error());
            }
            return DOWN;
        }
        if (p.has("--favicon")) {
            saveFavicon(r.java(), Path.of(p.last("--favicon")), err);
        }
        if (json) {
            out.println(MAPPER.writeValueAsString(toJson(address, r)));
        } else {
            printText(r, out);
        }
        return OK;
    }

    static ObjectNode toJson(String address, ProbeResult r) {
        ObjectNode doc = MAPPER.createObjectNode();
        doc.put("address", address).put("edition", r.target().edition().label()).put("online", true);
        if (r.java() != null) {
            JavaStatus s = r.java();
            doc.put("host", s.address().toString());
            doc.putObject("version").put("name", s.versionName()).put("protocol", s.protocol());
            ObjectNode players = doc.putObject("players").put("online", s.playersOnline()).put("max", s.playersMax());
            ArrayNode sample = players.putArray("sample");
            s.playerSample().forEach(sample::add);
            doc.put("motd", s.motd()).put("latencyMs", ms(s.latency())).put("favicon", s.hasFavicon())
                    .put("legacy", s.legacy());
        } else {
            BedrockStatus s = r.bedrock();
            doc.put("host", s.address().toString());
            doc.putObject("version").put("name", s.version()).put("protocol", s.protocol());
            doc.putObject("players").put("online", s.playersOnline()).put("max", s.playersMax());
            doc.put("motd", s.motd()).put("levelName", s.levelName()).put("gameMode", s.gameMode())
                    .put("latencyMs", ms(s.latency()));
        }
        if (r.query() != null) {
            QueryResult q = r.query();
            ObjectNode qn = doc.putObject("query");
            qn.put("host", q.address().toString()).put("motd", q.motd()).put("version", q.version())
                    .put("software", q.software()).put("map", q.map()).put("gameType", q.gameType());
            ArrayNode players = qn.putArray("players");
            q.players().forEach(players::add);
            ArrayNode plugins = qn.putArray("plugins");
            q.plugins().forEach(plugins::add);
        } else if (r.queryError() != null) {
            doc.put("queryError", r.queryError());
        }
        return doc;
    }

    private static double ms(Duration d) {
        return Math.round(d.toNanos() / 100_000.0) / 10.0;
    }

    private static void printText(ProbeResult r, PrintStream out) {
        if (r.java() != null) {
            JavaStatus s = r.java();
            out.printf("%s (Java Edition%s)%n", s.address(), s.legacy() ? ", legacy ping" : "");
            String version = s.versionName().isEmpty() ? "unknown" : s.versionName();
            row(out, "Version", s.protocol() >= 0 ? version + " (protocol " + s.protocol() + ")" : version);
            List<String> names = r.query() != null ? r.query().players() : s.playerSample();
            String who = names.isEmpty() ? "" : ": " + String.join(", ", names);
            row(out, "Players", s.playersOnline() + " / " + s.playersMax() + who);
            row(out, "MOTD", s.motd());
            row(out, "Latency", millis(s.latency()));
        } else {
            BedrockStatus s = r.bedrock();
            out.printf("%s (Bedrock Edition)%n", s.address());
            row(out, "Version", s.version() + " (protocol " + s.protocol() + ")");
            row(out, "Players", s.playersOnline() + " / " + s.playersMax());
            row(out, "MOTD", s.motd());
            if (!s.levelName().isEmpty()) {
                row(out, "World", s.levelName());
            }
            if (!s.gameMode().isEmpty()) {
                row(out, "Mode", s.gameMode());
            }
            row(out, "Latency", millis(s.latency()));
        }
        if (r.query() != null) {
            QueryResult q = r.query();
            if (!q.software().isEmpty()) {
                row(out, "Software", q.software());
            }
            if (!q.plugins().isEmpty()) {
                row(out, "Plugins", q.plugins().size() + ": " + String.join(", ", q.plugins()));
            }
            if (!q.map().isEmpty()) {
                row(out, "Map", q.map());
            }
        } else if (r.queryError() != null) {
            row(out, "Query", r.queryError());
        }
    }

    static String millis(Duration d) {
        return String.format(Locale.ROOT, "%.1f ms", d.toNanos() / 1_000_000.0);
    }

    /** A labelled row; a value with several lines, like a two-line MOTD, keeps its indent. */
    private static void row(PrintStream out, String label, String value) {
        String[] lines = value.split("\n", -1);
        out.printf("  %-9s %s%n", label, lines[0].strip());
        for (int i = 1; i < lines.length; i++) {
            out.printf("  %-9s %s%n", "", lines[i].strip());
        }
    }

    private static void saveFavicon(JavaStatus s, Path file, PrintStream err) throws IOException {
        String prefix = "data:image/png;base64,";
        if (s == null || s.favicon() == null) {
            err.println("mcpulse: the server has no icon; nothing saved to " + file);
            return;
        }
        if (!s.favicon().startsWith(prefix)) {
            err.println("mcpulse: the server's icon isn't a base64 PNG; nothing saved");
            return;
        }
        byte[] png;
        try {
            png = Base64.getDecoder().decode(s.favicon().substring(prefix.length()).replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            err.println("mcpulse: the server's icon isn't valid base64; nothing saved");
            return;
        }
        Files.write(file, png);
    }

    // ---------------------------------------------------------------- serve

    private static int serve(List<String> args, PrintStream out, Map<String, String> env, CountDownLatch stop)
            throws IOException, InterruptedException {
        Parsed p = Parsed.of(args, List.of("--target", "--listen", "--timeout", "--allow-target"),
                List.of("--allow-any-target", "-h", "--help"), List.of());
        if (p.has("-h") || p.has("--help")) {
            out.print(SERVE_HELP);
            return OK;
        }
        if (!p.positional().isEmpty()) {
            throw new UsageException("unexpected " + p.positional().getFirst() + " (targets go after --target)");
        }

        List<String> specs = new ArrayList<>(p.all("--target"));
        if (specs.isEmpty()) {
            specs.addAll(split(env(env, "MCPULSE_TARGETS"), "[,\\s]+"));
        }
        List<Target> targets = new ArrayList<>();
        for (String spec : specs) {
            targets.add(Target.parse(spec));
        }
        if (targets.stream().map(Target::name).distinct().count() != targets.size()) {
            throw new UsageException("target names must be unique");
        }

        String listenText = p.has("--listen") ? p.last("--listen") : env(env, "MCPULSE_LISTEN");
        HostPort listen = listenText == null ? new HostPort("0.0.0.0", 9940, true) : listen(listenText);

        String timeoutText = p.has("--timeout") ? p.last("--timeout") : env(env, "MCPULSE_TIMEOUT");
        Duration timeout = timeoutText == null ? Duration.ofSeconds(5) : duration("--timeout", timeoutText);

        List<String> patterns = new ArrayList<>();
        p.all("--allow-target").forEach(v -> patterns.addAll(split(v, ",")));
        if (patterns.isEmpty()) {
            patterns.addAll(split(env(env, "MCPULSE_ALLOW_TARGETS"), ","));
        }
        String anyEnv = env(env, "MCPULSE_ALLOW_ANY_TARGET");
        boolean any = p.has("--allow-any-target")
                || (anyEnv != null && List.of("1", "true", "yes", "on").contains(anyEnv.toLowerCase(Locale.ROOT)));
        ProbePolicy policy = any ? ProbePolicy.ANY : ProbePolicy.allow(patterns);

        if (targets.isEmpty() && !policy.allowsUnlisted()) {
            throw new UsageException("serve needs at least one --target (try mcpulse help serve)");
        }

        Prober prober = new Prober(timeout, SrvResolver.dns());
        ExporterServer server;
        try {
            server = new ExporterServer(new InetSocketAddress(listen.host(), listen.port()), prober, targets, policy);
        } catch (BindException e) {
            throw new IOException("can't listen on " + listen + ": " + e.getMessage(), e);
        }
        server.start();
        out.printf("mcpulse %s listening on http://%s/metrics, %d target%s, %d ms per probe%n",
                Version.get(), new HostPort(listen.host(), server.port(), true), targets.size(),
                targets.size() == 1 ? "" : "s", timeout.toMillis());
        for (Target t : targets) {
            out.printf("  %-16s %-7s %s%s%n", t.name(), t.edition().label(), t.address(),
                    t.query() ? " with query" + (t.queryPort() > 0 ? " on port " + t.queryPort() : "") : "");
        }
        if (policy.allowsUnlisted()) {
            out.println("/probe also takes: " + policy);
        }
        out.flush();
        if (stop == null) {
            CountDownLatch done = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                done.countDown();
            }));
            done.await();
        } else {
            try {
                stop.await();
            } finally {
                server.close();
            }
        }
        return OK;
    }

    private static String env(Map<String, String> env, String name) {
        String v = env.get(name);
        return v == null || v.isBlank() ? null : v.strip();
    }

    /**
     * {@code :9940} or {@code 9940} listens everywhere, like {@code 0.0.0.0:9940}. Port 0 picks a
     * free port, which the startup line then shows.
     */
    static HostPort listen(String text) {
        String t = text.strip();
        if (t.startsWith(":")) {
            t = "0.0.0.0" + t;
        } else if (t.matches("\\d+")) {
            t = "0.0.0.0:" + t;
        }
        if (t.endsWith(":0")) {
            HostPort any = HostPort.parse(t.substring(0, t.length() - 2), 9940);
            return new HostPort(any.host(), 0, true);
        }
        return HostPort.parse(t, 9940);
    }

    private static List<String> split(String text, String separator) {
        List<String> parts = new ArrayList<>();
        if (text != null) {
            for (String part : text.split(separator)) {
                if (!part.isBlank()) {
                    parts.add(part.strip());
                }
            }
        }
        return parts;
    }
}
