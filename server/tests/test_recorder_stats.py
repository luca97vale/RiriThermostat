from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

import pytest

from riri.models import DeviceMode, DeviceStatus
from riri.recorder import Recorder
from riri.stats import HeatingStats, StatsGroupBy
from riri.storage import Storage

TZ = ZoneInfo("Europe/Rome")


def status(at: datetime, temp: float = 19.0, setpoint: float = 20.0, heating: bool = False,
           power: bool = True, mode: DeviceMode = DeviceMode.PROGRAM) -> DeviceStatus:
    return DeviceStatus(temp, setpoint, heating, power, mode, False, False, at)


@pytest.fixture
def storage() -> Storage:
    return Storage()


def test_sample_rules(storage: Storage) -> None:
    rec = Recorder(storage)
    t0 = datetime(2026, 1, 5, 7, 0, tzinfo=TZ)
    assert rec.record(status(t0))
    assert not rec.record(status(t0 + timedelta(minutes=2), temp=19.05))
    assert rec.record(status(t0 + timedelta(minutes=4), temp=19.1))
    assert rec.record(status(t0 + timedelta(minutes=6), temp=19.1, setpoint=21.0))
    assert rec.record(status(t0 + timedelta(minutes=8), temp=19.1, setpoint=21.0,
                             mode=DeviceMode.MANUAL))
    assert not rec.record(status(t0 + timedelta(minutes=10), temp=19.1, setpoint=21.0,
                                 mode=DeviceMode.MANUAL))
    assert rec.record(status(t0 + timedelta(minutes=19), temp=19.1, setpoint=21.0,
                             mode=DeviceMode.MANUAL))  # >= 10 min since last sample
    assert len(storage.samples_between(t0, t0 + timedelta(hours=1))) == 5


def test_heating_intervals_open_close(storage: Storage) -> None:
    rec = Recorder(storage)
    t0 = datetime(2026, 1, 5, 7, 0, tzinfo=TZ)
    rec.record(status(t0))
    assert storage.get_open_interval() is None
    rec.record(status(t0 + timedelta(minutes=2), heating=True))
    rec.record(status(t0 + timedelta(minutes=4), heating=True))
    open_iv = storage.get_open_interval()
    assert open_iv is not None and open_iv.start == t0 + timedelta(minutes=2)
    rec.record(status(t0 + timedelta(minutes=30), heating=False))
    assert storage.get_open_interval() is None
    ivs = storage.intervals_between(t0, t0 + timedelta(hours=1))
    assert len(ivs) == 1 and ivs[0].end == t0 + timedelta(minutes=30)


def test_recover_on_start(storage: Storage) -> None:
    rec = Recorder(storage)
    t0 = datetime(2026, 1, 5, 7, 0, tzinfo=TZ)
    rec.record(status(t0, heating=True))
    rec.record(status(t0 + timedelta(minutes=2), heating=True, temp=19.5))
    # recent: stays open
    assert not rec.recover_on_start(t0 + timedelta(minutes=5), 120)
    assert storage.get_open_interval() is not None
    # stale (> 3 polls): closed at last sample time
    assert rec.recover_on_start(t0 + timedelta(hours=3), 120)
    assert storage.get_open_interval() is None
    iv = storage.intervals_between(t0, t0 + timedelta(hours=4))[0]
    assert iv.end == t0 + timedelta(minutes=2)


def add_iv(storage: Storage, start: datetime, end: datetime | None) -> None:
    i = storage.open_interval(start)
    if end is not None:
        storage.close_interval(i, end)


def test_interval_across_midnight_and_zero_buckets(storage: Storage) -> None:
    add_iv(storage, datetime(2026, 1, 5, 23, 0, tzinfo=TZ), datetime(2026, 1, 6, 1, 30, tzinfo=TZ))
    stats = HeatingStats(storage, TZ)
    now = datetime(2026, 1, 10, 12, 0, tzinfo=TZ)
    b = stats.heating_buckets(date(2026, 1, 4), date(2026, 1, 7), StatsGroupBy.DAY, now)
    assert [(x.period_start.day, x.hours) for x in b] == [(4, 0.0), (5, 1.0), (6, 1.5), (7, 0.0)]


