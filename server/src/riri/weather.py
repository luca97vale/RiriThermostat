"""Open-Meteo outdoor temperature client (no account needed)."""

from __future__ import annotations

import logging
from datetime import datetime, timedelta

import httpx

from riri.clock import Clock

log = logging.getLogger(__name__)

URL = "https://api.open-meteo.com/v1/forecast"
CACHE_TTL = timedelta(minutes=30)
RETRY_AFTER_ERROR = timedelta(minutes=5)


class OpenMeteoClient:
    """Synchronous client with a 30 min cache; never raises, returns None on failure."""

    def __init__(self, latitude: float | None, longitude: float | None, clock: Clock,
                 http: httpx.Client | None = None) -> None:
        self._lat = None if latitude is None else round(latitude, 2)
        self._lon = None if longitude is None else round(longitude, 2)
        self._clock = clock
        self._http = http or httpx.Client(timeout=10.0)
        self._value: float | None = None
        self._fetched_at: datetime | None = None
        self._failed_at: datetime | None = None

    @property
    def configured(self) -> bool:
        return self._lat is not None and self._lon is not None

    def cached_temp(self) -> float | None:
        """Last known value (no network access)."""
        return self._value

    def current_temp(self) -> float | None:
        """Current outdoor temperature in C, fetched at most every 30 min."""
        if not self.configured:
            return None
        now = self._clock.now()
        if self._fetched_at is not None and now - self._fetched_at < CACHE_TTL:
            return self._value
        if self._failed_at is not None and now - self._failed_at < RETRY_AFTER_ERROR:
            return None
        try:
            resp = self._http.get(URL, params={
                "latitude": self._lat, "longitude": self._lon, "current": "temperature_2m"})
            resp.raise_for_status()
            value = float(resp.json()["current"]["temperature_2m"])
        except (httpx.HTTPError, KeyError, TypeError, ValueError) as exc:
            log.warning("open-meteo request failed: %s", exc)
            self._failed_at = now
            return None
        self._value, self._fetched_at, self._failed_at = value, now, None
        return value
