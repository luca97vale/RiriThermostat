# ADR-0005: Linear warm-up model for smart start
Status: accepted (2026-12-11)

## Decision
Warm-up rate (°C/h) = a + b·(indoor − outdoor), fitted by least squares on observed heating runs; mean rate if fewer than 8 runs; inactive below 3. Outdoor temperature from Open-Meteo (no account), cached 30 min.

## Consequences
Cheap to compute on a Pi; improves as data accumulates; conservative cap on lead time.
