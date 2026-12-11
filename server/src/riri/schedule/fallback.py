"""Native fallback program compression (ADR-0004: greedy degree-hour merge)."""

from __future__ import annotations

import math
from dataclasses import dataclass, field
from datetime import time
from typing import Literal

from riri.models import NativeProgram, Profile, Slot
from riri.schedule.model import ScheduleValidationError, sorted_slots, validate_profile

DayGrouping = Literal["7", "5+2", "5+1+1"]
GROUPS: dict[str, list[list[int]]] = {
    "7": [[d] for d in range(7)],
    "5+2": [[0, 1, 2, 3, 4], [5, 6]],
    "5+1+1": [[0, 1, 2, 3, 4], [5], [6]],
}
DAY_MINUTES = 1440


@dataclass(frozen=True, slots=True)
class FallbackDay:
    weekday: int
    slots: list[Slot]
    max_error_degrees: float


@dataclass(frozen=True, slots=True)
class FallbackResult:
    slots_per_day: int
    day_grouping: str
    days: list[FallbackDay]
    native_program: NativeProgram = field(default_factory=NativeProgram)


def round_half(value: float) -> float:
    """Round to the nearest 0.5 (halves round up)."""
    return math.floor(value * 2 + 0.5) / 2


def _minutes(t: time) -> int:
    return t.hour * 60 + t.minute


def _to_time(minutes: int) -> time:
    return time(minutes // 60, minutes % 60)


# A piece is (duration_minutes, temp) of the original (uncompressed) profile.
@dataclass(slots=True)
class _Seg:
    start: int
    temp: float
    pieces: list[tuple[int, float]]

    def error(self) -> float:
        return sum(d * abs(self.temp - t) for d, t in self.pieces)


def _merge(a: _Seg, b: _Seg) -> _Seg:
    pieces = a.pieces + b.pieces
    total = sum(d for d, _ in pieces)
    mean = sum(d * t for d, t in pieces) / total
    return _Seg(a.start, round_half(mean), pieces)


def compress_day(slots: list[Slot], max_slots: int) -> list[Slot]:
    """Greedy merge of adjacent slots until at most `max_slots` remain (ADR-0004).

    A slot's extent runs to the next slot start (the last one to midnight).
    """
    ordered = sorted_slots(slots)
    if len(ordered) <= max_slots:
        return list(ordered)
    segs: list[_Seg] = []
    for i, s in enumerate(ordered):
        start = _minutes(s.start)
        end = _minutes(ordered[i + 1].start) if i + 1 < len(ordered) else DAY_MINUTES
        segs.append(_Seg(start, s.temp, [(end - start, s.temp)]))
    while len(segs) > max_slots:
        best_i, best_cost, best_seg = 0, math.inf, segs[0]
        for i in range(len(segs) - 1):
            merged = _merge(segs[i], segs[i + 1])
            cost = merged.error() - segs[i].error() - segs[i + 1].error()
            if cost < best_cost - 1e-9:
                best_i, best_cost, best_seg = i, cost, merged
        segs[best_i:best_i + 2] = [best_seg]
    return [Slot(_to_time(s.start), s.temp) for s in segs]


def _curve(prev_last: float, slots: list[Slot]) -> list[tuple[int, float]]:
    """Piecewise-constant day curve as (start_minute, temp), starting at minute 0."""
    ordered = sorted_slots(slots)
    points = [(_minutes(s.start), s.temp) for s in ordered]
    if points[0][0] > 0:
        points.insert(0, (0, prev_last))
    return points


def _max_error(full: list[tuple[int, float]], native: list[tuple[int, float]]) -> float:
    bounds = sorted({p for p, _ in full} | {p for p, _ in native})

    def at(curve: list[tuple[int, float]], minute: int) -> float:
        return [t for p, t in curve if p <= minute][-1]

    return max(abs(at(full, m) - at(native, m)) for m in bounds)


def compress(profile: Profile, slots_per_day: int = 6, grouping: str = "7") -> FallbackResult:
    """Compress `profile` into a native program with <= `slots_per_day` slots per day.

    Each day group uses its first day as representative. `max_error_degrees` is the
    maximum |native - full| temperature difference over the weekday (including the
    carry-over from the previous day's last slot).
    """
    if slots_per_day < 1:
        raise ScheduleValidationError("slots_per_day must be >= 1")
    if grouping not in GROUPS:
        raise ScheduleValidationError(f"unknown day grouping {grouping!r}")
    validate_profile(profile)
    native_days: list[list[Slot]] = [[] for _ in range(7)]
    for group in GROUPS[grouping]:
        compressed = compress_day(profile.days[group[0]], slots_per_day)
        for day in group:
            native_days[day] = list(compressed)
    days: list[FallbackDay] = []
    for d in range(7):
        prev = (d - 1) % 7
        full = _curve(sorted_slots(profile.days[prev])[-1].temp, profile.days[d])
        native = _curve(native_days[prev][-1].temp, native_days[d])
        days.append(FallbackDay(d, list(native_days[d]), _max_error(full, native)))
    return FallbackResult(slots_per_day, grouping, days, NativeProgram(native_days))
