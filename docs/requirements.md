# RiriThermostat — Requirements

SDLC phase: **Define**. Each requirement has an ID, a statement and acceptance criteria (AC).
Device: BEOK BOT-W506-WIFI (Tuya, gas boiler dry contact, AAA batteries). SmartLife stays usable in parallel.

## Functional requirements

### REQ-001 Device status
The system shows current room temperature, setpoint, whether the boiler is heating, mode, child lock and battery-low flag.
- AC1: status is refreshed by a poller at a configurable interval (default 120 s, battery friendly).
- AC2: the API returns the last known status with its timestamp and an `online` flag (false if the last successful poll is older than 3 × interval).

### REQ-002 Manual control
The user can change the setpoint (0.5 °C steps, 5–35 °C), switch the thermostat on/off and toggle child lock.
- AC1: a setpoint change from the app creates a **temporary override**: until the next schedule slot (default), for N minutes, or until a given time.
- AC2: overrides can be cancelled; the schedule then applies immediately.

### REQ-003 Flexible weekly schedule
- AC1: each weekday has any number of slots (≥1); a slot = start time (HH:MM, 5-minute granularity) + target temperature; it lasts until the next slot (wrapping across days).
- AC2: multiple named profiles (e.g. "Normale", "Smart working", "Vacanza"); exactly one active.
- AC3: copy a day onto other days.
- AC4: the server is the schedule master: at every slot boundary it writes the target setpoint to the device, according to the control strategy of REQ-004 AC4.

### REQ-004 Native fallback program
- AC1: whenever the active profile changes, the server compresses it into the device's native program format (configurable: slots per day, default 6; day grouping, default `7` independent days) and writes it.
- AC2: compression merges slots to minimise the temperature error (degree·hours) versus the full profile.
- AC3: the API exposes the compressed preview so the app can show what happens if the Pi is down.
- AC4: control strategy is configurable (`CONTROL_STRATEGY`):
  - `program_hold` (default, most robust): the device stays in native **program mode**; the server applies its finer schedule as temporary holds (a setpoint change in program mode lasts until the next native period). If the Pi dies, the device returns to the native program at its next period boundary at the latest. After each native boundary the server re-applies its target if it differs.
  - `manual`: the device is kept in manual mode; on clean shutdown the server switches it to program mode, on start back to manual. A crash leaves the last setpoint until the server returns.
  - Which strategy the real W506 supports is verified at integration time (REQ-012).

### REQ-005 External changes
- AC1: a setpoint change not issued by the server (SmartLife or device buttons) is detected by the poller and recorded as an override until the next slot (source = `external`).
- AC2: a mode change to program/off made externally is respected: the server suspends schedule control until the user resumes it from the app.

### REQ-006 Heating hours history (core)
- AC1: heating on/off transitions are stored as intervals.
- AC2: the API returns heating hours grouped by day, ISO week or month for a date range; intervals crossing a boundary are split; an open interval counts up to now.
- AC3: "today" summary: total hours and the list of intervals (for a 24 h bar).
- AC4: temperature history (room temp, setpoint, heating flag) is queryable for a time range, downsampled to ≤ 500 points.

### REQ-007 Smart start (pre-heating)
- AC1: the server learns the warm-up rate (°C/h) from past heating runs, as a linear function of the indoor–outdoor temperature difference.
- AC2: before a slot that raises the temperature, it starts heating early so the target is reached at the slot time; lead time capped (default 120 min) and enabled per profile.
- AC3: outdoor temperature comes from Open-Meteo (lat/lon in config, no account); if unavailable, the model uses indoor data only.
- AC4: the API exposes the learned rate, number of observations, and the planned start time of the next pre-heat.
- AC5: with fewer than 3 observations smart start is inactive (default rate not used).

### REQ-008 Presence (geofencing)
- AC1: household members are configured; each has state `home` / `away` with last update time.
- AC2: the app reports enter/exit of a configurable home radius (default 5 km exit, 1 km enter) via the API.
- AC3: optional Wi-Fi presence: the server pings configured phone IPs; reachable = home.
- AC4: when all members are away, an `away` override sets the away temperature (default 17 °C); when any member comes back (or approaches), the schedule resumes; smart start may pre-heat on approach.
- AC5: presence handling can be disabled globally.

### REQ-009 Remote access & security
- AC1: the API requires a bearer token (from `.env`); no unauthenticated endpoint except `/health`.
- AC2: remote access only via VPN (WireGuard); documented, not implemented in code.

### REQ-010 Android app
- AC1: native Kotlin + Jetpack Compose, minSdk 33, Italian UI.
- AC2: screens: Home (status, +/- setpoint, override info, today's hours), Programmazione (profiles, week editor with 24 h bars, slot add/edit/delete, copy day, fallback preview), Statistiche (hours per day/week/month, temperature chart), Impostazioni (server URL, token, presence, smart start, away temperature).
- AC3: geofencing reports presence to the server.
- AC4: errors (server unreachable, device offline) are shown clearly; the app never crashes on network failure.

### REQ-011 Simulator
- AC1: a simulated W506 implements the same device interface: thermal room model (heating raises temp, otherwise it decays toward outdoor temp), hysteresis 0.5 °C, native program support.
- AC2: selectable via config (`DEVICE=simulator|tuya`), with time acceleration for demos.

### REQ-012 Real device adapter
- AC1: a tinytuya-based adapter with a configurable DP map (DP numbers and scaling in config) since the exact W506 DPs are confirmed only at integration time.
- AC2: integration test with the real device is the **last** step (needs local key; battery/LAN reachability to be measured).

## Non-functional requirements
- NFR-001 Runs on Raspberry Pi Zero 2 W (512 MB RAM): Python 3.12, SQLite, single process.
- NFR-002 Battery friendliness: default poll interval 120 s; no more than one command per slot change.
- NFR-003 Privacy: no data leaves the home except Open-Meteo requests (lat/lon rounded to 2 decimals).
- NFR-004 Resilience: restart-safe (state in SQLite), systemd unit with auto-restart.
- NFR-005 Testability: all time-dependent logic takes an injectable clock; unit tests for scheduler, fallback compression, stats, smart start, presence.
