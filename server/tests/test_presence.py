import asyncio
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import pytest

from riri.clock import FakeClock
from riri.config import Settings
from riri.device.simulator import SimulatedW506
from riri.models import OverrideSource
from riri.presence import PresenceEvent, PresenceManager, PresenceState
from riri.runtime_settings import RuntimeSettings
from riri.schedule.engine import ScheduleEngine
from riri.storage import Storage

TZ = ZoneInfo("Europe/Rome")


class Rig:
    def __init__(self, ping=None, **kw) -> None:
        kw.setdefault("presence_enabled", True)
        kw.setdefault("presence_members", "anna,marco")
        self.clock = FakeClock(datetime(2026, 1, 5, 9, 0, tzinfo=TZ))
        self.storage = Storage()
        self.settings = Settings(_env_file=None, api_token="t", **kw)
        self.rt = RuntimeSettings(self.settings, self.storage)
        self.engine = ScheduleEngine(self.storage, SimulatedW506(self.clock), self.clock,
                                     self.settings)
        self.sleeps: list[float] = []

        async def sleep(sec: float) -> None:
            self.sleeps.append(sec)
            if len(self.sleeps) >= self.max_sleeps:
                raise asyncio.CancelledError

        self.max_sleeps = 1
        args = {"ping": ping} if ping else {}
        self.pm = PresenceManager(self.storage, self.engine, self.rt, self.clock,
                                  sleep=sleep, **args)

    def override(self):
        return self.storage.get_override()


def test_initial_state_unknown() -> None:
    r = Rig()
    info = r.pm.info()
    assert [m.state for m in info.members] == [PresenceState.UNKNOWN] * 2
    assert not info.all_away and info.enabled and info.away_temp == 17.0
    assert info.exit_radius_meters == 5000 and info.enter_radius_meters == 1000


def test_transitions_and_all_away_override() -> None:
    r = Rig()
    r.pm.report("anna", PresenceEvent.EXIT)
    assert r.override() is None  # marco unknown
    info = r.pm.report("marco", "EXIT")
    assert info.all_away
    ov = r.override()
    assert ov is not None and ov.source is OverrideSource.PRESENCE
    assert ov.temp == 17.0 and ov.until is None
    anna = next(m for m in info.members if m.name == "anna")
    assert anna.state is PresenceState.AWAY and anna.source == "geofence"
    assert anna.updated_at == r.clock.now()


def test_enter_clears_presence_override() -> None:
    r = Rig()
    r.pm.report("anna", PresenceEvent.EXIT)
    r.pm.report("marco", PresenceEvent.EXIT)
    r.pm.report("anna", PresenceEvent.ENTER)
    assert r.override() is None
    assert r.pm.state("anna") is PresenceState.HOME


def test_approach_counts_as_home() -> None:
    r = Rig()
    r.pm.report("anna", PresenceEvent.EXIT)
    r.pm.report("marco", PresenceEvent.EXIT)
    r.pm.report("marco", PresenceEvent.APPROACH)
    assert r.pm.state("marco") is PresenceState.HOME
    assert r.override() is None


def test_home_does_not_clear_non_presence_override() -> None:
    r = Rig()
    r.engine.set_override(23.0, minutes=60)
    r.pm.report("anna", PresenceEvent.ENTER)
    ov = r.override()
    assert ov is not None and ov.source is OverrideSource.APP


def test_away_override_not_rewritten_when_unchanged_but_updated_on_temp_change() -> None:
    r = Rig()
    r.pm.report("anna", PresenceEvent.EXIT)
    r.pm.report("marco", PresenceEvent.EXIT)
    first = r.override()
    r.clock.advance(timedelta(minutes=5))
    r.pm.evaluate()
    assert r.override() == first
    r.rt.update(away_temp=15.0)
    r.pm.evaluate()
    ov = r.override()
    assert ov is not None and ov.temp == 15.0


def test_disabled_has_no_effect_and_clears_presence_override() -> None:
    r = Rig(presence_enabled=False)
    r.pm.report("anna", PresenceEvent.EXIT)
    r.pm.report("marco", PresenceEvent.EXIT)
    assert r.override() is None
    r.rt.update(presence_enabled=True)
    r.pm.evaluate()
    assert r.override() is not None
    r.rt.update(presence_enabled=False)
    r.pm.evaluate()
    assert r.override() is None


def test_unknown_member_raises() -> None:
    r = Rig()
    with pytest.raises(ValueError):
        r.pm.report("ghost", PresenceEvent.ENTER)
    assert r.storage.list_presence() == []


def test_no_members_never_all_away() -> None:
    r = Rig(presence_members="")
    assert not r.pm.all_away()
    r.pm.evaluate()
    assert r.override() is None


class FakePing:
    def __init__(self) -> None:
        self.up: dict[str, bool] = {}
        self.calls: list[str] = []

    async def __call__(self, host: str) -> bool:
        self.calls.append(host)
        return self.up.get(host, False)


async def test_ping_three_misses_before_away_and_return() -> None:
    ping = FakePing()
    r = Rig(ping=ping, presence_ping="anna=10.0.0.2,marco=10.0.0.3")
    ping.up = {"10.0.0.2": True, "10.0.0.3": True}
    await r.pm.ping_once()
    assert r.pm.state("anna") is PresenceState.HOME
    assert r.pm.info().members[0].source == "wifi"
    ping.up = {"10.0.0.2": False, "10.0.0.3": False}
    await r.pm.ping_once()
    await r.pm.ping_once()
    assert r.pm.state("anna") is PresenceState.HOME  # only 2 misses
    assert r.override() is None
    await r.pm.ping_once()
    assert r.pm.state("anna") is PresenceState.AWAY
    ov = r.override()
    assert ov is not None and ov.source is OverrideSource.PRESENCE
    ping.up = {"10.0.0.2": True}
    await r.pm.ping_once()
    assert r.pm.state("anna") is PresenceState.HOME
    assert r.override() is None


async def test_ping_miss_counter_resets_on_success() -> None:
    ping = FakePing()
    r = Rig(ping=ping, presence_ping="anna=10.0.0.2")
    ping.up = {"10.0.0.2": True}
    await r.pm.ping_once()
    ping.up = {}
    await r.pm.ping_once()
    await r.pm.ping_once()
    ping.up = {"10.0.0.2": True}
    await r.pm.ping_once()
    ping.up = {}
    await r.pm.ping_once()
    await r.pm.ping_once()
    assert r.pm.state("anna") is PresenceState.HOME


async def test_ping_loop_uses_injected_sleep_and_survives_errors() -> None:
    calls = 0

    async def flaky(host: str) -> bool:
        nonlocal calls
        calls += 1
        if calls == 1:
            raise RuntimeError("boom")
        return True

    r = Rig(ping=flaky, presence_ping="anna=10.0.0.2")
    r.max_sleeps = 3
    with pytest.raises(asyncio.CancelledError):
        await r.pm.ping_loop()
    assert r.sleeps == [60, 60, 60]
    assert r.pm.state("anna") is PresenceState.HOME


async def test_ping_loop_without_targets_returns() -> None:
    r = Rig()
    await r.pm.ping_loop()
    assert r.sleeps == []
