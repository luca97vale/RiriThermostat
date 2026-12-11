from datetime import datetime, time
from zoneinfo import ZoneInfo

import pytest

from riri.models import Profile, Slot
from riri.schedule import (
    ScheduleValidationError,
    compress,
    compress_day,
    copy_day,
    next_boundary,
    target_at,
    validate_profile,
    validate_slots,
)
from riri.storage import seed_profile

TZ = ZoneInfo("Europe/Rome")


def s(h: int, m: int, temp: float) -> Slot:
    return Slot(time(h, m), temp)


def test_validation_errors() -> None:
    with pytest.raises(ScheduleValidationError, match="at least one"):
        validate_slots([])
    with pytest.raises(ScheduleValidationError, match="multiple of 5"):
        validate_slots([s(6, 32, 20)])
    with pytest.raises(ScheduleValidationError, match="duplicate"):
        validate_slots([s(6, 30, 20), s(6, 30, 21)])
    with pytest.raises(ScheduleValidationError, match="outside"):
        validate_slots([s(6, 30, 36)])
    with pytest.raises(ScheduleValidationError, match="outside"):
        validate_slots([s(6, 30, 4.5)])
    with pytest.raises(ScheduleValidationError, match="0.5"):
        validate_slots([s(6, 30, 20.3)])
    validate_slots([s(6, 30, 20.5), s(5, 0, 35)])  # unsorted ok
    assert issubclass(ScheduleValidationError, ValueError)


def test_validate_profile_requires_all_days() -> None:
    validate_profile(seed_profile())
    p = seed_profile()
    del p.days[3]
    with pytest.raises(ScheduleValidationError, match="Thursday"):
        validate_profile(p)


def test_target_at_and_wraparound() -> None:
    p = seed_profile()
    # Monday 05:00: before first slot -> Sunday's last slot (23:00 17)
    assert target_at(p, datetime(2026, 1, 5, 5, 0, tzinfo=TZ)) == 17.0
    assert target_at(p, datetime(2026, 1, 5, 6, 30, tzinfo=TZ)) == 21.0
    assert target_at(p, datetime(2026, 1, 5, 9, 0, tzinfo=TZ)) == 18.0
    assert target_at(p, datetime(2026, 1, 5, 23, 59, tzinfo=TZ)) == 17.0
    # Saturday 07:00 -> Friday's last slot
    assert target_at(p, datetime(2026, 1, 10, 7, 0, tzinfo=TZ)) == 17.0
    assert target_at(p, datetime(2026, 1, 10, 8, 0, tzinfo=TZ)) == 21.0


def test_next_boundary_including_week_end() -> None:
    p = seed_profile()
    at, temp = next_boundary(p, datetime(2026, 1, 5, 7, 0, tzinfo=TZ))
    assert (at, temp) == (datetime(2026, 1, 5, 8, 30, tzinfo=TZ), 18.0)
    # exactly on a boundary -> the following one
    at, _ = next_boundary(p, datetime(2026, 1, 5, 8, 30, tzinfo=TZ))
    assert at == datetime(2026, 1, 5, 17, 30, tzinfo=TZ)
    # Sunday 23:30 -> Monday 06:30
    at, temp = next_boundary(p, datetime(2026, 1, 11, 23, 30, tzinfo=TZ))
    assert (at, temp) == (datetime(2026, 1, 12, 6, 30, tzinfo=TZ), 21.0)
    # Monday 05:00 -> Monday 06:30
    at, _ = next_boundary(p, datetime(2026, 1, 5, 5, 0, tzinfo=TZ))
    assert at == datetime(2026, 1, 5, 6, 30, tzinfo=TZ)


def test_copy_day() -> None:
    p = seed_profile()
    q = copy_day(p, 5, [0, 1])
    assert q.days[0] == p.days[5] == q.days[1]
    assert p.days[0] != p.days[5]  # original untouched
    with pytest.raises(ScheduleValidationError):
        copy_day(p, 0, [9])


def busy_profile() -> Profile:
    day = [s(0, 0, 17), s(6, 0, 20), s(7, 0, 21), s(8, 0, 18), s(12, 0, 19), s(13, 0, 18.5),
           s(17, 0, 21), s(19, 0, 20.5), s(22, 0, 17)]
    return Profile("busy", "Busy", True, {d: list(day) for d in range(7)})


def test_compress_exact_when_already_small() -> None:
    p = seed_profile()
    res = compress(p, 6, "7")
    assert res.native_program.days[0] == p.days[0]
    assert res.native_program.days[5] == p.days[5]
    assert all(d.max_error_degrees == 0 for d in res.days)
    assert res.slots_per_day == 6 and res.day_grouping == "7"


def test_compress_keeps_at_most_n_and_rounds() -> None:
    p = busy_profile()
    for n in (1, 3, 4, 6):
        res = compress(p, n, "7")
        for d in res.days:
            assert 1 <= len(d.slots) <= n
            assert all(abs(sl.temp * 2 - round(sl.temp * 2)) < 1e-9 for sl in d.slots)
        assert res.native_program.days[2] == res.days[2].slots


def test_compress_merges_cheapest_pair() -> None:
    slots = [s(6, 0, 20), s(7, 0, 20.5), s(12, 0, 17)]
    out = compress_day(slots, 2)
    # 06:00-07:00 (20) and 07:00-12:00 (20.5) are the cheapest to merge
    assert [(x.start, x.temp) for x in out] == [(time(6, 0), 20.5), (time(12, 0), 17.0)]


def test_error_metric() -> None:
    p = busy_profile()
    exact = compress(p, 9, "7")
    assert all(d.max_error_degrees == 0 for d in exact.days)
    two = compress(p, 2, "7")
    assert all(d.max_error_degrees > 0 for d in two.days)
    more = compress(p, 6, "7")
    assert max(d.max_error_degrees for d in more.days) <= max(
        d.max_error_degrees for d in two.days)


def test_grouping() -> None:
    p = seed_profile()
    res = compress(p, 6, "5+2")
    assert all(res.native_program.days[d] == p.days[0] for d in range(5))
    assert res.native_program.days[5] == res.native_program.days[6] == p.days[5]
    p.days[2] = [s(7, 0, 22), s(20, 0, 17)]
    res = compress(p, 6, "5+1+1")
    assert res.days[2].slots == p.days[0]  # representative = Monday
    assert res.days[2].max_error_degrees > 0
    assert res.days[0].max_error_degrees == 0
    p.days[6] = [s(9, 0, 20), s(21, 0, 16)]
    res = compress(p, 6, "5+1+1")
    assert res.days[6].slots == p.days[6]
    with pytest.raises(ScheduleValidationError):
        compress(p, 6, "3+4")
    with pytest.raises(ScheduleValidationError):
        compress(p, 0, "7")
