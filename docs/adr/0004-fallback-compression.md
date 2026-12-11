# ADR-0004: Greedy degree·hour merge for the native fallback program
Status: accepted (2026-12-11)

## Decision
For each day, while slots > N: merge the adjacent pair whose merge minimises the added error ∫|T_merged − T_full| dt (degree·hours); the merged slot keeps the earlier start and the duration-weighted mean temperature, rounded to 0.5 °C. Day groups use the group's first day.

## Consequences
Simple, deterministic, testable; not globally optimal but near-optimal for typical schedules.
