# RiriThermostat

Custom, privacy-first controller for a **BEOK BOT-W506-WIFI** Tuya thermostat (gas boiler, dry contact, AAA batteries).
The official SmartLife app keeps working alongside it.

## Components
- `server/` — Python 3.12 (uv) service for a Raspberry Pi Zero 2 W: device adapter (tinytuya, plus a **simulated W506** for development), SQLite history, flexible weekly scheduler, GraphQL API (Strawberry + FastAPI).
- `android/` — native Android app (Kotlin + Jetpack Compose). No Flutter.
- `docs/` — requirements, architecture, ADRs, feature specs.

## Key product rules
- Weekly schedule: unlimited slots per day, profiles, temporary overrides; the server is the schedule master.
- A simplified fallback program is always written to the thermostat's native schedule (it keeps working if the Pi is down).
- Changes made from SmartLife or the device buttons = temporary override until the next slot.
- Heating hours per day/week/month are a core feature.
- Real-device integration and battery/LAN reachability test come **last**; until then develop against the simulator.

## SDLC (mandatory)
Every change goes through these phases. Do not skip a phase; state which phase you are in.

1. **Define** — requirement or user story in `docs/requirements.md` (ID `REQ-nnn`) with acceptance criteria.
2. **Design** — for each feature a spec in `docs/specs/<id>-<slug>.md`; architectural choices as ADRs in `docs/adr/NNNN-<slug>.md`.
3. **Plan** — the main agent (Opus) writes the implementation plan: files, interfaces, tests to write, done criteria.
4. **Develop** — implementation is delegated to **subagents with `model: "sonnet"`** (Agent tool), one focused brief per task, tests included. The main agent does not write feature code itself.
5. **Review** — the main agent reviews every subagent diff: correctness, tests, adherence to spec and this file. Issues go back to a Sonnet subagent for fixing.
6. **Verify** — tests pass (`uv run pytest` in `server/`, `gradlew test` in `android/`), lint clean, acceptance criteria checked off in the spec.
7. **Release** — Conventional Commit, update `CHANGELOG.md`; push/PR only when the user asks.

### SDLC tooling (installed plugins)
This file stays the source of truth; plugins are tools used inside the phases above.
- **Agentic SDLC** (`/sdlc`): use its Define/Design agents (requirements, NFR, architecture, ADR authors) to draft artifacts in phases 1–2, writing into the `docs/` layout above. Its phase-gated wizard may be run to check where the project stands.
- **feature-dev** (`/feature-dev`): `code-explorer` / `code-architect` agents support phase 3 (Plan) once code exists.
- **code-review** (`/code-review`): run on the diff in phase 5, in addition to the main agent's own review.
- Any plugin subagent that writes production code must run with `model: "sonnet"`; planning and final review stay with the main agent (Opus).

## Conventions
- Code, identifiers, commit messages: English. User-facing app text: Italian.
- Conventional Commits (`feat:`, `fix:`, `chore:`, `docs:`, `test:`).
- No secrets in the repo: local key, device id, API token live in `server/.env` (gitignored); provide `.env.example`.
- Work on the currently checked-out branch unless the user says otherwise.
