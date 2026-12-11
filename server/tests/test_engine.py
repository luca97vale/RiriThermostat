from datetime import datetime, time, timedelta
from zoneinfo import ZoneInfo

import pytest

from riri.clock import FakeClock
from riri.config import Settings
from riri.device.simulator import SimulatedW506
from riri.models import DeviceMode, NativeProgram, OverrideSource, Slot
from riri.schedule.engine import ControlStrategy, ScheduleEngine, SmartStartPlan
from riri.storage import Storage

TZ = ZoneInfo("Europe/Rome")


class SpySim(SimulatedW506):
    def __init__(self, *a, **kw) -> None:
        super().__init__(*a, **kw)
        self.setpoints: list[float] = []

    def set_setpoint(self, temp: float) -> None:
        super().set_setpoint(temp)
        self.setpoints.append(temp)


def settings(**kw) -> Settings:
    return Settings(_env_file=None, api_token="t", **kw)


class Rig:
    def __init__(self, clock: FakeClock, storage: Storage | None = None, smart=None, **kw) -> None:
        self.clock = clock
        self.storage = storage or Storage()
        self.sim = SpySim(clock)
        self.settings = settings(**kw)
        self.smart = smart
        self.engine = ScheduleEngine(self.storage, self.sim, clock, self.settings, smart)

    def poll(self) -> None:
        s = self.sim.read_status()
        self.engine.on_poll(s)
        self.engine.tick(s)

    def advance(self, **kw) -> None:
        self.clock.advance(timedelta(**kw))


@pytest.fixture
def rig(clock: FakeClock) -> Rig:
    r = Rig(clock)
    r.engine.start()
    return r


def test_slot_change_commands_device(rig: Rig) -> None:
    rig.poll()
    assert rig.sim.setpoints == [21.0]
    assert rig.sim.read_status().setpoint == 21.0
    rig.advance(hours=1, minutes=31)  # 08:31
    rig.poll()
    assert rig.sim.setpoints == [21.0, 18.0]
    assert rig.engine.desired() == (18.0, "schedule")


def test_dedup_no_spam(rig: Rig) -> None:
    for _ in range(5):
        rig.poll()
        rig.advance(seconds=30)
    assert rig.sim.setpoints == [21.0]


def test_override_until_next_slot_then_schedule(rig: Rig) -> None:
    rig.poll()
    ov = rig.engine.set_override(23.0, until_next_slot=True)
    assert ov.until == datetime(2026, 1, 5, 8, 30, tzinfo=TZ)
    rig.poll()
    assert rig.sim.setpoints[-1] == 23.0
    assert rig.engine.control_state().target_source == "override"
    rig.advance(hours=1, minutes=31)
    rig.poll()
    assert rig.storage.get_override() is None
    assert rig.sim.setpoints[-1] == 18.0
    assert rig.engine.control_state().target_source == "schedule"


def test_override_minutes_until_and_clear(rig: Rig) -> None:
    rig.engine.set_override(22.0, minutes=10)
    rig.poll()
    assert rig.sim.setpoints[-1] == 22.0
    rig.advance(minutes=11)
    rig.poll()
    assert rig.sim.setpoints[-1] == 21.0
    until = rig.clock.now() + timedelta(hours=1)
    rig.engine.set_override(19.0, until=until)
    rig.poll()
    assert rig.sim.setpoints[-1] == 19.0
    rig.engine.clear_override()
    rig.poll()
    assert rig.sim.setpoints[-1] == 21.0


def test_override_validation(rig: Rig) -> None:
    for kw in ({}, {"until_next_slot": True, "minutes": 5}, {"minutes": 0}):
        with pytest.raises(ValueError):
            rig.engine.set_override(20.0, **kw)
    with pytest.raises(ValueError):
        rig.engine.set_override(4.5, minutes=5)
    with pytest.raises(ValueError):
        rig.engine.set_override(35.5, minutes=5)
    with pytest.raises(ValueError):
        rig.engine.set_override(20.25, minutes=5)
    with pytest.raises(ValueError):
        rig.engine.set_override(20.0, until=rig.clock.now() - timedelta(minutes=1))
    with pytest.raises(ValueError):
        rig.engine.set_override(20.0, minutes=5, source=OverrideSource.PRESENCE)
    ov = rig.engine.set_override(17.0, source=OverrideSource.PRESENCE)
    assert ov.until is None
    rig.advance(days=3)
    assert rig.engine.desired() == (17.0, "override")


