"""Simulated BEOK W506: room thermal model, hysteresis, native program and hold."""

from __future__ import annotations

import math
import threading
from datetime import datetime, time, timedelta

from riri.clock import Clock
from riri.device.base import DeviceUnavailable
from riri.models import DeviceMode, DeviceStatus, NativeProgram, Slot

HEAT_RATE = 1.5  # degC per hour at zero indoor-outdoor delta
HEAT_DELTA_SCALE = 40.0
DECAY_K = 0.08  # per hour
HYSTERESIS_HALF = 0.25
MAX_STEP_SECONDS = 60.0
MIN_SETPOINT, MAX_SETPOINT = 5.0, 35.0


def default_native_program() -> NativeProgram:
    day = [Slot(time(6, 0), 20.0), Slot(time(22, 0), 17.0)]
    return NativeProgram(days=[list(day) for _ in range(7)])


def native_target_at(program: NativeProgram, at: datetime) -> float:
    """Target of the last slot started at or before `at` (wrapping to previous days)."""
    for back in range(8):
        day = (at.weekday() - back) % 7
        slots = sorted(program.days[day], key=lambda s: s.start)
        if back == 0:
            slots = [s for s in slots if s.start <= at.time()]
        if slots:
            return slots[-1].temp
    return 17.0


def native_next_boundary(program: NativeProgram, at: datetime) -> datetime | None:
    """Start of the first native slot strictly after `at`."""
    for ahead in range(8):
        date = (at + timedelta(days=ahead)).date()
        day = (at.weekday() + ahead) % 7
        for slot in sorted(program.days[day], key=lambda s: s.start):
            candidate = datetime.combine(date, slot.start, tzinfo=at.tzinfo)
            if candidate > at:
                return candidate
    return None


class SimulatedW506:
    """In-memory thermostat implementing the DeviceAdapter protocol."""

    def __init__(self, clock: Clock, outdoor: float = 8.0, speed: float = 1.0,
                 start_temp: float = 18.0) -> None:
        self._clock = clock
        self.outdoor = outdoor
        self.speed = speed
        self._lock = threading.RLock()
        self._temp = start_temp
        self._setpoint = 18.0
        self._power = True
        self._mode = DeviceMode.PROGRAM
        self._child_lock = False
        self._battery_low = False
        self._heating = False
        self._program = default_native_program()
        self._hold_until: datetime | None = None
        self._hold_setpoint = 0.0
        self._last_update = clock.now()
        self._fail = 0

    # --- test helpers --------------------------------------------------------
    def fail_next(self, n: int = 1) -> None:
        """Make the next `n` device calls raise DeviceUnavailable."""
        with self._lock:
            self._fail = n

    def set_battery_low(self, value: bool) -> None:
        with self._lock:
            self._battery_low = value

    def set_room_temp(self, value: float) -> None:
        with self._lock:
            self._advance()
            self._temp = value
            self._update_heating(self._clock.now())

    # --- model ---------------------------------------------------------------
    def _check_fail(self) -> None:
        if self._fail > 0:
            self._fail -= 1
            raise DeviceUnavailable("simulated failure")

    def _effective_setpoint(self, at: datetime) -> float:
        if self._mode is DeviceMode.PROGRAM:
            if self._hold_until is not None and at < self._hold_until:
                return self._hold_setpoint
            return native_target_at(self._program, at)
        return self._setpoint

    def _update_heating(self, at: datetime) -> None:
        if not self._power or self._mode is DeviceMode.OFF:
            self._heating = False
            return
        target = self._effective_setpoint(at)
        if self._temp < target - HYSTERESIS_HALF:
            self._heating = True
        elif self._temp >= target + HYSTERESIS_HALF:
            self._heating = False

    def _advance(self) -> None:
        """Integrate the thermal model from the last update to now."""
        now = self._clock.now()
        elapsed = (now - self._last_update).total_seconds()
        if elapsed <= 0:
            self._last_update = max(self._last_update, now)
            return
        remaining = elapsed * self.speed  # simulated seconds
        at = self._last_update
        while remaining > 1e-9:
            step = min(MAX_STEP_SECONDS, remaining)
            hours = step / 3600.0
            at = at + timedelta(seconds=step / self.speed)
            self._update_heating(at)
            if self._heating:
                gain = HEAT_RATE * max(0.0, 1.0 - (self._temp - self.outdoor) / HEAT_DELTA_SCALE)
                self._temp += gain * hours
            else:
                self._temp = self.outdoor + (self._temp - self.outdoor) * math.exp(-DECAY_K * hours)
            remaining -= step
        self._last_update = now
        if self._hold_until is not None and now >= self._hold_until:
            self._hold_until = None
        self._update_heating(now)

    # --- DeviceAdapter -------------------------------------------------------
    def read_status(self) -> DeviceStatus:
        with self._lock:
            self._check_fail()
            self._advance()
            now = self._clock.now()
            return DeviceStatus(
                current_temp=round(self._temp, 2),
                setpoint=self._effective_setpoint(now),
                heating=self._heating,
                power=self._power,
                mode=self._mode,
                child_lock=self._child_lock,
                battery_low=self._battery_low,
                read_at=now,
            )

    def set_setpoint(self, temp: float) -> None:
        if not MIN_SETPOINT <= temp <= MAX_SETPOINT:
            raise ValueError(f"setpoint {temp} out of range")
        with self._lock:
            self._check_fail()
            self._advance()
            now = self._clock.now()
            if self._mode is DeviceMode.PROGRAM:
                self._hold_setpoint = temp
                self._hold_until = native_next_boundary(self._program, now)
            else:
                self._setpoint = temp
            self._update_heating(now)

    def set_mode(self, mode: DeviceMode) -> None:
        with self._lock:
            self._check_fail()
            self._advance()
            if mode is DeviceMode.PROGRAM:
                self._hold_until = None
            elif self._mode is DeviceMode.PROGRAM:
                self._setpoint = self._effective_setpoint(self._clock.now())
            self._mode = mode
            self._update_heating(self._clock.now())

    def set_power(self, on: bool) -> None:
        with self._lock:
            self._check_fail()
            self._advance()
            self._power = on
            self._update_heating(self._clock.now())

    def set_child_lock(self, on: bool) -> None:
        with self._lock:
            self._check_fail()
            self._child_lock = on

    def write_native_program(self, program: NativeProgram) -> bool:
        with self._lock:
            self._check_fail()
            self._advance()
            self._program = NativeProgram(days=[list(d) for d in program.days])
            self._update_heating(self._clock.now())
            return True

    def read_native_program(self) -> NativeProgram | None:
        with self._lock:
            self._check_fail()
            return NativeProgram(days=[list(d) for d in self._program.days])
