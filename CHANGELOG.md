# Changelog

All notable changes to this project are written down here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- The exporter answers an unexpected error in a request handler with a 500, as
  intended, instead of dropping the connection.

## [0.1.0] - 2026-12-16

First release.

### Added

- `mcpulse status` checks one server from the command line, with readable or
  `--json` output and exit codes for scripts (0 up, 1 usage error, 2 down).
- Java Edition status ping (1.7 and later) with SRV lookup, MOTD chat
  components turned into plain text, player sample, favicon (`--favicon` saves
  it as a PNG) and round-trip latency.
- Fallback to the legacy ping (1.4 to 1.6 format, Beta replies understood) for
  servers older than 1.7.
- Bedrock Edition status over RakNet unconnected ping.
- GameSpy4 UDP query (`enable-query=true`) for software, map, plugins and the
  full player list, on the game port or a separate one.
- `mcpulse serve`, a Prometheus exporter: `/metrics` probes every configured
  server in parallel, `/probe?target=NAME` probes one, blackbox-exporter style.
- `--allow-target` lets `/probe` take addresses as well as configured names,
  limited to listed host names, `*.domain` patterns, IP addresses and CIDR
  ranges. `--allow-any-target` lifts the limit. Without either, `/probe` only
  probes configured targets.
- Probes fit inside the scrape timeout Prometheus sends, so a slow server shows
  up as `minecraft_up 0` instead of a failed scrape.
- Configuration through flags or `MCPULSE_*` environment variables.
- Example Prometheus configs, alerting rules with promtool unit tests, and a
  Docker Compose file with a provisioned Grafana dashboard.
- A runnable jar (`java -jar mcpulse.jar`) and a container image.

[Unreleased]: https://github.com/ryanputraa/mcpulse/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/ryanputraa/mcpulse/releases/tag/v0.1.0