def test_external_change_becomes_override(rig: Rig) -> None:
    rig.poll()
    rig.advance(minutes=3)
    rig.sim.set_setpoint(23.0)  # SmartLife / device buttons
    rig.sim.setpoints.clear()
    rig.poll()
    ov = rig.storage.get_override()
    assert ov is not None and ov.source is OverrideSource.EXTERNAL and ov.temp == 23.0
    assert ov.until == datetime(2026, 1, 5, 8, 30, tzinfo=TZ)
    assert [e.kind for e in rig.storage.list_events()] == ["external_override"]
    rig.advance(seconds=30)
    rig.poll()
    assert rig.sim.setpoints == []  # nothing re-sent
    st = rig.engine.control_state()
    assert st.target == 23.0 and st.target_source == "override"
    assert st.override is not None and st.override.source is OverrideSource.EXTERNAL


def test_change_within_poll_interval_not_external(rig: Rig) -> None:
    rig.poll()
    rig.advance(seconds=30)
    rig.sim.set_setpoint(23.0)
    rig.poll()
    assert rig.storage.get_override() is None


def test_power_off_suspends_and_resume(rig: Rig) -> None:
    rig.poll()
    rig.sim.set_power(False)
    rig.advance(minutes=3)
    rig.poll()
    assert rig.engine.suspended
    st = rig.engine.control_state()
    assert st.suspended and st.target is None and st.target_source == "suspended"
    rig.advance(hours=2)
    rig.poll()
    assert rig.sim.setpoints == [21.0]  # no commands while suspended
    rig.engine.resume_control()
    assert not rig.engine.suspended
    assert rig.sim.read_status().power
    rig.poll()
    assert rig.sim.setpoints[-1] == 18.0
    assert not rig.engine.suspended


def test_mode_off_suspends(rig: Rig) -> None:
    rig.poll()
    rig.sim.set_mode(DeviceMode.OFF)
    rig.poll()
    assert rig.engine.suspended


def test_external_manual_in_program_hold_suspends(rig: Rig) -> None:
    rig.poll()
    rig.sim.set_mode(DeviceMode.MANUAL)
    rig.poll()
    assert rig.engine.suspended


def test_manual_strategy_external_program_suspends(clock: FakeClock) -> None:
    r = Rig(clock, control_strategy="manual")
    r.engine.start()
    assert r.sim.read_status().mode is DeviceMode.MANUAL
    r.poll()
    assert r.sim.read_status().setpoint == 21.0
    r.sim.set_mode(DeviceMode.PROGRAM)
    r.poll()
    assert r.engine.suspended
    assert r.engine.control_state().strategy is ControlStrategy.MANUAL


def test_manual_strategy_shutdown_restores_program(clock: FakeClock) -> None:
    r = Rig(clock, control_strategy="manual")
    r.engine.start()
    r.engine.shutdown()
    assert r.sim.read_status().mode is DeviceMode.PROGRAM
    # program_hold shutdown leaves the mode alone
    r2 = Rig(clock)
    r2.engine.start()
    r2.engine.shutdown()
    assert r2.sim.read_status().mode is DeviceMode.PROGRAM


def test_program_hold_reapplied_after_native_boundary(clock: FakeClock) -> None:
    r = Rig(clock)
    prof = r.storage.active_profile()
    assert prof is not None
    prof.days = {d: [Slot(time(0, 0), 20.0)] for d in range(7)}
    r.storage.save_profile(prof)
    r.engine.start()
    native = NativeProgram(days=[[Slot(time(0, 0), 15.0), Slot(time(9, 0), 16.0)]
                                 for _ in range(7)])
    r.sim.write_native_program(native)
    r.engine._native = native
    r.poll()
    assert r.sim.setpoints == [20.0]
    r.advance(hours=1, minutes=30)  # 08:30, hold still valid
    r.poll()
    assert r.sim.setpoints == [20.0]
    r.advance(minutes=31)  # 09:01, hold expired: device back to native 16
    s = r.sim.read_status()
    assert s.setpoint == 16.0
    r.engine.on_poll(s)
    assert r.storage.get_override() is None  # not mistaken for an external change
    r.engine.tick(s)
    assert r.sim.setpoints == [20.0, 20.0]
    assert r.sim.read_status().setpoint == 20.0
    r.poll()
    assert r.sim.setpoints == [20.0, 20.0]


