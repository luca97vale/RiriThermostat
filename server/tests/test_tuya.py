from typing import Any

import pytest

from riri.clock import FakeClock
from riri.config import TuyaDpMap
from riri.device.base import DeviceUnavailable
from riri.device.tuya import TuyaAdapter
from riri.models import DeviceMode, NativeProgram


class FakeTuya:
    def __init__(self) -> None:
        self.dps: dict[str, Any] = {
            "1": True, "2": 215, "3": 198, "4": "manual", "6": False,
            "102": True, "104": False,
        }
        self.sets: list[tuple[Any, Any]] = []
        self.reply: dict[str, Any] | None = None
        self.raises: Exception | None = None

    def status(self) -> dict[str, Any]:
        if self.raises:
            raise self.raises
        return self.reply if self.reply is not None else {"dps": dict(self.dps)}

    def set_value(self, index: Any, value: Any) -> dict[str, Any] | None:
        if self.raises:
            raise self.raises
        self.sets.append((index, value))
        return self.reply

    # real tinytuya returns the status dict on set; None is acceptable too


@pytest.fixture
def fake() -> FakeTuya:
    return FakeTuya()


@pytest.fixture
def adapter(fake: FakeTuya, clock: FakeClock) -> TuyaAdapter:
    return TuyaAdapter(clock, TuyaDpMap(), device=fake)


def test_read_status_scales(adapter: TuyaAdapter, clock: FakeClock) -> None:
    s = adapter.read_status()
    assert s.current_temp == 19.8 and s.setpoint == 21.5
    assert s.heating and s.power and not s.child_lock and not s.battery_low
    assert s.mode is DeviceMode.MANUAL and s.read_at == clock.now()


def test_mode_mapping(adapter: TuyaAdapter, fake: FakeTuya) -> None:
    fake.dps["4"] = "program"
    assert adapter.read_status().mode is DeviceMode.PROGRAM
    fake.dps["1"] = False
    assert adapter.read_status().mode is DeviceMode.OFF


def test_partial_update_uses_cache(adapter: TuyaAdapter, fake: FakeTuya) -> None:
    adapter.read_status()
    fake.reply = {"dps": {"3": 200}}
    s = adapter.read_status()
    assert s.current_temp == 20.0 and s.setpoint == 21.5


def test_writes(adapter: TuyaAdapter, fake: FakeTuya) -> None:
    adapter.set_setpoint(20.5)
    adapter.set_power(False)
    adapter.set_child_lock(True)
    adapter.set_mode(DeviceMode.PROGRAM)
    adapter.set_mode(DeviceMode.MANUAL)
    adapter.set_mode(DeviceMode.OFF)
    assert fake.sets == [(2, 205), (1, False), (6, True), (4, "program"), (4, "manual"),
                         (1, False)]


def test_custom_dp_map(clock: FakeClock) -> None:
    f = FakeTuya()
    f.dps = {"16": 220, "24": 180, "1": True, "4": "auto"}
    a = TuyaAdapter(clock, TuyaDpMap(setpoint=16, current_temp=24,
                                     mode_values={"manual": "m", "program": "auto"}), device=f)
    s = a.read_status()
    assert s.setpoint == 22.0 and s.current_temp == 18.0 and s.mode is DeviceMode.PROGRAM
    a.set_setpoint(19.0)
    assert f.sets == [(16, 190)]


@pytest.mark.parametrize("exc", [TimeoutError("t"), OSError("down")])
def test_exceptions_become_unavailable(
    adapter: TuyaAdapter, fake: FakeTuya, exc: Exception
) -> None:
    fake.raises = exc
    with pytest.raises(DeviceUnavailable):
        adapter.read_status()
    with pytest.raises(DeviceUnavailable):
        adapter.set_setpoint(20.0)


def test_error_replies(adapter: TuyaAdapter, fake: FakeTuya) -> None:
    fake.reply = {"Error": "Network Error: Unable to Connect", "Err": "901"}
    with pytest.raises(DeviceUnavailable):
        adapter.read_status()
    with pytest.raises(DeviceUnavailable):
        adapter.set_power(True)


def test_missing_data(adapter: TuyaAdapter, fake: FakeTuya) -> None:
    fake.reply = {"dps": {"1": True}}
    with pytest.raises(DeviceUnavailable):
        adapter.read_status()
    fake.reply = {"foo": 1}
    with pytest.raises(DeviceUnavailable):
        adapter.read_status()


def test_native_program_stub(adapter: TuyaAdapter, fake: FakeTuya,
                             caplog: pytest.LogCaptureFixture) -> None:
    assert adapter.write_native_program(NativeProgram()) is False
    assert adapter.read_native_program() is None
    assert fake.sets == []
    assert "not written" in caplog.text


def test_requires_credentials(clock: FakeClock) -> None:
    with pytest.raises(ValueError):
        TuyaAdapter(clock, TuyaDpMap())
