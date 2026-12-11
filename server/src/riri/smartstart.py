"""Smart start: learns the warm-up rate and plans pre-heating (ADR-0005)."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import datetime, timedelta

from riri.clock import Clock
from riri.models import Profile
from riri.runtime_settings import RuntimeSettings
from riri.schedule.engine import SmartStartPlan
from riri.schedule.model import next_boundary, target_at
from riri.storage import Storage, WarmupRow
from riri.weather import OpenMeteoClient

log = logging.getLogger(__name__)

MIN_OBSERVATIONS = 3
LS_MIN_OBSERVATIONS = 8
MIN_RISE = 0.5
MAX_RUN = timedelta(hours=4)
HORIZON = timedelta(hours=4)
MIN_RATE = 0.1  # C/h: predictions below this fall back to the mean rate
META_LAST_INTERVAL = "smartstart_last_interval_id"
LOOKBACK = timedelta(days=400)
MAX_OUTDOOR_AGE = timedelta(hours=2)


@dataclass(frozen=True, slots=True)
class WarmupModel:
    observations: int
    active: bool
    intercept: float | None  # C/h at delta 0 (the mean rate when slope is 0)
    slope: float | None  # C/h per C of (indoor - outdoor)
    mean_rate: float | None

    def rate(self, indoor: float, outdoor: float | None) -> float | None:
        """Predicted warm-up rate in C/h, or None when the model is inactive."""
        if not self.active or self.mean_rate is None:
            return None
        assert self.intercept is not None and self.slope is not None
        if outdoor is None or self.slope == 0.0:
            return self.mean_rate
        rate = self.intercept + self.slope * (indoor - outdoor)
        return rate if rate > MIN_RATE else self.mean_rate


def fit_model(rows: list[WarmupRow]) -> WarmupModel:
    n = len(rows)
    if n < MIN_OBSERVATIONS:
        return WarmupModel(n, False, None, None, None)
    mean = sum(r.rate for r in rows) / n
    if mean <= 0:
        return WarmupModel(n, False, None, None, None)
    withs = [r for r in rows if r.outdoor is not None]
    if len(withs) >= LS_MIN_OBSERVATIONS:
        xs = [r.start_temp - r.outdoor for r in withs if r.outdoor is not None]
        ys = [r.rate for r in withs]
        mx, my = sum(xs) / len(xs), sum(ys) / len(ys)
        sxx = sum((x - mx) ** 2 for x in xs)
        if sxx > 1e-9:
            slope = sum((x - mx) * (y - my) for x, y in zip(xs, ys, strict=True)) / sxx
            return WarmupModel(n, True, my - slope * mx, slope, mean)
    return WarmupModel(n, True, mean, 0.0, mean)


@dataclass(frozen=True, slots=True)
class SmartStartInfo:
    """Mirror of the GraphQL SmartStartInfo."""

    enabled: bool
    active: bool
    observations: int
    rate_intercept: float | None
    rate_slope: float | None
    outdoor_temp: float | None
    next_preheat_at: datetime | None
    next_preheat_target: float | None
    max_lead_minutes: int


class SmartStart:
    """Implements the engine's `SmartStartPlanner` protocol."""

    def __init__(self, storage: Storage, runtime: RuntimeSettings, clock: Clock,
                 weather: OpenMeteoClient | None = None) -> None:
        self._storage = storage
        self._runtime = runtime
        self._clock = clock
        self._weather = weather
        self._latched: tuple[datetime, datetime] | None = None  # (slot_at, start_at)

    # --- observations --------------------------------------------------------
    def update_observations(self, now: datetime | None = None) -> int:
        """Store warm-up runs from closed heating intervals not processed yet."""
        now = now or self._clock.now()
        raw = self._storage.get_meta(META_LAST_INTERVAL)
        last_id = int(raw) if raw else 0
        outdoor_now = self._weather.current_temp() if self._weather else None
        added = 0
        for iv in self._storage.intervals_between(now - LOOKBACK, now + timedelta(seconds=1)):
            if iv.id <= last_id:
                continue
            if iv.end is None:
                break  # still running; later ones cannot be closed either
            last_id = iv.id
            if self._capture(iv.start, iv.end, now, outdoor_now):
                added += 1
        self._storage.set_meta(META_LAST_INTERVAL, str(last_id))
        return added

    def _capture(self, start: datetime, end: datetime, now: datetime,
                 outdoor_now: float | None) -> bool:
        duration = end - start
        if duration <= timedelta(0) or duration > MAX_RUN:
            return False
        samples = [s for s in self._storage.samples_between(
            start, end + timedelta(seconds=1)) if s.current_temp is not None]
        if len(samples) < 2:
            return False
        first, last = samples[0], samples[-1]
        assert first.current_temp is not None and last.current_temp is not None
        rise = last.current_temp - first.current_temp
        if rise < MIN_RISE:
            return False
        target = first.setpoint if first.setpoint is not None else last.current_temp
        outdoor = outdoor_now if now - end <= MAX_OUTDOOR_AGE else None
        self._storage.add_warmup(start, first.current_temp, target, outdoor,
                                 rise / (duration.total_seconds() / 3600))
        return True

    # --- model ---------------------------------------------------------------
    def model(self) -> WarmupModel:
        return fit_model(self._storage.list_warmups())

    # --- planning ------------------------------------------------------------
    def _outdoor(self) -> float | None:
        return self._weather.cached_temp() if self._weather else None

    def _compute(self, now: datetime, profile: Profile, indoor: float | None,
                 model: WarmupModel, outdoor: float | None) -> SmartStartPlan | None:
        if indoor is None or not profile.smart_start:
            return None
        previous = target_at(profile, now)
        cursor = now
        while True:
            at, temp = next_boundary(profile, cursor)
            if at - now > HORIZON:
                return None
            if temp > previous:
                break
            previous, cursor = temp, at
        if indoor >= temp:
            return None
        rate = model.rate(indoor, outdoor)
        if rate is None:
            return None
        lead_min = min((temp - indoor) / rate * 60.0, float(self._runtime.smart_start_max_minutes))
        start_at = at - timedelta(minutes=lead_min)
        if self._latched is not None and self._latched[0] == at:
            start_at = min(start_at, self._latched[1])  # keep heating once started
        return SmartStartPlan(start_at, temp, at)

    def plan(self, now: datetime, profile: Profile, indoor: float | None) -> SmartStartPlan | None:
        if not self._runtime.smart_start_enabled:
            return None
        plan = self._compute(now, profile, indoor, self.model(), self._outdoor())
        if plan is not None and plan.start_at <= now < plan.slot_at:
            self._latched = (plan.slot_at, plan.start_at)
        elif self._latched is not None and (plan is None or self._latched[0] != plan.slot_at):
            self._latched = None
        return plan

    def info(self, now: datetime, profile: Profile | None, indoor: float | None
             ) -> SmartStartInfo:
        model = self.model()
        outdoor = self._outdoor()
        enabled = self._runtime.smart_start_enabled
        plan = None
        if enabled and profile is not None:
            plan = self._compute(now, profile, indoor, model, outdoor)
        return SmartStartInfo(
            enabled=enabled, active=model.active, observations=model.observations,
            rate_intercept=model.intercept, rate_slope=model.slope, outdoor_temp=outdoor,
            next_preheat_at=plan.start_at if plan else None,
            next_preheat_target=plan.target if plan else None,
            max_lead_minutes=self._runtime.smart_start_max_minutes)
