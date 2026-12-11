"""Turns polled device statuses into samples and heating intervals."""

from __future__ import annotations

from datetime import datetime, timedelta

from riri.models import DeviceStatus
from riri.storage import SampleRow, Storage

TEMP_DELTA = 0.1
MAX_SAMPLE_GAP = timedelta(minutes=10)
STALE_POLL_FACTOR = 3


class Recorder:
    """Stores a sample on change (or every 10 min) and tracks heating intervals."""

    def __init__(self, storage: Storage) -> None:
        self._storage = storage

    def _needs_sample(self, status: DeviceStatus, last: SampleRow | None) -> bool:
        if last is None:
            return True
        if (status.heating, status.setpoint, status.mode, status.power) != (
            last.heating, last.setpoint, last.mode, last.power,
        ):
            return True
        if last.current_temp is None or abs(status.current_temp - last.current_temp) >= (
            TEMP_DELTA - 1e-9
        ):
            return True
        return status.read_at - last.at >= MAX_SAMPLE_GAP

    def record(self, status: DeviceStatus) -> bool:
        """Record a status; returns True when a sample row was inserted."""
        last = self._storage.last_sample()
        inserted = False
        if self._needs_sample(status, last):
            self._storage.add_sample(
                status.read_at, status.current_temp, status.setpoint,
                status.heating, status.power, status.mode,
            )
            inserted = True
        open_interval = self._storage.get_open_interval()
        if status.heating and open_interval is None:
            self._storage.open_interval(status.read_at)
        elif not status.heating and open_interval is not None:
            self._storage.close_interval(open_interval.id, status.read_at)
        return inserted

    def recover_on_start(self, now: datetime, poll_interval: timedelta | float) -> bool:
        """Close a dangling open interval when the last sample is stale.

        The interval is closed at the last sample time (never before its own start).
        Returns True if an interval was closed.
        """
        interval = self._storage.get_open_interval()
        if interval is None:
            return False
        if not isinstance(poll_interval, timedelta):
            poll_interval = timedelta(seconds=poll_interval)
        last = self._storage.last_sample()
        last_at = last.at if last is not None else interval.start
        if now - last_at <= STALE_POLL_FACTOR * poll_interval:
            return False
        self._storage.close_interval(interval.id, max(last_at, interval.start))
        return True
