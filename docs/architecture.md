# Architecture

SDLC phase: **Design**. Requirements: [requirements.md](requirements.md). Decisions: [adr/](adr/).

```
 BEOK W506 (Wi-Fi, battery) ◄──LAN (tinytuya)──┐         SmartLife (cloud, unchanged)
                                               │
                     ┌─────────────── Raspberry Pi: riri-server (one Python process) ───────────────┐
                     │ DeviceAdapter (simulator | tuya)                                              │
                     │ Poller ──► Recorder ──► SQLite (samples, heating intervals, events, config)   │
                     │ ScheduleEngine (profiles, overrides, control strategy, fallback writer)       │
                     │ SmartStart (warm-up model, Open-Meteo)   Presence (geofence API, Wi-Fi ping)  │
                     │ GraphQL API (Strawberry on FastAPI, bearer token)                             │
                     └──────────────────────────────────────▲───────────────────────────────────────┘
                                                            │ HTTP (LAN or WireGuard VPN)
                                              Android app (Kotlin, Compose, Apollo)
```

## Server layout (`server/`)
```
server/
  pyproject.toml            # uv project, package "riri", python 3.12
  .env.example
  schema.graphql            # exported SDL, must match docs/specs/api.graphql
  src/riri/
    config.py               # pydantic-settings Settings (env/.env)
    clock.py                # Clock protocol, SystemClock, FakeClock (tests)
    models.py               # shared dataclasses / enums
    device/base.py          # DeviceAdapter protocol
    device/simulator.py     # simulated W506 + room thermal model
    device/tuya.py          # tinytuya adapter with DP map
    storage.py              # SQLite repository (sqlite3, WAL)
    recorder.py             # turns polled statuses into samples/intervals/events
    stats.py                # heating hours aggregation, temp history downsampling
    schedule/model.py       # Profile, Slot, Override, target resolution
    schedule/fallback.py    # compression to native program
    schedule/engine.py      # control loop: target, overrides, external changes, strategy
    smartstart.py           # warm-up learning + pre-heat planning
    weather.py              # Open-Meteo client with cache
    presence.py             # members, geofence events, Wi-Fi ping
    service.py              # wires everything, async background loop (tick every 30 s)
    api/schema.py           # Strawberry schema
    api/app.py              # FastAPI app, auth, /health, /graphql
    __main__.py             # `python -m riri` -> uvicorn
    export_schema.py        # writes schema.graphql
  tests/                    # pytest, FakeClock, simulator-backed
  deploy/riri.service       # systemd unit
```

### Core concepts
- **Clock** injected everywhere (`now() -> datetime` tz-aware, local timezone from config `TZ`, default `Europe/Rome`).
- **DeviceStatus**: `current_temp: float`, `setpoint: float`, `heating: bool`, `power: bool`, `mode: DeviceMode(MANUAL|PROGRAM|OFF)`, `child_lock: bool`, `battery_low: bool`, `read_at: datetime`.
- **DeviceAdapter** (sync methods, called through `asyncio.to_thread`): `read_status()`, `set_setpoint(t)`, `set_mode(mode)`, `set_power(on)`, `set_child_lock(on)`, `write_native_program(NativeProgram)`, `read_native_program()`. Raises `DeviceUnavailable` on timeout.
- **Profile**: `id`, `name`, `days: dict[int(0=Mon..6), list[Slot(start: time, temp: float)]]`, `smart_start: bool`. Target at time *t* = last slot with start ≤ t on that day, else last slot of the previous non-empty day (wrapping).
- **Override**: `temp`, `until: datetime | None` (None = next slot boundary resolved at creation and stored as concrete datetime), `source: app|external|presence|smart_start`. Only one active; a newer one replaces it. Presence/away override persists until presence returns.
- **Control strategy** (ADR-0003): `program_hold` or `manual`.
- **Engine tick** (every 30 s): resolve desired target = override ?? smart-start pre-heat ?? schedule; compare with last known device setpoint; if different and the last command for this target was not already sent, send `set_setpoint`. Commands are deduplicated (NFR-002).
- **External change detection**: a polled setpoint ≠ last commanded setpoint (beyond 0.25 °C) and no command pending → external override until next slot. External mode OFF → engine suspended (`control_suspended=true`) until `resumeControl`.
- **Recorder**: on each poll stores a sample (downsampled storage: always on change, else at most every 10 min); heating transitions open/close an interval row; on startup an open interval older than 3 × poll interval is closed at its last sample time.
- **Fallback** (ADR-0004): greedy merge of adjacent slots with minimal degree·hour cost until ≤ N slots per day; for day groups (`7`, `5+2`, `5+1+1`) the group's first day is used as its representative and the preview reports which days differ from it. Written when active profile changes, and once at startup.

### SmartStart (ADR-0005)
- Observation: a heating run that starts with indoor T0 and reaches setpoint S; rate = (S−T0)/hours, delta = T0 − outdoor. Only runs ≥ 0.5 °C rise and ≤ 4 h are kept.
- Model: least squares `rate = a + b·delta` (b expected ≤ 0); with < 8 observations use the mean rate (b=0). Needs ≥ 3 observations.
- Planning: for the next slot (within 4 h) whose temp > current target and profile.smart_start, lead = (slot.temp − indoor)/rate, capped at `SMART_START_MAX_MINUTES`; at now ≥ slot.start − lead, issue override `source=smart_start` with temp = slot.temp until slot.start.

### Presence
- Members from config `PRESENCE_MEMBERS` (comma list) and optional `PRESENCE_PING_<NAME>=ip`.
- State per member stored in SQLite. Geofence mutation `reportPresence(member, event: ENTER|EXIT|APPROACH)`.
- Everyone away → `presence` override with away temp (no `until`). Anyone home/approach → clear presence override; on APPROACH smart start may plan immediately for the current slot temp.

## API
Contract: [specs/api.graphql](specs/api.graphql) (source of truth for server and app).
Endpoint: `POST /graphql` with header `Authorization: Bearer <API_TOKEN>`; `GET /health` open.

## Android layout (`android/`)
- Single module `app`, package `it.riri.thermostat`, Kotlin, Compose Material 3, minSdk 33, target/compile latest installed (37 or 36).
- Apollo Kotlin 4 with `schema.graphqls` copied from `docs/specs/api.graphql`; operations in `app/src/main/graphql/`.
- Architecture: MVVM — `data/` (ApolloClient factory with auth interceptor, repositories), `ui/` (screens + ViewModels with StateFlow), `geofence/` (GeofencingClient + BroadcastReceiver + WorkManager to report presence), settings in DataStore.
- Charts drawn with Compose Canvas (no chart library).
- Build with existing Gradle 9.9.1 / JDK 25 (ADR-0006).
