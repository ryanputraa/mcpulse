# mcpulse

[![ci](https://github.com/ryanputraa/mcpulse/actions/workflows/ci.yml/badge.svg)](https://github.com/ryanputraa/mcpulse/actions/workflows/ci.yml)

Check a Minecraft server from your terminal, or watch all of them from Prometheus. One small Java 21
jar does both.

- **Java Edition** status through the Server List Ping, with SRV records, real round-trip latency
  and a fallback to the legacy ping for servers older than 1.7
- **Bedrock Edition** status through RakNet's unconnected ping
- **Query** (GameSpy4) for the full player list, the server software and its plugins
- **Prometheus exporter** with `/metrics` for every server you list and `/probe?target=` for
  blackbox-style scraping, fitted to Prometheus' scrape timeout
- Example alerts with promtool tests, and a Docker Compose file that brings up Prometheus and a
  ready-made Grafana dashboard
- Needs nothing but a Java 21 runtime; the only library inside is Jackson

mcpulse is an independent project. It is not affiliated with, endorsed by or connected to Mojang
Studios or Microsoft. "Minecraft" is a trademark of Mojang Synergies AB.

## Quick start

Download `mcpulse-<version>.jar` from the [releases page](https://github.com/ryanputraa/mcpulse/releases),
or build it yourself (see [Development](#development)), then:

```console
$ java -jar mcpulse.jar status 127.0.0.1 --query
127.0.0.1:25565 (Java Edition)
  Version   Paper 1.21.4 (protocol 769)
  Players   3 / 40: Steve, Alex, Notch
  MOTD      Survival, season 3
            Whitelist is open
  Latency   0.7 ms
  Software  Paper on 1.21.4-R0.1-SNAPSHOT
  Plugins   2: LuckPerms 5.4.141, EssentialsX 2.21.0
  Map       world
```

The output in this README is real, but it was captured against the small fake servers from the test
sources running on `127.0.0.1`, not against a real Minecraft server. That is why the latency is so
low. Point it at your own server's address instead.

The rest of this page writes `mcpulse` for `java -jar mcpulse.jar`. A shell alias does the same:

```sh
alias mcpulse='java -jar /path/to/mcpulse.jar'
```

With Docker, once an image is published for a release:

```sh
docker run --rm ghcr.io/ryanputraa/mcpulse status play.example.net
```

## Checking a server: `mcpulse status`

```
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
```

`ADDRESS` is what a player would type: `play.example.net`, `10.0.0.5:25566`, or an IPv6 address
in brackets such as `[2001:db8::1]:25565`. Prefix `bedrock://` for Bedrock Edition (UDP 19132 by
default). `--timeout` takes plain seconds or a unit: `5`, `2.5s`, `500ms`.

```sh
mcpulse status play.example.net                 # Java Edition, follows SRV records
mcpulse status 10.0.0.5:25566 --json            # machine-readable
mcpulse status bedrock://play.example.net       # Bedrock Edition
mcpulse status play.example.net --query=25575   # query on its own port
mcpulse status play.example.net --favicon icon.png
```

Bedrock and old Java servers print what they report:

```console
$ mcpulse status bedrock://127.0.0.1
127.0.0.1:19132 (Bedrock Edition)
  Version   1.21.50 (protocol 766)
  Players   7 / 30
  MOTD      Pocket Survival
  World     Bedrock level
  Mode      Survival
  Latency   3.8 ms

$ mcpulse status 127.0.0.1:25566
127.0.0.1:25566 (Java Edition, legacy ping)
  Version   1.6.4 (protocol 74)
  Players   3 / 20
  MOTD      A Legacy Server
  Latency   1.4 ms
```

Colour and formatting codes are removed from everything the server sends, and so are control
characters, so a hostile MOTD can't rewrite your terminal.

### JSON output

```console
$ mcpulse status 127.0.0.1 --query --json
{
  "address" : "127.0.0.1",
  "edition" : "java",
  "online" : true,
  "host" : "127.0.0.1:25565",
  "version" : {
    "name" : "Paper 1.21.4",
    "protocol" : 769
  },
  "players" : {
    "online" : 3,
    "max" : 40,
    "sample" : [ "Steve", "Alex", "Notch" ]
  },
  "motd" : "Survival, season 3\nWhitelist is open",
  "latencyMs" : 0.6,
  "favicon" : true,
  "legacy" : false,
  "query" : {
    "host" : "127.0.0.1:25565",
    "motd" : "Survival, season 3",
    "version" : "1.21.4",
    "software" : "Paper on 1.21.4-R0.1-SNAPSHOT",
    "map" : "world",
    "gameType" : "SMP",
    "players" : [ "Steve", "Alex", "Notch" ],
    "plugins" : [ "LuckPerms 5.4.141", "EssentialsX 2.21.0" ]
  }
}
```

`host` is where mcpulse actually connected, after SRV records. `favicon` says whether the server
sent an icon; save it with `--favicon`. Bedrock answers carry `levelName` and `gameMode` instead of
`favicon` and `legacy`. When query fails, `query` is replaced by a `queryError` string. A server
that doesn't answer still gets a JSON object, and exit status 2:

```console
$ mcpulse status 127.0.0.1:25599 --json
{
  "address" : "127.0.0.1:25599",
  "edition" : "java",
  "online" : false,
  "error" : "connection refused"
}
```

### Exit status

| Code | Meaning |
| --- | --- |
| 0 | The server answered |
| 1 | Usage mistake, such as an unknown option or a bad address |
| 2 | The server didn't answer in time, refused the connection or sent something unreadable |

So it drops into scripts and health checks:

```sh
mcpulse status localhost:25565 --timeout 3 || systemctl restart minecraft
```

Query needs `enable-query=true` in `server.properties` and the query port reachable over UDP. A
failed query is shown on a `Query` row and doesn't change the exit status.

## Running the exporter: `mcpulse serve`

```console
$ mcpulse serve --timeout 2s \
    --target survival=127.0.0.1?query \
    --target pe=bedrock://127.0.0.1 \
    --target old=127.0.0.1:25566 \
    --target down=127.0.0.1:25599
mcpulse 0.1.0 listening on http://0.0.0.0:9940/metrics, 4 targets, 2000 ms per probe
  survival         java    127.0.0.1 with query
  pe               bedrock 127.0.0.1
  old              java    127.0.0.1:25566
  down             java    127.0.0.1:25599
```

A target is `NAME=ADDRESS`. The name becomes the `target` label. Start the address with `java://`
or `bedrock://` to pick the edition (Java is the default), and end a Java target with `?query` or
`?query=PORT` to collect query metrics too.

```
Options:
  --listen [HOST]:PORT    Where to listen (default 0.0.0.0:9940)
  --timeout SECONDS       Time budget per probe (default 5); Prometheus' own scrape
                          timeout lowers it when that is shorter
  --allow-target PATTERN  Let /probe?target= take addresses that aren't configured
                          targets, if they match: a host name, *.domain, an IP or a
                          CIDR range. Repeat, or separate with commas.
  --allow-any-target      Let /probe?target= take any address. Anyone who can reach
                          the exporter can then make it send packets anywhere.
```

Every option can also come from the environment, which suits containers. Flags win over the
environment.

| Variable | Same as |
| --- | --- |
| `MCPULSE_TARGETS` | `--target`, several separated by commas or spaces |
| `MCPULSE_LISTEN` | `--listen` |
| `MCPULSE_TIMEOUT` | `--timeout` |
| `MCPULSE_ALLOW_TARGETS` | `--allow-target`, comma-separated |
| `MCPULSE_ALLOW_ANY_TARGET` | `--allow-any-target` when set to `true` |

```sh
docker run -d -p 9940:9940 \
  -e MCPULSE_TARGETS="survival=play.example.net pe=bedrock://play.example.net" \
  ghcr.io/ryanputraa/mcpulse serve
```

### Endpoints

| Path | Returns |
| --- | --- |
| `/metrics` | Every configured target, probed in parallel |
| `/probe?target=NAME` | One configured target |
| `/probe?target=ADDRESS` | Any address, only if `--allow-target` or `--allow-any-target` permits it |
| `/` | A page listing the targets |

Each scrape probes the targets in parallel on virtual threads, so one dead server costs the scrape
one timeout, not one per server. Prometheus sends its scrape timeout with every request
(`X-Prometheus-Scrape-Timeout-Seconds`), and mcpulse fits each probe into it, with half a second to
spare, when it is shorter than `--timeout`. A slow server then shows up as `minecraft_up 0` instead
of a failed scrape with no data at all.

Unknown names get a 404, addresses outside the allowlist a 403, and malformed targets a 400.

### Metrics

| Metric | Labels | Meaning |
| --- | --- | --- |
| `minecraft_up` | `target`, `edition` | 1 if the server answered the status ping, 0 if not |
| `minecraft_probe_duration_seconds` | `target` | Time taken by the whole probe, query included |
| `minecraft_players_online` | `target` | Players online |
| `minecraft_players_max` | `target` | Player slots |
| `minecraft_latency_seconds` | `target` | Round trip of the ping packet |
| `minecraft_protocol_version` | `target` | Protocol number the server reports |
| `minecraft_server_info` | `target`, `version`, `motd` | Always 1; carries version and MOTD for dashboards |
| `minecraft_query_up` | `target` | 1 if query answered, 0 if not (query targets only) |
| `minecraft_plugins` | `target`, `software` | Number of plugins query lists |
| `mcpulse_build_info` | `version` | Always 1; only on `/metrics` |

All are gauges. Player, latency, protocol and info metrics are left out while a server is down,
rather than reported as zero. Label values are cut at 200 characters. Part of the output from the
exporter above, which `promtool check metrics` accepts:

```
# HELP minecraft_up 1 if the server answered the status ping, 0 if not.
# TYPE minecraft_up gauge
minecraft_up{target="survival",edition="java"} 1
minecraft_up{target="pe",edition="bedrock"} 1
minecraft_up{target="old",edition="java"} 1
minecraft_up{target="down",edition="java"} 0
...
# HELP minecraft_server_info Version and MOTD as labels; always 1.
# TYPE minecraft_server_info gauge
minecraft_server_info{target="survival",version="Paper 1.21.4",motd="Survival, season 3\nWhitelist is open"} 1
minecraft_server_info{target="pe",version="1.21.50",motd="Pocket Survival"} 1
minecraft_server_info{target="old",version="1.6.4",motd="A Legacy Server"} 1
# HELP minecraft_query_up 1 if the UDP query answered, 0 if not.
# TYPE minecraft_query_up gauge
minecraft_query_up{target="survival"} 1
# HELP minecraft_plugins Plugins the server lists through query.
# TYPE minecraft_plugins gauge
minecraft_plugins{target="survival",software="Paper on 1.21.4-R0.1-SNAPSHOT"} 2
```

## Prometheus

The simplest setup scrapes `/metrics`, which probes every configured target at once
([`examples/prometheus.yml`](examples/prometheus.yml)):

```yaml
scrape_configs:
  - job_name: minecraft
    scrape_interval: 30s
    static_configs:
      - targets: ["mcpulse:9940"]
```

To give each server its own scrape, interval and `up` series, scrape `/probe` the way you would the
blackbox exporter ([`examples/prometheus-probe.yml`](examples/prometheus-probe.yml)). The targets
are names given to mcpulse with `--target`:

```yaml
scrape_configs:
  - job_name: minecraft-probe
    metrics_path: /probe
    scrape_interval: 30s
    scrape_timeout: 10s
    static_configs:
      - targets: [survival, lobby, pe]
    relabel_configs:
      - source_labels: [__address__]
        target_label: __param_target
      - source_labels: [__param_target]
        target_label: instance
      - target_label: __address__
        replacement: mcpulse:9940
```

Use one style or the other, not both, or every server is probed twice.

### Alerts

[`examples/alerts.yml`](examples/alerts.yml) has five starter rules, and
[`examples/alerts.test.yml`](examples/alerts.test.yml) tests them with `promtool test rules`:

| Alert | Fires when |
| --- | --- |
| `MinecraftServerDown` | A server hasn't answered for 2 minutes |
| `MinecraftServerFull` | Over 95% of slots are taken for 10 minutes (servers with 0 slots are skipped) |
| `MinecraftSlowPing` | Ping latency stays over 250 ms for 5 minutes |
| `MinecraftQueryDown` | The server is up but query hasn't answered for 5 minutes |
| `MinecraftExporterDown` | Prometheus can't scrape mcpulse itself |

```sh
promtool check config examples/prometheus.yml
promtool test rules examples/alerts.test.yml
```

### Grafana

[`examples/docker-compose.yml`](examples/docker-compose.yml) runs mcpulse, Prometheus (with the
alert rules loaded) and Grafana, with a Prometheus data source and a dashboard already provisioned.
Put your own servers in `MCPULSE_TARGETS`, then:

```sh
cd examples
docker compose up --build
```

Grafana is on <http://localhost:3000> (log in as `admin` / `admin` the first time), with the
"Minecraft servers" dashboard in the Minecraft folder: status, players, latency, slots used, probe
duration and a table of versions and MOTDs. Prometheus is on <http://localhost:9090>.

Some queries for panels of your own:

```promql
sum by (target) (minecraft_players_online)                  # players per server
avg_over_time(minecraft_up[1d])                             # share of the last day spent up
max_over_time(minecraft_latency_seconds[15m]) * 1000        # worst ping in ms
minecraft_players_online / (minecraft_players_max > 0)      # how full each server is
```

## Security: what `/probe` can reach

An exporter that pings any address it is handed lets anyone who can reach it scan other networks
and send packets from your host. So by default `/probe` only probes the targets you configured,
and any other `target=` gets a 404.

To probe addresses that aren't configured, list what is allowed:

```sh
mcpulse serve --allow-target '*.example.net' --allow-target 10.0.0.0/8,2001:db8::/32
```

- An IP address or CIDR range is checked against the address mcpulse actually connects to. The
  name is resolved once and that exact address is used, so a DNS answer can't change between the
  check and the connection.
- A host name is checked against the host mcpulse connects to after following SRV records, so an
  allowed name can't send the probe somewhere else through SRV. A name pattern trusts that name's
  DNS, though: whatever address `play.example.net` resolves to is allowed. Use CIDR ranges when you
  need to limit addresses.
- `*.example.net` matches `a.example.net` and `a.b.example.net`, but not `example.net` itself.
- Requests outside the list get a 403 before mcpulse contacts the server (it may still look the
  name up in DNS to decide).

`--allow-any-target` turns all of this off. Use it only where everything that can reach the
exporter is trusted. The exporter has no authentication or TLS of its own; if it has to be reachable
from outside, put it behind a reverse proxy that adds them, or bind it to a private address with
`--listen`.

## FAQ and limitations

**Why does the latency differ from what the game shows?** mcpulse times the ping/pong packet pair
that follows the status answer, as the multiplayer screen does, so it measures the network and the
server's network thread, not the game tick. If a server skips the pong, the status round trip is
used instead.

**My server shows as up but `minecraft_query_up` is 0.** Query is off by default. Set
`enable-query=true` (and `query.port` if you want another port) in `server.properties` and let UDP
through to that port.

**It reports a proxy, not my backend.** Proxies such as Velocity, BungeeCord and Geyser answer
pings themselves unless they are set to pass them through, so mcpulse sees what players see.

**Does it work with IPv6?** Addresses can be IPv6, in brackets: `[2001:db8::1]:25565`, or
`bedrock://[2001:db8::1]`. The tests cover parsing them and the allowlist's IPv6 ranges, but not a
live IPv6 connection.

Known limitations:

- Resolving a host name to an address uses the system resolver, which the probe's time budget can't
  interrupt. SRV lookups are bounded by it.
- A modern server that closes the connection without answering is tried once more with the legacy
  ping before it is reported down. The error message then comes from the modern attempt.
- The MOTD is a label on `minecraft_server_info`, so a server that changes its MOTD often creates
  many short series.
- Servers that hide their player list send an empty or made-up sample; mcpulse prints what it gets.
  Query reports the real list.
- The tests talk to fake servers that follow the protocol documentation. mcpulse has not been run
  against every server implementation; please open an issue with the server software and version
  if one misbehaves.

## How it works

| Protocol | Transport | Packets |
| --- | --- | --- |
| Java status | TCP | Handshake (protocol -1, next state 1), status request, then a ping/pong for latency |
| Java legacy | TCP | `FE 01 FA` with `MC\|PingHost`, answered by a `FF` kick packet |
| Bedrock | UDP | RakNet unconnected ping `0x01`, pong `0x1c` with the `MCPE;...` server ID |
| Query | UDP | Handshake `0x09` for a challenge token, then full stat `0x00` |

The Java handshake carries the host name the player would type, not the SRV target, because
proxies route on it. Every check runs against one deadline covering the SRV lookup, connecting and
every read, so a server that trickles bytes can't hold a probe open. Packets are size-checked before
anything is allocated, so a hostile server can't make mcpulse run out of memory. UDP requests are
sent twice before giving up, since one lost packet shouldn't mark a server down.

## Development

You need JDK 21. The Gradle wrapper fetches everything else.

```sh
./gradlew build                 # compile, test, check coverage, build build/libs/mcpulse.jar
java -jar build/libs/mcpulse.jar --help
docker build -t mcpulse .
```

The tests run each protocol against small fake servers in the test sources (a TCP status server
and a UDP responder), so they need no network and no real Minecraft server. Compiler warnings fail
the build, and so does line or branch coverage under the floor set in `build.gradle.kts`; the
coverage report is in `build/reports/jacoco/test/html`.

Releases are cut by pushing a tag such as `v0.1.0` that matches `version` in `build.gradle.kts`. The
release workflow builds the jar, attaches it with checksums to a GitHub release using the notes
from [`CHANGELOG.md`](CHANGELOG.md), and pushes a multi-arch image to `ghcr.io/ryanputraa/mcpulse`.

## License

[MIT](LICENSE)
