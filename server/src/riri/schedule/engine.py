"""Schedule engine: decides the target setpoint and drives the device (synchronous).

Call through `asyncio.to_thread` from the service layer. Order of calls per poll cycle:
`on_poll(status)` (external change detection) then `tick(status)` (commands).
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import datetime, timedelta
from enum import StrEnum
from typing import Protocol

from riri.clock import Clock
from riri.config import Settings
from riri.device.base import DeviceAdapter, DeviceUnavailable
from riri.models import DeviceMode, DeviceStatus, NativeProgram, Override, OverrideSource, Profile
from riri.schedule.fallback import compress
from riri.schedule.model import (
    MAX_TEMP,
    MIN_TEMP,
    TEMP_STEP,
    next_boundary,
    target_at,
)
from riri.storage import Storage, from_iso, to_iso

log = logging.getLogger(__name__)

TOLERANCE = 0.25
SAME_VALUE = 0.01

META_COMMANDED = "last_commanded_setpoint"
META_COMMANDED_AT = "commanded_at"
META_SUSPENDED = "suspended"
META_FALLBACK = "fallback_written_at"


class ControlStrategy(StrEnum):
    PROGRAM_HOLD = "PROGRAM_HOLD"
    MANUAL = "MANUAL"


@dataclass(frozen=True, slots=True)
class SmartStartPlan:
    """Pre-heating plan: heat towards `target` from `start_at` so it is reached at `slot_at`."""

    start_at: datetime
    target: float
    slot_at: datetime


class SmartStartPlanner(Protocol):
    def plan(self, now: datetime, profile: Profile, indoor: float | None) -> SmartStartPlan | None:
        ...


@dataclass(frozen=True, slots=True)
class ControlState:
    """Mirror of the GraphQL ControlState."""

    target: float | None
    target_source: str  # "schedule" | "override" | "smart_start" | "suspended"
    next_slot_at: datetime | None
    next_slot_temp: float | None
    suspended: bool
    strategy: ControlStrategy
    override: Override | None


class ScheduleEngine:
    def __init__(self, storage: Storage, device: DeviceAdapter, clock: Clock,
                 settings: Settings, smart_start: SmartStartPlanner | None = None) -> None:
        self._storage = storage
        self._device = device
        self._clock = clock
        self._settings = settings
        self._smart_start = smart_start
        self.strategy = ControlStrategy(settings.control_strategy.upper())
        self._last_status: DeviceStatus | None = None
        self._mode_pending = False
        self._fallback_pending = False
        self._native: NativeProgram | None = None
        self._applied_at: datetime | None = None
        raw = storage.get_meta(META_COMMANDED)
        self._commanded: float | None = float(raw) if raw else None
        raw_at = storage.get_meta(META_COMMANDED_AT)
        self._commanded_at: datetime | None = from_iso(raw_at) if raw_at else None
        self._suspended = storage.get_meta(META_SUSPENDED) == "1"

    # --- helpers -------------------------------------------------------------
    def _now(self) -> datetime:
        return self._clock.now().astimezone(self._settings.timezone)

    def _profile(self) -> Profile | None:
        return self._storage.active_profile()

    @property
    def suspended(self) -> bool:
        return self._suspended

    def _set_suspended(self, value: bool) -> None:
        self._suspended = value
        self._storage.set_meta(META_SUSPENDED, "1" if value else "0")

    def _record_command(self, temp: float, at: datetime) -> None:
        self._commanded, self._commanded_at = temp, at
        self._storage.set_meta(META_COMMANDED, repr(temp))
        self._storage.set_meta(META_COMMANDED_AT, to_iso(at))

    def _forget_command(self) -> None:
        self._commanded = None

        self._storage.set_meta(META_COMMANDED, "")
        self._storage.set_meta(META_COMMANDED_AT, "")
        self._commanded_at = None

    def _active_override(self, now: datetime) -> Override | None:
        ov = self._storage.get_override()
        if ov is None:
            return None
        if ov.until is not None and ov.until <= now:
            return None
        return ov

    # --- desired target ------------------------------------------------------
    def desired(self) -> tuple[float, str] | None:
        """(temp, source) the server wants now; None when suspended or no profile."""
        if self._suspended:
            return None
        now = self._now()
        ov = self._active_override(now)
        if ov is not None:
            return ov.temp, "override"
        profile = self._profile()
        if profile is None:
            return None
        if self._smart_start is not None:
            indoor = self._last_status.current_temp if self._last_status else None
            plan = self._smart_start.plan(now, profile, indoor)
            if plan is not None and plan.start_at <= now < plan.slot_at:
                return plan.target, "smart_start"
        return target_at(profile, now), "schedule"

    # --- lifecycle -----------------------------------------------------------
    def start(self) -> None:
        """Apply the control strategy and write the fallback program."""
        self._apply_strategy()
        self.write_fallback()

    def shutdown(self) -> None:
        if self.strategy is ControlStrategy.MANUAL:
            try:
                self._device.set_mode(DeviceMode.PROGRAM)
            except DeviceUnavailable:
                log.warning("device unavailable while restoring PROGRAM mode on shutdown")

    def _apply_strategy(self) -> None:
        if self._suspended:
            return
        try:
            status = self._device.read_status()
            if self.strategy is ControlStrategy.PROGRAM_HOLD:
                if status.mode is not DeviceMode.PROGRAM:
                    self._device.set_mode(DeviceMode.PROGRAM)
                if not status.power:
                    self._device.set_power(True)
            elif status.mode is not DeviceMode.MANUAL:
                self._device.set_mode(DeviceMode.MANUAL)
            self._mode_pending = False
            self._applied_at = self._now()
        except DeviceUnavailable:
            log.warning("device unavailable while applying control strategy; will retry")
            self._mode_pending = True

    # --- fallback ------------------------------------------------------------
    def _native_program(self) -> NativeProgram | None:
        if self._native is None:
            profile = self._profile()
            if profile is None:
                return None
            self._native = compress(profile, self._settings.native_slots_per_day,
                                    self._settings.native_day_grouping).native_program
        return self._native

    def write_fallback(self) -> None:
        self._native = None
        program = self._native_program()
        if program is None:
            return
        try:
            written = self._device.write_native_program(program)
        except DeviceUnavailable:
            log.warning("device unavailable while writing fallback program; will retry")
            self._fallback_pending = True
            return
        self._fallback_pending = False
        if written:
            self._storage.set_meta(META_FALLBACK, to_iso(self._clock.now()))

    def on_profile_changed(self) -> None:
        self.write_fallback()

    def _native_boundary_between(self, a: datetime, b: datetime) -> bool:
        """True if a native slot started in (a, b]."""
        program = self._native_program()
        if program is None:
            return False
        a, b = a.astimezone(self._settings.timezone), b.astimezone(self._settings.timezone)
        day = a.date()
        while day <= b.date():
            for slot in program.days[day.weekday()]:
                at = datetime.combine(day, slot.start, tzinfo=a.tzinfo)
                if a < at <= b:
                    return True
            day += timedelta(days=1)
        return False

    # --- poll: external changes ---------------------------------------------
    def _settled(self, status: DeviceStatus) -> bool:
        """The status is old enough after our last command to reflect it."""
        if self._commanded_at is None:
            return True
        age = (status.read_at - self._commanded_at).total_seconds()
        return age >= self._settings.poll_interval_seconds

    def on_poll(self, status: DeviceStatus) -> None:
        self._last_status = status
        if self._suspended:
            return
        if self._applied_at is not None and status.read_at < self._applied_at:
            return  # stale reading, from before we changed mode/power
        now = self._now()
        if not status.power or status.mode is DeviceMode.OFF:
            self._suspend("device switched off", status, now)
            return
        if not self._mode_pending:
            if self.strategy is ControlStrategy.MANUAL and status.mode is DeviceMode.PROGRAM:
                self._suspend("mode switched to program", status, now)
                return
            if self.strategy is ControlStrategy.PROGRAM_HOLD and status.mode is DeviceMode.MANUAL:
                self._suspend("mode switched to manual", status, now)
                return
        self._detect_external_setpoint(status, now)

    def _suspend(self, reason: str, status: DeviceStatus, now: datetime) -> None:
        self._set_suspended(True)
        self._storage.add_event(now, "suspended", {
            "reason": reason, "mode": str(status.mode), "power": status.power})

    def _detect_external_setpoint(self, status: DeviceStatus, now: datetime) -> None:
        if self._commanded is None or self._commanded_at is None:
            return
        if abs(status.setpoint - self._commanded) <= TOLERANCE:
            return
        if not self._settled(status):
            return
        if (self.strategy is ControlStrategy.PROGRAM_HOLD
                and self._native_boundary_between(self._commanded_at, status.read_at)):
            return  # the hold expired at a native boundary; tick re-applies
        profile = self._profile()
        if profile is None:
            return
        wanted = self.desired()
        if wanted is not None and abs(status.setpoint - wanted[0]) <= TOLERANCE:
            return
        until, _ = next_boundary(profile, now)
        self._storage.set_override(Override(status.setpoint, until, OverrideSource.EXTERNAL, now))
        self._record_command(status.setpoint, now)  # acknowledge: nothing to send
        self._storage.add_event(now, "external_override", {
            "temp": status.setpoint, "until": to_iso(until)})

    # --- tick: commands ------------------------------------------------------
    def tick(self, status: DeviceStatus | None = None) -> None:
        if status is not None:
            self._last_status = status
        status = self._last_status
        now = self._now()
        ov = self._storage.get_override()
        if ov is not None and ov.until is not None and ov.until <= now:
            self._storage.clear_override()
        if self._fallback_pending:
            self.write_fallback()
        if self._suspended:
            return
        if self._mode_pending:
            self._apply_strategy()
            if self._mode_pending:
                return
        wanted = self.desired()
        if wanted is None:
            return
        temp = wanted[0]
        send = self._commanded is None or abs(self._commanded - temp) > SAME_VALUE
        if (not send and status is not None and self._commanded_at is not None
                and status.read_at > self._commanded_at and self._settled(status)
                and abs(status.setpoint - temp) > TOLERANCE):
            send = True  # device diverged (e.g. hold expired at a native boundary)
        if not send:
            return
        try:
            self._device.set_setpoint(temp)
        except DeviceUnavailable:
            log.warning("device unavailable while setting setpoint %.1f; will retry", temp)
            return
        self._record_command(temp, now)

    # --- API helpers ---------------------------------------------------------
    def set_override(self, temp: float, until_next_slot: bool = False,
                     minutes: int | None = None, until: datetime | None = None,
                     source: OverrideSource = OverrideSource.APP) -> Override:
        if not MIN_TEMP <= temp <= MAX_TEMP:
            raise ValueError(f"temperature {temp} outside {MIN_TEMP}-{MAX_TEMP} C")
        if abs(temp / TEMP_STEP - round(temp / TEMP_STEP)) > 1e-9:
            raise ValueError(f"temperature {temp} must be a multiple of {TEMP_STEP}")
        now = self._now()
        given = int(until_next_slot) + int(minutes is not None) + int(until is not None)
        end: datetime | None
        if source is OverrideSource.PRESENCE:
            if given:
                raise ValueError("PRESENCE override has no end time")
            end = None
        else:
            if given != 1:
                raise ValueError("exactly one of until_next_slot, minutes, until is required")
            if until_next_slot:
                profile = self._profile()
                if profile is None:
                    raise ValueError("no active profile")
                end = next_boundary(profile, now)[0]
            elif minutes is not None:
                if minutes <= 0:
                    raise ValueError("minutes must be positive")
                end = now + timedelta(minutes=minutes)
            else:
                assert until is not None
                if until.tzinfo is None:
                    raise ValueError("until must be timezone-aware")
                if until <= now:
                    raise ValueError("until must be in the future")
                end = until.astimezone(self._settings.timezone)
        override = Override(temp, end, source, now)
        self._storage.set_override(override)
        return override

    def clear_override(self) -> None:
        self._storage.clear_override()

    def resume_control(self) -> None:
        """Clear suspension (and an EXTERNAL override), re-apply the strategy, force a command."""
        was = self._suspended
        ov = self._storage.get_override()
        if ov is not None and ov.source is OverrideSource.EXTERNAL:
            self._storage.clear_override()
        self._set_suspended(False)
        self._forget_command()
        self._applied_at = None
        self._apply_strategy()
        if was:
            self._storage.add_event(self._now(), "resumed", {})

    def control_state(self) -> ControlState:
        now = self._now()
        wanted = self.desired()
        profile = self._profile()
        next_at: datetime | None = None
        next_temp: float | None = None
        if profile is not None:
            next_at, next_temp = next_boundary(profile, now)
        if self._suspended:
            target, source = None, "suspended"
        elif wanted is None:
            target, source = None, "schedule"
        else:
            target, source = wanted
        return ControlState(target, source, next_at, next_temp, self._suspended, self.strategy,
                            self._active_override(now))
