"""Presence: per-member home/away state and the all-away override."""

from __future__ import annotations

import asyncio
import logging
import sys
from collections.abc import Awaitable, Callable
from contextlib import AbstractContextManager
from dataclasses import dataclass
from datetime import datetime
from enum import StrEnum

from riri.clock import Clock
from riri.models import OverrideSource
from riri.runtime_settings import RuntimeSettings
from riri.schedule.engine import ScheduleEngine
from riri.storage import Storage

log = logging.getLogger(__name__)

PING_INTERVAL_SECONDS = 60
MISSES_BEFORE_AWAY = 3
TEMP_EPS = 0.01


class PresenceState(StrEnum):
    HOME = "HOME"
    AWAY = "AWAY"
    UNKNOWN = "UNKNOWN"


class PresenceEvent(StrEnum):
    ENTER = "ENTER"
    EXIT = "EXIT"
    APPROACH = "APPROACH"


@dataclass(frozen=True, slots=True)
class MemberInfo:
    name: str
    state: PresenceState
    updated_at: datetime | None
    source: str | None


@dataclass(frozen=True, slots=True)
class PresenceInfo:
    """Mirror of the GraphQL PresenceInfo."""

    enabled: bool
    away_temp: float
    all_away: bool
    members: list[MemberInfo]
    home_latitude: float | None
    home_longitude: float | None
    exit_radius_meters: int
    enter_radius_meters: int


PingFn = Callable[[str], Awaitable[bool]]
SleepFn = Callable[[float], Awaitable[None]]


async def system_ping(host: str) -> bool:
    """One ICMP echo via the OS `ping` command."""
    args = (["ping", "-n", "1", "-w", "1000", host] if sys.platform == "win32"
            else ["ping", "-c", "1", "-W", "1", host])
    try:
        proc = await asyncio.create_subprocess_exec(
            *args, stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL)
        return await proc.wait() == 0
    except OSError:
        return False


class PresenceManager:
    def __init__(self, storage: Storage, engine: ScheduleEngine, runtime: RuntimeSettings,
                 clock: Clock, ping: PingFn = system_ping,
                 sleep: SleepFn = asyncio.sleep) -> None:
        self._storage = storage
        self._engine = engine
        self._runtime = runtime
        self._clock = clock
        self._ping = ping
        self._sleep = sleep
        self._misses: dict[str, int] = {}
        self.apply_lock: AbstractContextManager[object] | None = None

    @property
    def members(self) -> list[str]:
        return self._runtime.settings.members

    def state(self, member: str) -> PresenceState:
        row = self._storage.get_presence(member)
        return PresenceState(row.state) if row else PresenceState.UNKNOWN

    def all_away(self) -> bool:
        members = self.members
        return bool(members) and all(self.state(m) is PresenceState.AWAY for m in members)

    def _set(self, member: str, state: PresenceState, source: str) -> bool:
        """Persist a state; True if it changed."""
        changed = self.state(member) is not state
        self._storage.set_presence(member, str(state), self._clock.now(), source)
        return changed

    def report(self, member: str, event: PresenceEvent | str) -> PresenceInfo:
        """Geofence event. APPROACH counts as HOME so the schedule resumes and pre-heat can run."""
        if member not in self.members:
            raise ValueError(f"unknown presence member: {member!r}")
        ev = PresenceEvent(event)
        state = PresenceState.AWAY if ev is PresenceEvent.EXIT else PresenceState.HOME
        self._set(member, state, "geofence")
        self._storage.add_event(self._clock.now(), "presence", {
            "member": member, "event": str(ev), "source": "geofence"})
        self.evaluate()
        return self.info()

    def evaluate(self) -> None:
        """Apply the all-away rule to the engine override."""
        away_temp = self._runtime.away_temp
        ov = self._storage.get_override()
        presence_ov = ov is not None and ov.source is OverrideSource.PRESENCE
        if not self._runtime.presence_enabled:
            if presence_ov:
                self._engine.clear_override()
            return
        if self.all_away():
            if presence_ov and ov is not None and abs(ov.temp - away_temp) <= TEMP_EPS:
                return
            self._engine.set_override(away_temp, source=OverrideSource.PRESENCE)
        elif any(self.state(m) is PresenceState.HOME for m in self.members):
            if presence_ov:
                self._engine.clear_override()

    # --- Wi-Fi ping ----------------------------------------------------------
    async def ping_once(self) -> None:
        results: dict[str, bool] = {}
        for member, host in self._runtime.settings.ping_targets.items():
            if member in self.members:
                results[member] = await self._ping(host)  # I/O, no lock held
        if self.apply_lock is None:
            self.apply_ping_results(results)
        else:
            await asyncio.to_thread(self._apply_locked, results)

    def _apply_locked(self, results: dict[str, bool]) -> None:
        with self.apply_lock:  # type: ignore[union-attr]
            self.apply_ping_results(results)

    def apply_ping_results(self, results: dict[str, bool]) -> None:
        """Update member states from ping results and evaluate (mutates storage/engine)."""
        changed = False
        for member, alive in results.items():
            if alive:
                self._misses[member] = 0
                if self.state(member) is not PresenceState.HOME:
                    changed |= self._set(member, PresenceState.HOME, "wifi")
            else:
                self._misses[member] = self._misses.get(member, 0) + 1
                if (self._misses[member] >= MISSES_BEFORE_AWAY
                        and self.state(member) is not PresenceState.AWAY):
                    changed |= self._set(member, PresenceState.AWAY, "wifi")
        if changed:
            self.evaluate()

    async def ping_loop(self) -> None:
        """Ping configured phones every 60 s until cancelled."""
        if not self._runtime.settings.ping_targets:
            return
        while True:
            try:
                await self.ping_once()
            except Exception:
                log.exception("presence ping round failed")
            await self._sleep(PING_INTERVAL_SECONDS)

    # --- API -----------------------------------------------------------------
    def info(self) -> PresenceInfo:
        s = self._runtime.settings
        members = []
        for name in self.members:
            row = self._storage.get_presence(name)
            members.append(MemberInfo(
                name, PresenceState(row.state) if row else PresenceState.UNKNOWN,
                row.updated_at if row else None, row.source if row else None))
        return PresenceInfo(
            enabled=self._runtime.presence_enabled, away_temp=self._runtime.away_temp,
            all_away=self.all_away(), members=members, home_latitude=s.latitude,
            home_longitude=s.longitude, exit_radius_meters=s.exit_radius_m,
            enter_radius_meters=s.enter_radius_m)
