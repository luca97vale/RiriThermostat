from datetime import time, timedelta

import pytest

from riri.clock import FakeClock
from riri.device.base import DeviceUnavailable
from riri.device.simulator import SimulatedW506, native_next_boundary
from riri.models import DeviceMode, NativeProgram, Slot


def program(*slots: Slot) -> NativeProgram:
    return NativeProgram(days=[list(slots) for _ in range(7)])


def make(clock: FakeClock, **kw) -> SimulatedW506:
    sim = SimulatedW506(clock, **kw)
    sim.write_native_program(program(Slot(time(0, 0), 15.0), Slot(time(8, 0), 21.0)))
    return sim


def test_warms_up_when_setpoint_above_temp(clock: FakeClock) -> None:
    sim = make(clock, outdoor=8.0)
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_setpoint(21.0)
    assert sim.read_status().heating
    clock.advance(timedelta(hours=1))
    s = sim.read_status()
    assert 19.0 < s.current_temp < 19.6  # ~ +1.5*(1-10/40)=1.1 C
    clock.advance(timedelta(hours=4))
    assert sim.read_status().current_temp > 20.5


def test_hysteresis_and_decay(clock: FakeClock) -> None:
    sim = make(clock, outdoor=8.0)
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_setpoint(18.0)
    assert not sim.read_status().heating  # 18.0 not < 17.75
    sim.set_room_temp(17.7)
    assert sim.read_status().heating
    sim.set_room_temp(18.1)
    assert sim.read_status().heating  # inside band keeps state
    sim.set_room_temp(18.25)
    assert not sim.read_status().heating
    sim.set_room_temp(18.0)
    assert not sim.read_status().heating
    clock.advance(timedelta(hours=10))
    assert 17.6 <= sim.read_status().current_temp <= 18.3  # regulated within the band


def test_cools_toward_outdoor(clock: FakeClock) -> None:
    sim = make(clock, outdoor=8.0, start_temp=20.0)
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_setpoint(5.0)
    clock.advance(timedelta(hours=24))
    t = sim.read_status().current_temp
    assert 8.0 < t < 10.0


def test_speed_acceleration(clock: FakeClock) -> None:
    sim = make(clock, speed=60.0)
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_setpoint(25.0)
    clock.advance(timedelta(minutes=1))  # = 1 simulated hour
    assert 18.9 < sim.read_status().current_temp < 19.3


def test_off_never_heats(clock: FakeClock) -> None:
    sim = make(clock)
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_setpoint(25.0)
    sim.set_mode(DeviceMode.OFF)
    clock.advance(timedelta(hours=3))
    s = sim.read_status()
    assert not s.heating and s.current_temp < 18.0 and s.mode is DeviceMode.OFF
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_power(False)
    assert not sim.read_status().heating


def test_program_mode_follows_native_program(clock: FakeClock) -> None:
    sim = make(clock)  # Monday 07:00, program says 15 until 08:00
    assert sim.read_status().setpoint == 15.0
    clock.advance(timedelta(hours=1, minutes=1))
    assert sim.read_status().setpoint == 21.0


def test_hold_expires_at_native_boundary(clock: FakeClock) -> None:
    sim = make(clock)
    sim.set_setpoint(22.0)  # hold in PROGRAM mode
    assert sim.read_status().setpoint == 22.0
    clock.advance(timedelta(minutes=59))
    assert sim.read_status().setpoint == 22.0
    clock.advance(timedelta(minutes=2))  # past 08:00
    assert sim.read_status().setpoint == 21.0
    assert sim.read_status().mode is DeviceMode.PROGRAM


def test_set_mode_program_clears_hold(clock: FakeClock) -> None:
    sim = make(clock)
    sim.set_setpoint(22.0)
    sim.set_mode(DeviceMode.PROGRAM)
    assert sim.read_status().setpoint == 15.0


def test_manual_keeps_setpoint_across_boundary(clock: FakeClock) -> None:
    sim = make(clock)
    sim.set_mode(DeviceMode.MANUAL)
    sim.set_setpoint(19.5)
    clock.advance(timedelta(hours=3))
    assert sim.read_status().setpoint == 19.5


def test_native_program_roundtrip_and_boundary(clock: FakeClock) -> None:
    sim = make(clock)
    prog = sim.read_native_program()
    assert prog is not None and prog.days[0][1] == Slot(time(8, 0), 21.0)
    b = native_next_boundary(prog, clock.now() + timedelta(hours=2))
    assert b is not None and (b.weekday(), b.hour) == (1, 0)


def test_fail_next_and_validation(clock: FakeClock) -> None:
    sim = make(clock)
    sim.fail_next(2)
    with pytest.raises(DeviceUnavailable):
        sim.read_status()
    with pytest.raises(DeviceUnavailable):
        sim.set_setpoint(20.0)
    sim.read_status()
    with pytest.raises(ValueError):
        sim.set_setpoint(40.0)


def test_child_lock_and_battery(clock: FakeClock) -> None:
    sim = make(clock)
    sim.set_child_lock(True)
    sim.set_battery_low(True)
    s = sim.read_status()
    assert s.child_lock and s.battery_low
