package io.github.ryanputraa.mcpulse.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.ryanputraa.mcpulse.Version;
import io.github.ryanputraa.mcpulse.exporter.ExporterServer;
import io.github.ryanputraa.mcpulse.exporter.ProbePolicy;
import io.github.ryanputraa.mcpulse.exporter.Prober;
import io.github.ryanputraa.mcpulse.exporter.Target;
import io.github.ryanputraa.mcpulse.protocol.BedrockPinger;
import io.github.ryanputraa.mcpulse.protocol.BedrockStatus;
import io.github.ryanputraa.mcpulse.protocol.HostPort;
import io.github.ryanputraa.mcpulse.protocol.JavaPinger;
import io.github.ryanputraa.mcpulse.protocol.JavaStatus;
import io.github.ryanputraa.mcpulse.protocol.ProbeException;
import io.github.ryanputraa.mcpulse.protocol.QueryClient;
import io.github.ryanputraa.mcpulse.protocol.QueryResult;
import io.github.ryanputraa.mcpulse.protocol.SrvResolver;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** {@code mcpulse status <address>} and {@code mcpulse serve --target ...}. */
public final class Main {
    static final String USAGE = """
            Usage:
              mcpulse status <address> [--bedrock] [--query[=PORT]] [--json] [--timeout SECONDS]
              mcpulse serve --target NAME=ADDRESS [--target ...] [--listen HOST:PORT]
                            [--timeout SECONDS] [--allow-any-target]

            Addresses look like play.example.net, 10.0.0.5:25566 or bedrock://play.example.net.
            In serve, add ?query=PORT to a Java target to also read players and plugins over query.

            Exit status for status: 0 when the server answered, 2 when it didn't, 1 on bad usage.
            """;

