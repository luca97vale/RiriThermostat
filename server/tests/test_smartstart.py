from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import httpx

from riri.clock import FakeClock
from riri.config import Settings
from riri.models import DeviceMode
from riri.runtime_settings import RuntimeSettings
from riri.smartstart import SmartStart, fit_model
from riri.storage import Storage, WarmupRow
from riri.weather import OpenMeteoClient

TZ = ZoneInfo("Europe/Rome")
T0 = datetime(2026, 1, 5, 5, 0, tzinfo=TZ)  # Monday; next slot 06:30 -> 21 (from 17)


class Rig:
    def __init__(self, weather=None, **kw) -> None:
        self.clock = FakeClock(T0)
        self.storage = Storage()
        self.rt = RuntimeSettings(Settings(_env_file=None, api_token="t", **kw), self.storage)
        self.ss = SmartStart(self.storage, self.rt, self.clock, weather)

    def profile(self):
        p = self.storage.active_profile()
        assert p is not None
        return p

    def obs(self, n: int, rate: float = 2.0, start=17.0, outdoor=None) -> None:
        for i in range(n):
            self.storage.add_warmup(T0 - timedelta(days=i + 1), start, 21.0, outdoor, rate)


def row(start: float, outdoor: float | None, rate: float) -> WarmupRow:
    return WarmupRow(T0, start, 21.0, outdoor, rate)


def test_inactive_below_three_observations() -> None:
    r = Rig()
    r.obs(2)
    assert not r.ss.model().active
    assert r.ss.plan(T0, r.profile(), 17.0) is None
    info = r.ss.info(T0, r.profile(), 17.0)
    assert not info.active and info.observations == 2
    assert info.rate_intercept is None and info.next_preheat_at is None


def test_mean_below_eight() -> None:
    m = fit_model([row(17, 5, 1.0), row(17, 5, 2.0), row(17, 5, 3.0)])
    assert m.active and m.intercept == 2.0 and m.slope == 0.0
    assert m.rate(17, 0) == 2.0


def test_least_squares_with_eight_or_more() -> None:
    rows = [row(18.0, o, 3.0 - 0.1 * (18.0 - o)) for o in (0, 2, 4, 6, 8, 10, 12, 14)]
    m = fit_model(rows)
    assert m.active and m.slope is not None and m.intercept is not None
    assert abs(m.slope - (-0.1)) < 1e-9 and abs(m.intercept - 3.0) < 1e-9
    assert abs(m.rate(18.0, 8.0) - 2.0) < 1e-9
    assert m.rate(18.0, None) == m.mean_rate


def test_nonpositive_prediction_falls_back_to_mean() -> None:
    rows = [row(18.0, o, 3.0 - 0.1 * (18.0 - o)) for o in (0, 2, 4, 6, 8, 10, 12, 14)]
    m = fit_model(rows)
    assert m.rate(18.0, -40.0) == m.mean_rate  # extrapolation would be negative


def test_degenerate_x_uses_mean() -> None:
    m = fit_model([row(17, 5, 1.0 + i * 0.1) for i in range(9)])
    assert m.slope == 0.0


def test_plan_rising_slot_lead_from_rate() -> None:
    r = Rig()
    r.obs(3, rate=4.0)  # 4 C/h
    plan = r.ss.plan(T0, r.profile(), 17.0)
    assert plan is not None
    assert plan.slot_at == datetime(2026, 1, 5, 6, 30, tzinfo=TZ) and plan.target == 21.0
    assert plan.start_at == plan.slot_at - timedelta(hours=1)


def test_plan_capped_by_max_minutes() -> None:
    r = Rig(smart_start_max_minutes=45)
    r.obs(3, rate=0.5)
    plan = r.ss.plan(T0, r.profile(), 17.0)
    assert plan is not None and plan.slot_at - plan.start_at == timedelta(minutes=45)
    r.rt.update(smart_start_max_minutes=30)  # runtime override wins
    plan = r.ss.plan(T0, r.profile(), 17.0)
    assert plan is not None and plan.slot_at - plan.start_at == timedelta(minutes=30)


def test_plan_only_within_four_hours() -> None:
    r = Rig()
    r.obs(3)
    assert r.ss.plan(T0 - timedelta(hours=5), r.profile(), 17.0) is None  # 00:00, slot in 6.5 h
    assert r.ss.plan(T0 - timedelta(hours=2), r.profile(), 17.0) is not None  # 03:00, 3.5 h
    assert r.ss.plan(T0 - timedelta(hours=3), r.profile(), 17.0) is None  # 02:00, 4.5 h


def test_plan_ignores_non_rising_slot_and_picks_next_rising() -> None:
    r = Rig()
    r.obs(3, rate=2.0)
    # Monday 08:40: next slot 17:30 (18 -> 21) is 8.8 h away: none
    now = datetime(2026, 1, 5, 14, 0, tzinfo=TZ)
    plan = r.ss.plan(now, r.profile(), 18.0)
    assert plan is not None and plan.slot_at == datetime(2026, 1, 5, 17, 30, tzinfo=TZ)
    # at 20:00 next slot is 22:30 -> 17, falling, then next day's 06:30 is beyond 4 h
    assert r.ss.plan(datetime(2026, 1, 5, 20, 0, tzinfo=TZ), r.profile(), 20.0) is None