def test_device_failure_is_retried(rig: Rig) -> None:
    rig.sim.fail_next(1)
    rig.engine.tick(None)  # must not raise even though set_setpoint fails
    assert rig.sim.setpoints == []
    assert rig.engine.desired() == (21.0, "schedule")
    rig.advance(seconds=30)
    rig.engine.tick(None)
    assert rig.sim.setpoints == [21.0]


def test_start_failure_retried_on_tick(clock: FakeClock) -> None:
    r = Rig(clock)
    r.sim.set_mode(DeviceMode.MANUAL)
    r.sim.fail_next(1)
    r.engine.start()  # read_status fails
    s = r.sim.read_status()
    r.engine.on_poll(s)
    assert not r.engine.suspended  # mode mismatch tolerated while pending
    r.engine.tick(s)
    assert r.sim.read_status().mode is DeviceMode.PROGRAM


def test_restart_keeps_suspension_and_dedup(clock: FakeClock) -> None:
    r = Rig(clock)
    r.engine.start()
    r.poll()
    r.sim.set_power(False)
    r.advance(minutes=3)
    r.poll()
    assert r.engine.suspended
    again = ScheduleEngine(r.storage, r.sim, clock, r.settings)
    assert again.suspended
    again.start()
    assert not r.sim.read_status().power  # respected
    again.resume_control()
    assert not again.suspended
    # last commanded value survives restart: no duplicate command
    r3 = ScheduleEngine(r.storage, r.sim, clock, r.settings)
    r.sim.setpoints.clear()
    r3.tick(None)
    assert r.sim.setpoints == [21.0]  # resume forgot it, so one command
    r4 = ScheduleEngine(r.storage, r.sim, clock, r.settings)
    r4.tick(None)
    assert r.sim.setpoints == [21.0]


def test_fallback_written_at_start_and_on_profile_change(rig: Rig) -> None:
    assert rig.storage.get_meta("fallback_written_at") is not None
    assert rig.sim.read_native_program() is not None
    first = rig.storage.get_meta("fallback_written_at")
    prof = rig.storage.active_profile()
    assert prof is not None
    prof.days = {d: [Slot(time(0, 0), 19.0)] for d in range(7)}
    rig.storage.save_profile(prof)
    rig.advance(minutes=5)
    rig.engine.on_profile_changed()
    prog = rig.sim.read_native_program()
    assert prog is not None and prog.days[0] == [Slot(time(0, 0), 19.0)]
    assert rig.storage.get_meta("fallback_written_at") != first


def test_fallback_not_recorded_on_failure_then_retried(clock: FakeClock) -> None:
    r = Rig(clock)
    r.sim.fail_next(1)
    r.engine.write_fallback()
    assert r.storage.get_meta("fallback_written_at") is None
    r.engine.tick(None)
    assert r.storage.get_meta("fallback_written_at") is not None


def test_smart_start_plan_used(clock: FakeClock) -> None:
    class Planner:
        def plan(self, now, profile, indoor):
            return SmartStartPlan(now - timedelta(minutes=5), 21.5, now + timedelta(minutes=30))

    r = Rig(clock, smart=Planner())
    r.engine.start()
    assert r.engine.desired() == (21.5, "smart_start")
    r.poll()
    assert r.sim.setpoints == [21.5]
    r.engine.set_override(19.0, minutes=60)
    assert r.engine.desired() == (19.0, "override")  # override beats smart start


def test_control_state_next_slot(rig: Rig) -> None:
    st = rig.engine.control_state()
    assert st.target == 21.0 and st.target_source == "schedule"
    assert st.next_slot_at == datetime(2026, 1, 5, 8, 30, tzinfo=TZ)
    assert st.next_slot_temp == 18.0
    assert st.strategy is ControlStrategy.PROGRAM_HOLD and not st.suspended
    assert st.override is None


def test_resume_control_clears_external_override_only(rig: Rig) -> None:
    rig.poll()
    rig.advance(minutes=3)
    rig.sim.set_setpoint(23.0)
    rig.poll()
    ov = rig.storage.get_override()
    assert ov is not None and ov.source is OverrideSource.EXTERNAL
    rig.engine.resume_control()
    assert rig.storage.get_override() is None
    rig.engine.set_override(22.0, minutes=60)
    rig.engine.resume_control()
    kept = rig.storage.get_override()
    assert kept is not None and kept.source is OverrideSource.APP
