from datetime import datetime, time, timedelta

import pytest
from pydantic import ValidationError

from riri.clock import FakeClock, SystemClock
from riri.config import Settings
from riri.models import DeviceMode, Override, OverrideSource, Profile, Slot
from riri.storage import Storage


def test_fake_clock_advance(clock: FakeClock) -> None:
    start = clock.now()
    clock.advance(timedelta(minutes=5))
    assert clock.now() - start == timedelta(minutes=5)


def test_system_clock_tz_aware() -> None:
    assert SystemClock("Europe/Rome").now().tzinfo is not None


def test_settings_requires_token(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("API_TOKEN", raising=False)
    with pytest.raises(ValidationError):
        Settings(_env_file=None)
    with pytest.raises(ValidationError):
        Settings(_env_file=None, api_token="  ")


def test_settings_defaults_and_env(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("API_TOKEN", "t")
    monkeypatch.setenv("PRESENCE_MEMBERS", "luca, anna")
    monkeypatch.setenv("PRESENCE_PING", "luca=10.0.0.5,anna=10.0.0.6")
    monkeypatch.setenv("TUYA_DP_MAP", '{"setpoint": 16}')
    s = Settings(_env_file=None)
    assert s.device == "simulator" and s.poll_interval_seconds == 120
    assert s.control_strategy == "program_hold" and s.native_day_grouping == "7"
    assert s.members == ["luca", "anna"]
    assert s.ping_targets == {"luca": "10.0.0.5", "anna": "10.0.0.6"}
    assert s.tuya_dp_map.setpoint == 16 and s.tuya_dp_map.current_temp == 3
    assert s.tuya_dp_map.mode_values["program"] == "program"
    assert s.latitude is None and s.away_temp == 17.0


@pytest.fixture
def db() -> Storage:
    return Storage(":memory:")


def test_seed_profile(db: Storage) -> None:
    profiles = db.list_profiles()
    assert len(profiles) == 1
    p = db.active_profile()
    assert p is not None and p.name == "Normale" and p.active
    assert p.days[0][0] == Slot(time(6, 30), 21.0)
    assert [s.temp for s in p.days[4]] == [21.0, 18.0, 21.0, 17.0]
    assert p.days[5] == [Slot(time(8, 0), 21.0), Slot(time(23, 0), 17.0)]
    assert sorted(p.days) == list(range(7))


def test_seed_only_once(tmp_path) -> None:
    path = tmp_path / "r.sqlite3"
    Storage(path).close()
    s2 = Storage(path)
    assert len(s2.list_profiles()) == 1


def test_profile_crud(db: Storage) -> None:
    p = Profile("p2", "Smart", False, {d: [Slot(time(7, 5), 20.5)] for d in range(7)})
    db.save_profile(p)
    assert db.get_profile("p2") == p
    assert not db.delete_profile(db.active_profile().id)  # type: ignore[union-attr]
    assert db.set_active_profile("p2")
    assert db.active_profile().id == "p2"  # type: ignore[union-attr]
    assert not db.set_active_profile("nope")
    assert db.delete_profile("normale")
    assert db.get_profile("normale") is None


def test_samples_and_intervals(db: Storage, clock: FakeClock) -> None:
    t0 = clock.now()
    db.add_sample(t0, 19.5, 21.0, True, True, DeviceMode.PROGRAM)
    last = db.last_sample()
    assert last is not None and last.at == t0 and last.heating and last.mode is DeviceMode.PROGRAM
    iid = db.open_interval(t0)
    assert db.get_open_interval().id == iid  # type: ignore[union-attr]
    db.close_interval(iid, t0 + timedelta(hours=1))
    assert db.get_open_interval() is None
    assert len(db.intervals_between(t0 - timedelta(hours=1), t0 + timedelta(minutes=1))) == 1
    assert db.intervals_between(t0 + timedelta(hours=2), t0 + timedelta(hours=3)) == []
    assert len(db.samples_between(t0, t0 + timedelta(seconds=1))) == 1


def test_events_override_presence_kv(db: Storage, clock: FakeClock) -> None:
    now = clock.now()
    db.add_event(now, "external_change", {"setpoint": 22.0})
    assert db.list_events("external_change")[0].payload == {"setpoint": 22.0}

    assert db.get_override() is None
    ov = Override(22.0, now + timedelta(hours=1), OverrideSource.APP, now)
    db.set_override(ov)
    assert db.get_override() == ov
    db.set_override(Override(17.0, None, OverrideSource.PRESENCE, now))
    assert db.get_override().until is None  # type: ignore[union-attr]
    db.clear_override()
    assert db.get_override() is None

    db.set_presence("luca", "HOME", now, "geofence")
    db.set_presence("luca", "AWAY", now, "wifi")
    assert db.get_presence("luca").state == "AWAY"  # type: ignore[union-attr]
    assert len(db.list_presence()) == 1

    db.add_warmup(now, 17.0, 21.0, 5.0, 1.2)
    assert db.list_warmups()[0].rate == 1.2

    db.set_setting("away_temp", "16.5")
    db.set_setting("away_temp", "16")
    assert db.all_settings() == {"away_temp": "16"}
    assert db.get_meta("x") is None
    db.set_meta("fallback_written_at", "now")
    assert db.get_meta("fallback_written_at") == "now"


def test_naive_datetime_rejected(db: Storage) -> None:
    with pytest.raises(ValueError):
        db.add_event(datetime(2026, 1, 1), "x")


def test_tuya_dp_map_parsed_from_env_json(monkeypatch) -> None:
    monkeypatch.setenv("TUYA_DP_MAP", '{"setpoint": 16, "temp_scale": 1, '
                       '"mode_values": {"manual": "hand", "program": "auto"}}')
    s = Settings(_env_file=None, api_token="t")
    assert s.tuya_dp_map.setpoint == 16 and s.tuya_dp_map.temp_scale == 1
    assert s.tuya_dp_map.mode_values == {"manual": "hand", "program": "auto"}
    assert s.tuya_dp_map.power == 1  # untouched default


_OPTIONAL_ENV = (
    "API_TOKEN", "LATITUDE", "LONGITUDE", "TUYA_DEVICE_ID", "TUYA_IP", "TUYA_LOCAL_KEY",
    "TUYA_DP_MAP",
)


def _clear_env(monkeypatch: pytest.MonkeyPatch) -> None:
    for name in _OPTIONAL_ENV:
        monkeypatch.delenv(name, raising=False)


def test_settings_empty_optional_env_is_none(monkeypatch: pytest.MonkeyPatch) -> None:
    _clear_env(monkeypatch)
    monkeypatch.setenv("API_TOKEN", "t")
    for name in ("LATITUDE", "LONGITUDE", "TUYA_DEVICE_ID", "TUYA_IP", "TUYA_LOCAL_KEY"):
        monkeypatch.setenv(name, "")
    s = Settings(_env_file=None)
    assert s.latitude is None and s.longitude is None
    assert s.tuya_device_id is None and s.tuya_ip is None and s.tuya_local_key is None


def test_settings_whitespace_optional_is_none(monkeypatch: pytest.MonkeyPatch) -> None:
    _clear_env(monkeypatch)
    monkeypatch.setenv("API_TOKEN", "t")
    monkeypatch.setenv("LATITUDE", "  ")
    monkeypatch.setenv("TUYA_IP", " ")
    s = Settings(_env_file=None)
    assert s.latitude is None and s.tuya_ip is None


def test_settings_empty_tuya_dp_map_uses_default(monkeypatch: pytest.MonkeyPatch) -> None:
    _clear_env(monkeypatch)
    monkeypatch.setenv("API_TOKEN", "t")
    monkeypatch.setenv("TUYA_DP_MAP", "")
    s = Settings(_env_file=None)
    assert s.tuya_dp_map.setpoint == 2


def test_settings_valid_optional_values_parse(monkeypatch: pytest.MonkeyPatch) -> None:
    _clear_env(monkeypatch)
    monkeypatch.setenv("API_TOKEN", "t")
    monkeypatch.setenv("LATITUDE", "45.46")
    monkeypatch.setenv("LONGITUDE", "9.19")
    monkeypatch.setenv("TUYA_IP", "192.168.1.9")
    s = Settings(_env_file=None)
    assert s.latitude == 45.46 and s.longitude == 9.19 and s.tuya_ip == "192.168.1.9"


def test_settings_empty_api_token_still_fails(monkeypatch: pytest.MonkeyPatch) -> None:
    _clear_env(monkeypatch)
    monkeypatch.setenv("API_TOKEN", "")
    with pytest.raises(ValidationError):
        Settings(_env_file=None)


def test_env_example_loads_verbatim(monkeypatch: pytest.MonkeyPatch) -> None:
    from pathlib import Path

    _clear_env(monkeypatch)
    example = Path(__file__).resolve().parent.parent / ".env.example"
    s = Settings(_env_file=example)
    assert s.api_token == "change-me"
    assert s.latitude is None and s.longitude is None
    assert s.tuya_device_id is None and s.tuya_ip is None and s.tuya_local_key is None
    assert s.tuya_dp_map.setpoint == 2
