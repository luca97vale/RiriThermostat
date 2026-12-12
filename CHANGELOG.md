# Changelog

## [Unreleased]

### Fixed
- Server: empty optional values in `.env` (e.g. `LATITUDE=`, `TUYA_IP=`, `TUYA_DP_MAP=`) are treated as unset,
  so `.env.example` can be copied verbatim.

### Changed
- Android app renamed to "RiriThermostat".

## [0.1.0] - 2026-12-12
First complete version, developed against the simulated W506 (real-device integration pending).

### Added
- Server (`server/`, Python 3.12/uv): W506 simulator, tinytuya adapter with configurable DP map, SQLite history,
  heating intervals and hours per day/week/month (DST-safe), flexible weekly schedule with profiles,
  temporary overrides and external-change detection, `program_hold`/`manual` control strategies,
  native fallback program compression, smart start (learned warm-up rate, Open-Meteo outdoor temp),
  presence (geofence events + Wi-Fi ping, away temperature), GraphQL API with bearer token,
  systemd unit and Raspberry Pi setup guide. 148 tests, contract test against `docs/specs/api.graphql`.
- Android app (`android/`, Kotlin + Compose, minSdk 33, builds on JDK 25): Casa, Programma (week/day editor,
  copy day, fallback preview), Statistiche (hours bar chart, temperature chart), Impostazioni (server,
  presence, smart start), geofencing with background location and WorkManager reporting. 88 unit tests.
- Docs: requirements, architecture, ADR 0001–0007, specs, plan.

### Known limitations
- Not yet tested with the real BEOK W506: local key, DP numbers, native-program encoding and
  battery/LAN reachability are to be verified (REQ-012 AC2).
- Android UI verified by compilation and unit tests only; no emulator/device run yet.
