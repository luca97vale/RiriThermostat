# Implementation plan

SDLC phase: **Plan** (main agent, Opus). Develop = Sonnet subagents; Review/Verify = main agent after each batch.

| Batch | Scope | Spec tasks | Depends on |
|---|---|---|---|
| S-A | Server foundation, simulator, tuya adapter | S-001 T1–T3 | – |
| S-B | Recorder, stats, schedule model, fallback | S-001 T4–T5 | S-A |
| S-C | Schedule engine | S-001 T6 | S-B |
| S-D | Smart start, weather, presence | S-001 T7–T8 | S-C |
| S-E | GraphQL API, service wiring, deploy, contract test | S-001 T9 | S-D |
| A-1 | Android build setup on JDK 25, Apollo, data layer, navigation shell, Home | S-002 | contract only (parallel to server) |
| A-2 | Programma, Statistiche, Impostazioni screens | S-002 | A-1 |
| A-3 | Geofencing + presence worker | S-002 | A-2 |
| R | End-to-end check: server with simulator + Android unit tests; CHANGELOG | – | all |
| I | Real device integration (local key, LAN/battery test, DP map) | REQ-012 AC2 | user present |

Each batch: Develop → main-agent review (diff, tests, spec conformance) → fixes via Sonnet → Verify → Conventional Commit → push.
