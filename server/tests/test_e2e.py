"""End-to-end: simulator + FakeClock over a simulated day, service stepped manually."""

import asyncio
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from riri.clock import FakeClock
from riri.config import Settings
from riri.device.simulator import SimulatedW506
from riri.service import RiriService
from riri.stats import StatsGroupBy

TZ = ZoneInfo("Europe/Rome")


def test_simulated_day_heats_and_follows_schedule() -> None:
    clock = FakeClock(datetime(2026, 1, 5, 0, 0, tzinfo=TZ))  # Monday 00:00
    sim = SimulatedW506(clock, outdoor=5.0)
    settings = Settings(_env_file=None, api_token="t", db_path=":memory:",
                        poll_interval_seconds=120, tick_seconds=30)
    svc = RiriService(settings, clock=clock, device=sim)
    svc.startup()

    seen: dict[str, float] = {}
    end = clock.now() + timedelta(days=1)
    step = 0
    while clock.now() < end:
        svc.poll_once()
        step += 1
        local = clock.now().astimezone(TZ)
        key = local.strftime("%H:%M")
        if key in {"05:00", "07:00", "10:00", "19:00", "23:30"}:
            seen[key] = sim.read_status().setpoint
        clock.advance(timedelta(seconds=120))
        if step % 100 == 0:
            svc.update_observations()

    # Monday program "Normale": 06:30 21, 08:30 18, 17:30 21, 22:30 17 (prev. night 17 at 00:00)
    assert seen["05:00"] == 17.0
    assert seen["07:00"] == 21.0
    assert seen["10:00"] == 18.0
    assert seen["19:00"] == 21.0
    assert seen["23:30"] == 17.0

    today = svc.stats.today(datetime(2026, 1, 5, 23, 59, tzinfo=TZ))
    assert today.hours > 0
    day = datetime(2026, 1, 5).date()
    buckets = svc.heating_stats(day, day, StatsGroupBy.DAY)
    assert buckets[0].hours > 0
    assert svc.control().suspended is False


async def test_background_loop_starts_and_stops() -> None:
    settings = Settings(_env_file=None, api_token="t", db_path=":memory:",
                        poll_interval_seconds=1, tick_seconds=1)
    svc = RiriService(settings)
    await svc.start()
    await asyncio.sleep(0.5)
    assert svc.get_status()[0] is not None and svc.is_online()
    await svc.stop()