    private Main() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].equals("-h") || args[0].equals("--help")) {
            out.print(USAGE);
            return args.length == 0 ? 1 : 0;
        }
        try {
            return switch (args[0]) {
                case "status" -> status(List.of(args).subList(1, args.length), out, err);
                case "serve" -> serve(List.of(args).subList(1, args.length), out);
                case "--version", "version" -> {
                    out.println("mcpulse " + Version.get());
                    yield 0;
                }
                default -> throw new IllegalArgumentException("unknown command " + args[0]);
            };
        } catch (IllegalArgumentException e) {
            err.println("mcpulse: " + e.getMessage());
            err.print(USAGE);
            return 1;
        } catch (Exception e) {
            err.println("mcpulse: " + e.getMessage());
            return 1;
        }
    }

    private static Duration timeout(String value) {
        try {
            double s = Double.parseDouble(value);
            if (s <= 0 || s > 120) {
                throw new NumberFormatException();
            }
            return Duration.ofMillis((long) (s * 1000));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--timeout takes seconds between 0 and 120");
        }
    }

    private static int status(List<String> args, PrintStream out, PrintStream err) throws Exception {
        String address = null;
        boolean bedrock = false;
        boolean json = false;
        String queryPort = null;
        Duration timeout = Duration.ofSeconds(5);
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("--bedrock")) {
                bedrock = true;
            } else if (a.equals("--json")) {
                json = true;
            } else if (a.equals("--query")) {
                queryPort = "";
            } else if (a.startsWith("--query=")) {
                queryPort = a.substring("--query=".length());
            } else if (a.equals("--timeout") && i + 1 < args.size()) {
                timeout = timeout(args.get(++i));
            } else if (a.startsWith("-")) {
                throw new IllegalArgumentException("unknown option " + a);
            } else if (address == null) {
                address = a;
            } else {
                throw new IllegalArgumentException("only one address, please");
            }
        }
        if (address == null) {
            throw new IllegalArgumentException("status needs an address");
        }
        if (address.startsWith("bedrock://")) {
            bedrock = true;
            address = address.substring("bedrock://".length());
        }
        if (bedrock && queryPort != null) {
            throw new IllegalArgumentException("--query is for Java Edition servers");
        }
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        ObjectNode doc = mapper.createObjectNode();
        try {
            if (bedrock) {
                BedrockStatus s = new BedrockPinger(timeout).ping(address);
                if (json) {
                    doc.put("edition", "bedrock").put("address", s.address().toString()).put("motd", s.motd())
                            .put("version", s.version()).put("protocol", s.protocol())
                            .put("online", s.playersOnline()).put("max", s.playersMax())
                            .put("levelName", s.levelName()).put("gameMode", s.gameMode())
                            .put("latencyMs", s.latency().toMillis());
                } else {
                    out.printf("%s (Bedrock Edition)%n", s.address());
                    row(out, "Version", s.version() + " (protocol " + s.protocol() + ")");
                    row(out, "Players", s.playersOnline() + " / " + s.playersMax());
                    row(out, "MOTD", s.motd());
                    if (!s.gameMode().isEmpty()) {
                        row(out, "Mode", s.gameMode());
                    }
                    row(out, "Latency", millis(s.latency()));
                }
            } else {
                JavaStatus s = new JavaPinger(timeout, SrvResolver.dns()).ping(address);
                QueryResult q = null;
                String queryError = null;
                if (queryPort != null) {
                    String host = HostPort.parse(address, JavaPinger.DEFAULT_PORT).host();
                    int port = queryPort.isEmpty() ? s.address().port() : Integer.parseInt(queryPort);
                    try {
                        q = new QueryClient(timeout).query(new HostPort(host, port, true).toString());
                    } catch (ProbeException e) {
                        queryError = e.getMessage();
                    }
                }
                if (json) {
                    doc.put("edition", "java").put("address", s.address().toString()).put("motd", s.motd())
                            .put("version", s.versionName()).put("protocol", s.protocol())
                            .put("online", s.playersOnline()).put("max", s.playersMax())
                            .put("latencyMs", s.latency().toMillis()).put("favicon", s.hasFavicon());
                    s.playerSample().forEach(doc.putArray("sample")::add);
                    if (q != null) {
                        ObjectNode qn = doc.putObject("query");
                        qn.put("software", q.software()).put("map", q.map());
                        q.players().forEach(qn.putArray("players")::add);
                        q.plugins().forEach(qn.putArray("plugins")::add);
                    } else if (queryError != null) {
                        doc.put("queryError", queryError);
                    }
                } else {
                    out.printf("%s (Java Edition)%n", s.address());
                    row(out, "Version", s.versionName() + " (protocol " + s.protocol() + ")");
                    List<String> names = q != null ? q.players() : s.playerSample();
                    String who = names.isEmpty() ? "" : ": " + String.join(", ", names);
                    row(out, "Players", s.playersOnline() + " / " + s.playersMax() + who);
                    row(out, "MOTD", s.motd());
                    row(out, "Latency", millis(s.latency()));
                    if (q != null) {
                        if (!q.software().isEmpty()) {
                            row(out, "Software", q.software());
                        }
                        if (!q.plugins().isEmpty()) {
                            row(out, "Plugins", q.plugins().size() + ": " + String.join(", ", q.plugins()));
                        }
                    } else if (queryError != null) {
                        row(out, "Query", queryError);
                    }
                }
            }
        } catch (ProbeException e) {
            if (json) {
                doc.put("online", false).put("error", e.getMessage());
                out.println(mapper.writeValueAsString(doc.put("address", address)));
            } else {
                err.println(address + ": " + e.getMessage());
            }
            return 2;
        }
        if (json) {
            out.println(mapper.writeValueAsString(doc));
        }
        return 0;
    }

    static String millis(java.time.Duration d) {
        return String.format(java.util.Locale.ROOT, "%.1f ms", d.toNanos() / 1_000_000.0);
    }

    private static void row(PrintStream out, String label, String value) {
        out.printf("  %-9s %s%n", label, value);
    }

    private static int serve(List<String> args, PrintStream out) throws Exception {
        List<Target> targets = new ArrayList<>();
        HostPort listen = new HostPort("0.0.0.0", 9940, true);
        Duration timeout = Duration.ofSeconds(5);
        boolean anyTarget = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("--target") && i + 1 < args.size()) {
                targets.add(Target.parse(args.get(++i)));
            } else if (a.equals("--listen") && i + 1 < args.size()) {
                listen = HostPort.parse(args.get(++i), 9940);
            } else if (a.equals("--timeout") && i + 1 < args.size()) {
                timeout = timeout(args.get(++i));
            } else if (a.equals("--allow-any-target")) {
                anyTarget = true;
            } else {
                throw new IllegalArgumentException("unknown option " + a);
            }
        }
        if (targets.isEmpty() && !anyTarget) {
            throw new IllegalArgumentException("serve needs at least one --target");
        }
        if (targets.stream().map(Target::name).distinct().count() != targets.size()) {
            throw new IllegalArgumentException("target names must be unique");
        }
        Prober prober = new Prober(timeout, SrvResolver.dns());
        ExporterServer server = new ExporterServer(new java.net.InetSocketAddress(listen.host(), listen.port()),
                prober, targets, anyTarget ? ProbePolicy.ANY : ProbePolicy.CONFIGURED_ONLY);
        server.start();
        out.printf("mcpulse %s listening on %s, watching %d target(s)%n", Version.get(), listen,
                targets.size());
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            stop.countDown();
        }));
        stop.await();
        return 0;
    }
}
