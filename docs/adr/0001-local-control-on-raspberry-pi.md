# ADR-0001: Local control from a Raspberry Pi
Status: accepted (2026-12-11)

## Context
The user wants better features than SmartLife (flexible schedule, heating hours) without depending on vendor servers for the new data, and without paid cloud APIs. The thermostat keeps a local Tuya protocol on the LAN; it keeps no history.

## Decision
A small always-on Raspberry Pi Zero 2 W talks to the thermostat over the LAN (tinytuya), stores history in SQLite and exposes an API. SmartLife and the Tuya cloud stay enabled (user choice); remote access via WireGuard VPN.

## Consequences
- History and schedule logic stay at home.
- The device runs on batteries: LAN reachability is uncertain and must be measured at integration time (REQ-012). Fallback for heating hours: BLE temperature sensor on the heating flow pipe (future ADR if needed).