def test_plan_none_when_already_warm_or_unknown_indoor() -> None:
    r = Rig()
    r.obs(3)
    assert r.ss.plan(T0, r.profile(), 21.5) is None
    assert r.ss.plan(T0, r.profile(), None) is None


def test_profile_flag_and_global_flag_respected() -> None:
    r = Rig()
    r.obs(3)
    p = r.profile()
    p.smart_start = False
    assert r.ss.plan(T0, p, 17.0) is None
    p.smart_start = True
    assert r.ss.plan(T0, p, 17.0) is not None
    r.rt.update(smart_start_enabled=False)
    assert r.ss.plan(T0, p, 17.0) is None
    info = r.ss.info(T0, p, 17.0)
    assert not info.enabled and info.next_preheat_at is None


def test_plan_latches_start_once_heating() -> None:
    r = Rig()
    r.obs(3, rate=2.0)  # lead 2 h -> start 04:30
    p = r.profile()
    first = r.ss.plan(T0, p, 17.0)
    assert first is not None and first.start_at == datetime(2026, 1, 5, 4, 30, tzinfo=TZ)
    later = datetime(2026, 1, 5, 5, 30, tzinfo=TZ)
    plan = r.ss.plan(later, p, 19.0)  # indoor rose: fresh lead would start at 05:30
    assert plan is not None
    assert plan.start_at <= later < plan.slot_at


def test_uses_outdoor_from_weather_cache() -> None:
    clock_rig = Rig()
    http = httpx.Client(transport=httpx.MockTransport(
        lambda req: httpx.Response(200, json={"current": {"temperature_2m": 2.0}})))
    weather = OpenMeteoClient(45.0, 9.0, clock_rig.clock, http)
    r = Rig(weather)
    r.obs(9, rate=2.0)
    for i, o in enumerate((0, 2, 4, 6, 8, 10, 12, 14, 16)):
        r.storage.add_warmup(T0 - timedelta(days=20 + i), 17.0, 21.0, float(o),
                             3.0 - 0.1 * (17.0 - o))
    assert r.ss.info(T0, r.profile(), 17.0).outdoor_temp is None  # nothing cached yet
    weather.current_temp()
    info = r.ss.info(T0, r.profile(), 17.0)
    assert info.outdoor_temp == 2.0 and info.active and info.observations == 18
    assert info.rate_slope is not None


def add_run(storage: Storage, start: datetime, minutes: int, t0: float, t1: float,
            setpoint: float = 21.0) -> None:
    end = start + timedelta(minutes=minutes)
    iv = storage.open_interval(start)
    storage.add_sample(start, t0, setpoint, True, True, DeviceMode.PROGRAM)
    storage.add_sample(start + (end - start) / 2, (t0 + t1) / 2, setpoint, True, True,
                       DeviceMode.PROGRAM)
    storage.add_sample(end, t1, setpoint, False, True, DeviceMode.PROGRAM)
    storage.close_interval(iv, end)


def test_update_observations_filters_and_is_incremental() -> None:
    r = Rig()
    base = T0 - timedelta(days=1)
    add_run(r.storage, base, 60, 17.0, 19.0)                      # kept: 2 C/h
    add_run(r.storage, base + timedelta(hours=2), 30, 18.0, 18.3)  # rise too small
    add_run(r.storage, base + timedelta(hours=4), 300, 15.0, 21.0)  # longer than 4 h
    add_run(r.storage, base + timedelta(hours=10), 90, 16.0, 19.0)  # kept: 2 C/h
    assert r.ss.update_observations(T0) == 2
    rows = r.storage.list_warmups()
    assert [(w.start_temp, w.target, round(w.rate, 6)) for w in rows] == [
        (17.0, 21.0, 2.0), (16.0, 21.0, 2.0)]
    assert rows[0].outdoor is None
    assert r.ss.update_observations(T0) == 0  # progress remembered
    assert len(r.storage.list_warmups()) == 2
    add_run(r.storage, T0 - timedelta(hours=1), 30, 17.0, 18.0)
    assert r.ss.update_observations(T0) == 1


def test_update_observations_skips_open_interval_and_records_outdoor() -> None:
    clock_rig = Rig()
    http = httpx.Client(transport=httpx.MockTransport(
        lambda req: httpx.Response(200, json={"current": {"temperature_2m": 4.0}})))
    r = Rig(OpenMeteoClient(45.0, 9.0, clock_rig.clock, http))
    add_run(r.storage, T0 - timedelta(hours=2), 60, 17.0, 19.0)
    r.storage.open_interval(T0 - timedelta(minutes=10))
    assert r.ss.update_observations(T0) == 1
    assert r.storage.list_warmups()[0].outdoor == 4.0
    # open interval later closed is picked up
    open_iv = r.storage.get_open_interval()
    assert open_iv is not None
    r.storage.add_sample(open_iv.start, 18.0, 21.0, True, True, DeviceMode.PROGRAM)
    r.storage.add_sample(T0, 19.0, 21.0, False, True, DeviceMode.PROGRAM)
    r.storage.close_interval(open_iv.id, T0)
    assert r.ss.update_observations(T0) == 1
