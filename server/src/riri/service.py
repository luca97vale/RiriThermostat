"""Application service: wires all components and runs the background control loop.

All device/engine access is serialised by one re-entrant threading lock. Public methods are
synchronous (blocking) and meant to be called from worker threads (`asyncio.to_thread`).
"""

from __future__ import annotations

import asyncio
import logging
import re
import threading
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import httpx

from riri.clock import Clock, SystemClock
from riri.config import Settings
from riri.device.base import DeviceAdapter, DeviceUnavailable
from riri.device.simulator import SimulatedW506
from riri.device.tuya import TuyaAdapter
from riri.models import DeviceStatus, OverrideSource, Profile, Slot
from riri.presence import PresenceEvent, PresenceInfo, PresenceManager
from riri.recorder import Recorder
from riri.runtime_settings import RuntimeSettings
from riri.schedule import ScheduleValidationError, compress, copy_day, validate_profile
from riri.schedule.engine import META_FALLBACK, ControlState, ScheduleEngine
from riri.schedule.fallback import FallbackResult
from riri.smartstart import SmartStart, SmartStartInfo
from riri.stats import HeatingBucket, HeatingStats, StatsGroupBy, TempPoint, TodayHeating
from riri.storage import Storage, from_iso
from riri.weather import OpenMeteoClient

log = logging.getLogger(__name__)

OBSERVATION_INTERVAL_SECONDS = 600
ONLINE_FACTOR = 3


class DeviceError(RuntimeError):
    """The device could not be reached while serving an API request."""


def _slugify(name: str) -> str:
    slug = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")
    return slug or "profile"


