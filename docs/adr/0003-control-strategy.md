# ADR-0003: Control strategy — program_hold by default
Status: accepted (2026-12-11)

## Context
The device's native program has a fixed number of periods. The server must apply an unlimited-slot schedule, yet the house must stay heated if the Pi fails.

## Decision
Default `program_hold`: device stays in native program mode with a compressed fallback program; the server issues temporary holds (setpoint changes) and re-applies them after native period boundaries. Alternative `manual` strategy kept behind config.

## Consequences
- A Pi failure degrades to the native program within one native period.
- Whether the W506 keeps a hold until the next native period is unverified; the simulator implements that behaviour and the real check is part of REQ-012.
