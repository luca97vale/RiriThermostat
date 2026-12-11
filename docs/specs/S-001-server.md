# S-001 riri-server

SDLC: Design + Plan. Covers REQ-001…009, REQ-011, REQ-012, NFR-001…005.
Read first: [../requirements.md](../requirements.md), [../architecture.md](../architecture.md), ADRs 0001–0005, 0007, contract [api.graphql](api.graphql).

## Tooling
- `server/` is a **uv** project (`uv init --package`), Python 3.12, src layout, package `riri`.
- Runtime deps: `fastapi`, `uvicorn[standard]`, `strawberry-graphql[fastapi]`, `pydantic-settings`, `httpx`, `tinytuya`.
- Dev deps: `pytest`, `pytest-asyncio`, `ruff`.
- Commands: `uv run pytest`, `uv run ruff check .`, `uv run python -m riri`, `uv run python -m riri.export_schema`.
- No global installs. Use `uv` already on PATH.

## Configuration (`riri.config.Settings`, env prefix none, `.env` file)
| var | default | meaning |
|---|---|---|
| `DEVICE` | `simulator` | `simulator` or `tuya` |
| `SIM_SPEED` | `1.0` | simulator time acceleration factor (only affects the simulator's thermal model integration) |
| `SIM_OUTDOOR_TEMP` | `8.0` | simulator outdoor temperature |
| `TUYA_DEVICE_ID`, `TUYA_IP`, `TUYA_LOCAL_KEY`, `TUYA_VERSION` (`3.4`) | – | real device |
| `TUYA_DP_MAP` | JSON default below | DP numbers + scale |
| `CONTROL_STRATEGY` | `program_hold` | or `manual` |
| `NATIVE_SLOTS_PER_DAY` | `6` | fallback size |
| `NATIVE_DAY_GROUPING` | `7` | `7`, `5+2`, `5+1+1` |
| `POLL_INTERVAL_SECONDS` | `120` | |
| `TICK_SECONDS` | `30` | engine tick |
| `DB_PATH` | `./riri.sqlite3` | |
| `API_TOKEN` | required (no default; startup fails if empty) | bearer token |
| `HOST`/`PORT` | `0.0.0.0` / `8080` | |
| `TZ` | `Europe/Rome` | |
| `LATITUDE`/`LONGITUDE` | unset | Open-Meteo; rounded to 2 decimals before use |
| `SMART_START_ENABLED` | `true` | |
| `SMART_START_MAX_MINUTES` | `120` | |
| `PRESENCE_ENABLED` | `false` | |
| `PRESENCE_MEMBERS` | `""` | comma list |
| `PRESENCE_PING` | `""` | `name=ip,name=ip` |
| `AWAY_TEMP` | `17.0` | |
| `EXIT_RADIUS_M`/`ENTER_RADIUS_M` | `5000`/`1000` | reported to app |

Default `TUYA_DP_MAP` (to be verified on the real device):
`{"power":1,"setpoint":2,"current_temp":3,"mode":4,"child_lock":6,"heating":102,"battery_low":104,"program":105,"temp_scale":10,"mode_values":{"manual":"manual","program":"program"}}`.
Settings changed through `updateSettings` are persisted in SQLite (table `settings_kv`) and override env defaults.

## Tasks (each one is a Develop brief for a Sonnet subagent; tests in the same task)

### T1 Foundation
`config.py`, `clock.py` (Clock protocol with `now()`; `SystemClock(tz)`; `FakeClock(start)` with `advance(timedelta)`), `models.py` (DeviceStatus, DeviceMode, NativeProgram = 7 × list[Slot], Slot, Override, OverrideSource, Profile), `device/base.py` (Protocol + `DeviceUnavailable`), `storage.py`.
Storage (sqlite3, WAL, `check_same_thread=False`, one lock): tables `samples(at, current_temp, setpoint, heating, power, mode)`, `heating_intervals(id, start, end NULL)`, `events(at, kind, payload_json)`, `profiles(id TEXT PK, name, smart_start, days_json, active)`, `override(singleton row: temp, until, source, created_at)`, `presence(member PK, state, updated_at, source)`, `warmup_observations(at, start_temp, target, outdoor, rate)`, `settings_kv(key PK, value)`, `meta(key PK, value)` (e.g. fallback_written_at, last_commanded_setpoint). Datetimes stored as ISO strings with offset.
On first start seed a profile "Normale": weekdays 06:30 21, 08:30 18, 17:30 21, 22:30 17; weekend 08:00 21, 23:00 17. Active.
Tests: storage CRUD round-trips, seed profile.

### T2 Simulator
`device/simulator.py` `SimulatedW506(clock, outdoor, speed)`: state = room temp (start 18.0), setpoint, power, mode, child_lock, battery_low=False, native program, hold flag.
Thermal model integrated lazily on each call from last update time: heating → +1.5 °C/h·speed scaled by (1 − (T−outdoor)/40); not heating → exponential decay toward outdoor with k=0.08/h·speed. Thermostat logic: heating = power and T < effective_setpoint − 0.25 (start) / stop when T ≥ effective_setpoint + 0.25 (hysteresis 0.5).
Program mode: effective setpoint = native program target at now unless a hold is active; `set_setpoint` in PROGRAM mode sets a hold that ends at the next native period boundary. MANUAL: setpoint as set. OFF/power false: no heating.
Simulate integration in steps ≤ 1 simulated minute for accuracy. Optional `fail_next(n)` to raise `DeviceUnavailable` (for tests).
Tests: warms up when setpoint above temp, hysteresis, hold expires at native boundary, OFF never heats, failures raise.

### T3 Tuya adapter
`device/tuya.py` using `tinytuya.Device(dev_id, address, local_key, version)`; reads `status()['dps']`, maps via DP map (temp scale divide), writes with `set_value(dp, value)`. Native program read/write: keep as `NotImplementedError`-free stub that logs a warning and stores nothing when DP `program` encoding is unknown (`write_native_program` returns False). Timeouts → `DeviceUnavailable`. Tests with a fake tinytuya device object injected (no network).

### T4 Recorder + stats
`recorder.py`: `record(status)` — insert sample when any of (heating, setpoint, mode, power) changed or temp changed ≥ 0.1 or ≥ 10 min since last sample; open/close heating intervals on transitions; `recover_on_start(now, poll_interval)`.
`stats.py`: `heating_buckets(from_date, to_date, group_by, now)`; split intervals on local-day boundaries (DST-safe via zoneinfo); open interval counted to now; WEEK buckets keyed by Monday, MONTH by first day; include zero buckets for every period in range. `today(now)`. `temperature_history(from, to)` downsampled to ≤ 500 points (bucket average for temps, any-heating for flag).
Tests: interval across midnight, open interval, week/month grouping, zero buckets, DST day (Europe/Rome 2026-03-29), downsampling bound.

### T5 Schedule model + fallback
`schedule/model.py`: validation (≥1 slot per day, start multiple of 5 min, unique starts, 5–35 °C, 0.5 step); `target_at(profile, dt)`; `next_boundary(profile, dt) -> (datetime, temp)`; `copy_day`.
`schedule/fallback.py`: `compress(profile, slots_per_day, grouping) -> FallbackPreview data` per ADR-0004, with `max_error_degrees` per day.
Tests: wraparound to previous day, next boundary across week end, compression keeps ≤ N, exact when already ≤ N, error metric, grouping.

### T6 Engine
`schedule/engine.py` `ScheduleEngine(storage, device_gateway, clock, settings, smart_start=None)`:
- `desired()` → (temp, source) order: suspended → None; override (if not expired) → override; smart-start plan → smart_start; else schedule.
- `tick(last_status)`: drop expired override; if suspended do nothing; if desired temp differs from `last_commanded_setpoint` or from device setpoint (and device setpoint differs from desired by > 0.25), command `set_setpoint` (dedup: never resend the same value within the same slot unless the device shows a different value after the next poll — this handles holds expiring in program_hold).
- External change detection on poll: device setpoint differs from last commanded by > 0.25 and the last command is older than one poll interval → override source EXTERNAL until next boundary; record event. Mode OFF/power off externally → `suspended=True`; `resume_control()` clears it.
- Strategy `program_hold`: on start ensure device mode PROGRAM; `manual`: on start set MANUAL, `shutdown()` sets PROGRAM.
- Fallback: on start and whenever the active profile changes → compress and `write_native_program`; store `fallback_written_at` only if the write returned True.
- API helpers: `set_override(temp, until_next_slot|minutes|until, source)`, `clear_override()`, `control_state()`.
Tests (simulator + FakeClock): slot change commands device, override until next slot then schedule resumes, external change detection, suspension/resume, dedup (no command spam across ticks), program_hold re-apply after native boundary.

### T7 Smart start + weather
`weather.py`: `OpenMeteoClient(lat, lon, http)` → current outdoor temp from `https://api.open-meteo.com/v1/forecast?latitude=..&longitude=..&current=temperature_2m`, cache 30 min, returns None on error/no coordinates.
`smartstart.py`: observation capture from heating intervals + samples (run start temp, reached target, duration, outdoor at start); model fit per ADR-0005; `plan(now, profile, indoor, outdoor) -> (start_at, target, slot_at) | None`; `info()` for the API.
Tests: fit with synthetic data, inactive < 3, cap at max minutes, plan only for rising slots within 4 h, profile flag respected; weather client with `httpx.MockTransport`.

### T8 Presence
`presence.py`: members from settings; `report(member, event)`; optional async ping loop (`ping -c 1 -W 1` on Linux, `ping -n 1 -w 1000` on Windows, via asyncio subprocess, every 60 s, with 3 consecutive misses before AWAY); `all_away()`; engine integration: all away → override PRESENCE with away temp (until None); first member home/approach → clear PRESENCE override (only if current override source is PRESENCE). Disabled → no effect.
Tests: transitions, all-away override, return clears, disabled, unknown member error.

### T9 API + service
`api/schema.py` implementing the contract exactly (camelCase auto-conversion; enums match); resolvers call `service`.
`api/app.py`: FastAPI, `/health` → `{"status":"ok"}`, GraphQL at `/graphql` behind bearer-token dependency (401 without/invalid token; constant-time compare).
`service.py`: builds components from settings, background asyncio task: poll every `POLL_INTERVAL_SECONDS` (device calls via `asyncio.to_thread`, `DeviceUnavailable` → mark offline, keep going), engine tick every `TICK_SECONDS`, smart-start observation update, presence ping loop; startup/shutdown via FastAPI lifespan.
`__main__.py` runs uvicorn; `export_schema.py` writes `server/schema.graphql`.
`deploy/riri.service` systemd unit (User=riri, WorkingDirectory=/opt/riri/server, `uv run python -m riri`, Restart=always).
`.env.example` with all vars (no secrets) and `README.md` in `server/` (setup on Pi, WireGuard note).
Tests: auth 401/200, health, a query/mutation round-trip via `TestClient` with simulator + FakeClock, **schema contract test**: exported SDL equals `docs/specs/api.graphql` semantically (compare with `graphql-core` `build_schema` + `print_schema` of both after lexicographic sort; differences fail the test).

## Done criteria
- All tasks implemented, `uv run pytest` green, `uv run ruff check .` clean.
- Acceptance criteria of the covered REQs ticked in the checklist below by the reviewer.

## Acceptance checklist (reviewer)
- [x] REQ-001 AC1–2  - [x] REQ-002 AC1–2  - [x] REQ-003 AC1–4  - [x] REQ-004 AC1–4
- [x] REQ-005 AC1–2  - [x] REQ-006 AC1–4  - [x] REQ-007 AC1–5  - [x] REQ-008 AC1, AC3–5 (AC2 app)
- [x] REQ-009 AC1    - [x] REQ-011 AC1–2  - [x] REQ-012 AC1 (AC2 deferred)