class RiriService:
    def __init__(self, settings: Settings, clock: Clock | None = None,
                 device: DeviceAdapter | None = None, http: httpx.Client | None = None) -> None:
        self.settings = settings
        self.tz: ZoneInfo = settings.timezone
        self.clock: Clock = clock or SystemClock(self.tz)
        if str(settings.db_path) != ":memory:":
            settings.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.storage = Storage(settings.db_path)
        self.device: DeviceAdapter = device or self._build_device()
        self.recorder = Recorder(self.storage)
        self.stats = HeatingStats(self.storage, self.tz)
        self.runtime = RuntimeSettings(settings, self.storage)
        self.weather = OpenMeteoClient(settings.latitude, settings.longitude, self.clock, http)
        self.smart_start = SmartStart(self.storage, self.runtime, self.clock, self.weather)
        self.engine = ScheduleEngine(self.storage, self.device, self.clock, settings,
                                     self.smart_start)
        self.presence = PresenceManager(self.storage, self.engine, self.runtime, self.clock)
        self._lock = threading.RLock()
        self.presence.apply_lock = self._lock
        self._status: DeviceStatus | None = None
        self._last_ok: datetime | None = None
        self._tasks: list[asyncio.Task[None]] = []
        self._main: asyncio.Task[None] | None = None

    def _build_device(self) -> DeviceAdapter:
        s = self.settings
        if s.device == "simulator":
            return SimulatedW506(self.clock, outdoor=s.sim_outdoor_temp, speed=s.sim_speed)
        return TuyaAdapter(self.clock, s.tuya_dp_map, device_id=s.tuya_device_id or "",
                           address=s.tuya_ip or "", local_key=s.tuya_local_key or "",
                           version=s.tuya_version)

    # --- time helpers --------------------------------------------------------
    def now(self) -> datetime:
        return self.clock.now().astimezone(self.tz)

    def local(self, value: datetime | None) -> datetime | None:
        return None if value is None else value.astimezone(self.tz)

    def aware(self, value: datetime) -> datetime:
        """Naive datetimes are interpreted in the server timezone."""
        return value.replace(tzinfo=self.tz) if value.tzinfo is None else value

    # --- lifecycle (sync steps, driven by the loop or manually by tests) -----
    def startup(self) -> None:
        with self._lock:
            self.recorder.recover_on_start(self.clock.now(), self.settings.poll_interval_seconds)
            self.engine.start()

    def shutdown(self) -> None:
        with self._lock:
            self.engine.shutdown()

    def poll_once(self) -> DeviceStatus | None:
        """Read the device, record it and run the engine. None when the device is offline."""
        with self._lock:
            try:
                status = self.device.read_status()
            except DeviceUnavailable as exc:
                log.warning("device unavailable: %s", exc)
                return None
            self._status = status
            self._last_ok = self.clock.now()
            self.recorder.record(status)
            self.engine.on_poll(status)
            self.engine.tick(status)
            return status

    def tick_once(self) -> None:
        with self._lock:
            self.engine.tick(self._status)

    def update_observations(self) -> int:
        return self.smart_start.update_observations()

    # --- async loop ----------------------------------------------------------
    async def _every(self, seconds: float, fn, first_now: bool = True) -> None:
        if not first_now:
            await asyncio.sleep(seconds)
        while True:
            try:
                await asyncio.to_thread(fn)
            except Exception:
                log.exception("background step %s failed", getattr(fn, "__name__", fn))
            await asyncio.sleep(seconds)

    async def run(self) -> None:
        """Run startup then the periodic steps until cancelled."""
        await asyncio.to_thread(self.startup)
        s = self.settings
        tasks = [
            asyncio.create_task(self._every(s.poll_interval_seconds, self.poll_once)),
            asyncio.create_task(self._every(s.tick_seconds, self.tick_once, first_now=False)),
            asyncio.create_task(self._every(OBSERVATION_INTERVAL_SECONDS,
                                            self.update_observations, first_now=False)),
        ]
        if s.ping_targets:
            tasks.append(asyncio.create_task(self._presence_loop()))
        self._tasks = tasks
        try:
            await asyncio.gather(*tasks)
        finally:
            for t in tasks:
                t.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)

    async def _presence_loop(self) -> None:
        # Only pings while presence is enabled; re-checked every round.
        while True:
            if self.runtime.presence_enabled:
                try:
                    await self.presence.ping_once()
                except Exception:
                    log.exception("presence ping round failed")
            await asyncio.sleep(60)

    async def start(self) -> None:
        if self._main is None:
            self._main = asyncio.create_task(self.run())

    async def stop(self) -> None:
        main, self._main = self._main, None
        if main is not None:
            main.cancel()
            await asyncio.gather(main, return_exceptions=True)
            await asyncio.to_thread(self.shutdown)

    # --- status --------------------------------------------------------------
    def is_online(self) -> bool:
        if self._last_ok is None:
            return False
        limit = timedelta(seconds=ONLINE_FACTOR * self.settings.poll_interval_seconds)
        return self.clock.now() - self._last_ok <= limit

    def get_status(self) -> tuple[DeviceStatus | None, bool]:
        """Last known status and the online flag (REQ-001 AC2)."""
        with self._lock:
            if self._status is None:
                self.poll_once()
            return self._status, self.is_online()

    def _refresh(self) -> tuple[DeviceStatus | None, bool]:
        self.poll_once()
        return self._status, self.is_online()

    def _device_call(self, fn, *args) -> None:
        try:
            fn(*args)
        except DeviceUnavailable as exc:
            raise DeviceError(f"device unavailable: {exc}") from exc

    # --- manual control ------------------------------------------------------
    def control(self) -> ControlState:
        with self._lock:
            return self.engine.control_state()

    def set_setpoint(self, temp: float, until_next_slot: bool | None = None,
                     minutes: int | None = None, until: datetime | None = None) -> ControlState:
        with self._lock:
            if until_next_slot is None and minutes is None and until is None:
                until_next_slot = True
            self.engine.set_override(
                temp, until_next_slot=bool(until_next_slot), minutes=minutes,
                until=None if until is None else self.aware(until), source=OverrideSource.APP)
            if self.engine.suspended:  # the user wants control back
                if self._status is not None and not self._status.power:
                    self._device_call(self.device.set_power, True)
                self.engine.resume_control()
                self._refresh()
            self.engine.tick(self._status)
            return self.engine.control_state()

    def clear_override(self) -> ControlState:
        with self._lock:
            self.engine.clear_override()
            self.engine.tick(self._status)
            return self.engine.control_state()

    def resume_control(self) -> ControlState:
        with self._lock:
            self.engine.resume_control()
            self._refresh()
            return self.engine.control_state()

    def set_power(self, on: bool) -> tuple[DeviceStatus | None, bool]:
        with self._lock:
            self._device_call(self.device.set_power, on)
            if on:
                self.engine.resume_control()
            return self._refresh()

    def set_child_lock(self, on: bool) -> tuple[DeviceStatus | None, bool]:
        with self._lock:
            self._device_call(self.device.set_child_lock, on)
            return self._refresh()

    # --- profiles ------------------------------------------------------------
    def list_profiles(self) -> list[Profile]:
        return self.storage.list_profiles()

    def get_profile(self, profile_id: str) -> Profile | None:
        return self.storage.get_profile(profile_id)

    def _require_profile(self, profile_id: str) -> Profile:
        profile = self.storage.get_profile(profile_id)
        if profile is None:
            raise ValueError(f"profile {profile_id!r} not found")
        return profile

    def _unique_id(self, name: str) -> str:
        base = _slugify(name)
        existing = {p.id for p in self.storage.list_profiles()}
        candidate, n = base, 2
        while candidate in existing:
            candidate, n = f"{base}-{n}", n + 1
        return candidate

    def save_profile(self, profile_id: str | None, name: str, smart_start: bool,
                     days: dict[int, list[Slot]]) -> Profile:
        name = name.strip()
        if not name:
            raise ValueError("profile name must not be empty")
        with self._lock:
            if profile_id is None:
                profile = Profile(self._unique_id(name), name, smart_start, days, False)
            else:
                old = self._require_profile(profile_id)
                profile = Profile(old.id, name, smart_start, days, old.active)
            validate_profile(profile)
            self.storage.save_profile(profile)
            if profile.active:
                self.engine.on_profile_changed()
                self.engine.tick(self._status)
            return profile

    def delete_profile(self, profile_id: str) -> bool:
        with self._lock:
            profile = self._require_profile(profile_id)
            if profile.active:
                raise ValueError("cannot delete the active profile")
            return self.storage.delete_profile(profile_id)

    def activate_profile(self, profile_id: str) -> Profile:
        with self._lock:
            self._require_profile(profile_id)
            self.storage.set_active_profile(profile_id)
            self.engine.on_profile_changed()
            self.engine.tick(self._status)
            return self._require_profile(profile_id)

    def copy_day(self, profile_id: str, from_weekday: int, to_weekdays: list[int]) -> Profile:
        with self._lock:
            profile = self._require_profile(profile_id)
            for d in (from_weekday, *to_weekdays):
                if not 0 <= d <= 6:
                    raise ScheduleValidationError(f"invalid weekday {d} (expected 0-6)")
            updated = copy_day(profile, from_weekday, to_weekdays)
            validate_profile(updated)
            self.storage.save_profile(updated)
            if updated.active:
                self.engine.on_profile_changed()
                self.engine.tick(self._status)
            return updated

    def fallback_preview(self) -> tuple[FallbackResult, datetime | None]:
        with self._lock:
            profile = self.storage.active_profile()
            if profile is None:
                raise ValueError("no active profile")
            result = compress(profile, self.settings.native_slots_per_day,
                              self.settings.native_day_grouping)
            raw = self.storage.get_meta(META_FALLBACK)
            return result, (from_iso(raw) if raw else None)

    # --- stats ---------------------------------------------------------------
    def today_heating(self) -> TodayHeating:
        return self.stats.today(self.now())

    def heating_stats(self, start, end, group_by: StatsGroupBy) -> list[HeatingBucket]:
        if end < start:
            raise ValueError("'to' must not be before 'from'")
        return self.stats.heating_buckets(start, end, group_by, self.now())

    def temperature_history(self, start: datetime, end: datetime) -> list[TempPoint]:
        start, end = self.aware(start), self.aware(end)
        if end < start:
            raise ValueError("'to' must not be before 'from'")
        return self.stats.temperature_history(start, end)

    # --- smart start / presence / settings ------------------------------------
    def smart_start_info(self) -> SmartStartInfo:
        with self._lock:
            indoor = self._status.current_temp if self._status else None
            return self.smart_start.info(self.now(), self.storage.active_profile(), indoor)

    def presence_info(self) -> PresenceInfo:
        return self.presence.info()

    def report_presence(self, member: str, event: PresenceEvent) -> PresenceInfo:
        with self._lock:
            info = self.presence.report(member, event)
            self.engine.tick(self._status)
            return info

    def update_settings(self, **changes: object) -> None:
        with self._lock:
            self.runtime.update(**changes)
            self.presence.evaluate()
            self.engine.tick(self._status)


