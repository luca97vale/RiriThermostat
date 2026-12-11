# ADR-0007: Simulator-first development
Status: accepted (2026-12-11)

## Decision
All server logic is developed and tested against a simulated W506 implementing the DeviceAdapter protocol. The tinytuya adapter is implemented with a configurable DP map and unit-tested with a fake tinytuya; real-device integration is the last step.
