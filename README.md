# mcpulse

A Minecraft server status checker and Prometheus exporter in one small Java 21 jar.

- **Java Edition** status over the Server List Ping protocol, with real ping latency and SRV records
- **Bedrock Edition** status over RakNet's unconnected ping
- **Query** (GameSpy4) for the full player list, the server software and its plugins
- **Exporter** that serves `/metrics` for every server you list, or `/probe?target=` for one at a time
- No dependencies to run beyond a JRE; the only library is Jackson

```
$ mcpulse status play.example.net --query
play.example.net:25565 (Java Edition)
  Version   Paper 1.21.4 (protocol 769)
  Players   3 / 40: Steve, Alex, Notch
  MOTD      Survival, season 3
  Latency   38.2 ms
  Software  Paper on 1.21.4-R0.1-SNAPSHOT
  Plugins   2: LuckPerms 5.4.141, EssentialsX 2.21.0
```

## Install

```sh
./gradlew shadowJar
java -jar build/libs/mcpulse.jar --help
```

Or with Docker:

```sh
docker build -t mcpulse .
docker run --rm mcpulse status play.example.net
```

## Checking a server

```sh
mcpulse status play.example.net                 # Java Edition, follows _minecraft._tcp SRV records
mcpulse status 10.0.0.5:25566 --json            # machine-readable
mcpulse status bedrock://play.example.net       # Bedrock Edition on UDP 19132
mcpulse status play.example.net --query=25575   # also read players and plugins over query
mcpulse status play.example.net --timeout 2
```

`status` exits 0 when the server answered, 2 when it didn't and 1 on a usage mistake, so it drops
straight into shell scripts and health checks:

```sh
mcpulse status localhost:25565 --timeout 3 || systemctl restart minecraft
```

Query needs `enable-query=true` in `server.properties` and the query port reachable over UDP. When
query fails, the status line still prints, with the reason on a `Query` row.

## Running the exporter

```sh
mcpulse serve \
  --target survival=play.example.net \
  --target lobby=java://10.0.0.5:25566?query \
  --target pe=bedrock://play.example.net:19132
```

It listens on `0.0.0.0:9940` (change it with `--listen`). Each scrape of `/metrics` pings every
target in parallel on virtual threads, so one dead server costs the scrape one timeout, not one per
server.

| Path | What it returns |
| --- | --- |
| `/metrics` | Every target |
| `/probe?target=NAME` | One target, for blackbox-style scrape configs |
| `/` | A list of targets with links |

`/probe` only answers for the names given with `--target`. Start with `--allow-any-target` if you want
it to ping any address it's given, and only do that on a private network, since it lets anyone who
can reach the exporter make it send packets.

A target is `NAME=ADDRESS`. Add `java://` or `bedrock://` to pick the edition (Java is the default)
and `?query` or `?query=PORT` on a Java target to collect query metrics too.

### Metrics

| Metric | Labels | Meaning |
| --- | --- | --- |
| `minecraft_up` | target, edition | 1 if the server answered the status ping |
| `minecraft_probe_duration_seconds` | target | Time taken by the whole probe |
| `minecraft_players_online` | target | Players online |
| `minecraft_players_max` | target | Player slots |
| `minecraft_latency_seconds` | target | Round trip of the ping packet |
| `minecraft_protocol_version` | target | Protocol number the server reports |
| `minecraft_server_info` | target, version, motd | Always 1, for showing version and MOTD in dashboards |
| `minecraft_query_up` | target | 1 if query answered (query targets only) |
| `minecraft_plugins` | target, software | Plugin count from query |
| `mcpulse_build_info` | version | Always 1 |

### Prometheus

[`examples/prometheus.yml`](examples/prometheus.yml) has both styles of scrape config, and
[`examples/alerts.yml`](examples/alerts.yml) has three starter alerts: a server down for two minutes,
a server over 95% full, and slow pings. [`examples/docker-compose.yml`](examples/docker-compose.yml)
runs the exporter next to Prometheus with both files mounted.

A few useful queries for a Grafana panel:

```promql
sum by (target) (minecraft_players_online)            # players per server
avg_over_time(minecraft_up[1d])                       # uptime over the last day
max_over_time(minecraft_latency_seconds[15m]) * 1000  # worst ping in ms
```

## How it works

| Edition | Transport | Packets |
| --- | --- | --- |
| Java status | TCP | Handshake (protocol -1, next state 1), status request, then a ping/pong for latency |
| Bedrock | UDP | RakNet unconnected ping `0x01`, pong `0x1c` with the `MCPE;...` server ID |
| Query | UDP | Handshake `0x09` for a challenge token, then full stat `0x00` with four zero bytes |

The Java ping sends the hostname the player would type, not the SRV target, because proxies like
Velocity and BungeeCord route on it. Bedrock pings are sent twice before giving up, since a single
lost UDP packet shouldn't mark a server down.

## Development

```sh
./gradlew test
```

The tests run each protocol against small fake servers in the test sources (a TCP status server
and a UDP responder), so they need no network and no real Minecraft server.

## License

MIT