def test_open_interval_counts_to_now(storage: Storage) -> None:
    add_iv(storage, datetime(2026, 1, 5, 10, 0, tzinfo=TZ), None)
    stats = HeatingStats(storage, TZ)
    now = datetime(2026, 1, 5, 12, 30, tzinfo=TZ)
    b = stats.heating_buckets(date(2026, 1, 5), date(2026, 1, 5), StatsGroupBy.DAY, now)
    assert b[0].hours == pytest.approx(2.5)
    today = stats.today(now)
    assert today.date == date(2026, 1, 5) and today.hours == pytest.approx(2.5)
    assert today.intervals[0].end is None


def test_week_and_month_grouping(storage: Storage) -> None:
    # Sun 2026-01-04 (week of Dec 29) 1h; Mon 2026-01-05 2h; Sat 2026-01-31 3h; Sun 2026-02-01 1h
    add_iv(storage, datetime(2026, 1, 4, 10, 0, tzinfo=TZ), datetime(2026, 1, 4, 11, 0, tzinfo=TZ))
    add_iv(storage, datetime(2026, 1, 5, 10, 0, tzinfo=TZ), datetime(2026, 1, 5, 12, 0, tzinfo=TZ))
    add_iv(storage, datetime(2026, 1, 31, 10, 0, tzinfo=TZ),
           datetime(2026, 1, 31, 13, 0, tzinfo=TZ))
    add_iv(storage, datetime(2026, 2, 1, 10, 0, tzinfo=TZ), datetime(2026, 2, 1, 11, 0, tzinfo=TZ))
    stats = HeatingStats(storage, TZ)
    now = datetime(2026, 3, 1, tzinfo=TZ)
    weeks = stats.heating_buckets(date(2026, 1, 1), date(2026, 2, 8), StatsGroupBy.WEEK, now)
    assert [w.period_start for w in weeks] == [
        date(2025, 12, 29), date(2026, 1, 5), date(2026, 1, 12), date(2026, 1, 19),
        date(2026, 1, 26), date(2026, 2, 2)]
    assert weeks[0].hours == 1.0 and weeks[1].hours == 2.0 and weeks[2].hours == 0.0
    assert weeks[4].hours == 4.0  # Sat Jan 31 + Sun Feb 1 share the week of Jan 26
    months = stats.heating_buckets(date(2026, 1, 1), date(2026, 3, 31), StatsGroupBy.MONTH, now)
    assert [(m.period_start, m.hours) for m in months] == [
        (date(2026, 1, 1), 6.0), (date(2026, 2, 1), 1.0), (date(2026, 3, 1), 0.0)]


def test_dst_spring_forward_day(storage: Storage) -> None:
    # 2026-03-29 is 23 h long in Europe/Rome; heating all day from 28th 22:00 to 30th 02:00
    add_iv(storage, datetime(2026, 3, 28, 22, 0, tzinfo=TZ), datetime(2026, 3, 30, 2, 0, tzinfo=TZ))
    stats = HeatingStats(storage, TZ)
    now = datetime(2026, 4, 5, tzinfo=TZ)
    b = stats.heating_buckets(date(2026, 3, 28), date(2026, 3, 30), StatsGroupBy.DAY, now)
    assert [x.hours for x in b] == [2.0, 23.0, 2.0]


def test_dst_interval_over_transition_hour(storage: Storage) -> None:
    # 01:30 CET -> 03:30 CEST is only 1 real hour
    add_iv(storage, datetime(2026, 3, 29, 1, 30, tzinfo=TZ),
           datetime(2026, 3, 29, 3, 30, tzinfo=TZ))
    stats = HeatingStats(storage, TZ)
    b = stats.heating_buckets(date(2026, 3, 29), date(2026, 3, 29), StatsGroupBy.DAY,
                              datetime(2026, 4, 1, tzinfo=TZ))
    assert b[0].hours == pytest.approx(1.0)


def test_temperature_history_downsampling(storage: Storage) -> None:
    t0 = datetime(2026, 1, 5, 0, 0, tzinfo=TZ)
    for i in range(1200):
        storage.add_sample(t0 + timedelta(minutes=i), 18.0 + (i % 10) / 10, 20.0,
                           i == 600, True, DeviceMode.PROGRAM)
    stats = HeatingStats(storage, TZ)
    end = t0 + timedelta(minutes=1200)
    pts = stats.temperature_history(t0, end)
    assert 0 < len(pts) <= 500
    assert sum(p.heating for p in pts) == 1  # any-heating flag preserved
    assert all(18.0 <= (p.current_temp or 0) <= 19.0 for p in pts)
    small = stats.temperature_history(t0, t0 + timedelta(minutes=10))
    assert len(small) == 10
