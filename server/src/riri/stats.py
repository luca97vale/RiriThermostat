"""Heating hours aggregation and temperature history downsampling."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta, tzinfo
from enum import StrEnum

from riri.storage import Storage

MAX_HISTORY_POINTS = 500


class StatsGroupBy(StrEnum):
    DAY = "DAY"
    WEEK = "WEEK"
    MONTH = "MONTH"


@dataclass(frozen=True, slots=True)
class HeatingBucket:
    period_start: date
    hours: float


@dataclass(frozen=True, slots=True)
class HeatingSpan:
    """A heating interval; `end` is None while still heating."""

    start: datetime
    end: datetime | None


@dataclass(frozen=True, slots=True)
class TodayHeating:
    date: date
    hours: float
    intervals: list[HeatingSpan]


@dataclass(frozen=True, slots=True)
class TempPoint:
    at: datetime
    current_temp: float | None
    setpoint: float | None
    heating: bool


def _period_start(day: date, group_by: StatsGroupBy) -> date:
    if group_by is StatsGroupBy.DAY:
        return day
    if group_by is StatsGroupBy.WEEK:
        return day - timedelta(days=day.weekday())
    return day.replace(day=1)


def _next_period(start: date, group_by: StatsGroupBy) -> date:
    if group_by is StatsGroupBy.DAY:
        return start + timedelta(days=1)
    if group_by is StatsGroupBy.WEEK:
        return start + timedelta(days=7)
    return (start.replace(day=28) + timedelta(days=4)).replace(day=1)


class HeatingStats:
    """Read-only statistics over stored samples and heating intervals."""

    def __init__(self, storage: Storage, tz: tzinfo) -> None:
        self._storage = storage
        self._tz = tz

    def _midnight(self, day: date) -> datetime:
        return datetime.combine(day, time.min, tzinfo=self._tz)

    def _day_hours(self, start: datetime, end: datetime, day: date) -> float:
        """Hours of [start, end) falling on the local `day` (DST-safe via UTC math)."""
        lo = max(start, self._midnight(day))
        hi = min(end, self._midnight(day + timedelta(days=1)))
        if hi <= lo:
            return 0.0
        return (hi.astimezone(UTC) - lo.astimezone(UTC)).total_seconds() / 3600

    def heating_buckets(
        self, from_date: date, to_date: date, group_by: StatsGroupBy, now: datetime
    ) -> list[HeatingBucket]:
        """Heating hours per period for local dates from_date..to_date inclusive.

        Every period overlapping the range is present (zero buckets included); only the
        hours inside the range are counted. Open intervals count up to `now`.
        """
        if to_date < from_date:
            return []
        win_start = self._midnight(from_date)
        win_end = self._midnight(to_date + timedelta(days=1))
        totals: dict[date, float] = {}
        period = _period_start(from_date, group_by)
        while period <= to_date:
            totals[period] = 0.0
            period = _next_period(period, group_by)
        for iv in self._storage.intervals_between(win_start, win_end):
            start = iv.start.astimezone(self._tz)
            end = (iv.end if iv.end is not None else now).astimezone(self._tz)
            if end <= start:
                continue
            day = max(start.date(), from_date)
            last_day = min(end.date(), to_date)
            while day <= last_day:
                hours = self._day_hours(start, end, day)
                if hours:
                    totals[_period_start(day, group_by)] += hours
                day += timedelta(days=1)
        return [HeatingBucket(p, h) for p, h in sorted(totals.items())]

    def today(self, now: datetime) -> TodayHeating:
        local_now = now.astimezone(self._tz)
        day = local_now.date()
        day_start = self._midnight(day)
        day_end = self._midnight(day + timedelta(days=1))
        spans: list[HeatingSpan] = []
        hours = 0.0
        for iv in self._storage.intervals_between(day_start, day_end):
            eff_end = iv.end if iv.end is not None else now
            start = max(iv.start.astimezone(self._tz), day_start)
            end = min(eff_end.astimezone(self._tz), day_end)
            if end <= start:
                continue
            hours += (end.astimezone(UTC) - start.astimezone(UTC)).total_seconds() / 3600
            still_open = iv.end is None and eff_end <= day_end
            spans.append(HeatingSpan(start, None if still_open else end))
        return TodayHeating(day, hours, spans)

    def temperature_history(
        self, start: datetime, end: datetime, max_points: int = MAX_HISTORY_POINTS
    ) -> list[TempPoint]:
        """Samples in [start, end), at most `max_points` (equal time buckets, averaged)."""
        rows = self._storage.samples_between(start, end)
        if len(rows) <= max_points:
            return [TempPoint(r.at, r.current_temp, r.setpoint, r.heating) for r in rows]
        span = (end - start).total_seconds()
        buckets: dict[int, list[int]] = {}
        for i, r in enumerate(rows):
            idx = min(int((r.at - start).total_seconds() / span * max_points), max_points - 1)
            buckets.setdefault(idx, []).append(i)
        out: list[TempPoint] = []
        for idx in sorted(buckets):
            group = [rows[i] for i in buckets[idx]]
            temps = [r.current_temp for r in group if r.current_temp is not None]
            sets = [r.setpoint for r in group if r.setpoint is not None]
            out.append(TempPoint(
                group[0].at,
                sum(temps) / len(temps) if temps else None,
                sum(sets) / len(sets) if sets else None,
                any(r.heating for r in group),
            ))
        return out
