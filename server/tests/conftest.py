from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from riri.clock import FakeClock

TZ = ZoneInfo("Europe/Rome")


@pytest.fixture
def clock() -> FakeClock:
    """Monday 2026-01-05 07:00 Europe/Rome."""
    return FakeClock(datetime(2026, 1, 5, 7, 0, tzinfo=TZ))
