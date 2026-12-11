from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import httpx
import pytest

from riri.clock import FakeClock
from riri.config import Settings
from riri.runtime_settings import RuntimeSettings
from riri.storage import Storage
from riri.weather import OpenMeteoClient

TZ = ZoneInfo("Europe/Rome")


def make_client(handler, lat=45.46427, lon=9.18951, clock=None):
    clock = clock or FakeClock(datetime(2026, 1, 5, 7, 0, tzinfo=TZ))
    http = httpx.Client(transport=httpx.MockTransport(handler))
    return OpenMeteoClient(lat, lon, clock, http), clock


def test_fetch_rounds_coordinates_and_caches_30_minutes() -> None:
    calls: list[httpx.Request] = []

    def handler(req: httpx.Request) -> httpx.Response:
        calls.append(req)
        return httpx.Response(200, json={"current": {"temperature_2m": 3.5 + len(calls)}})

    client, clock = make_client(handler)
    assert client.current_temp() == 4.5
    assert calls[0].url.params["latitude"] == "45.46"
    assert calls[0].url.params["longitude"] == "9.19"
    assert calls[0].url.params["current"] == "temperature_2m"
    clock.advance(timedelta(minutes=29))
    assert client.current_temp() == 4.5
    assert len(calls) == 1
    clock.advance(timedelta(minutes=2))
    assert client.current_temp() == 5.5
    assert len(calls) == 2
    assert client.cached_temp() == 5.5


def test_no_coordinates_no_request() -> None:
    def handler(req: httpx.Request) -> httpx.Response:
        raise AssertionError("no request expected")

    client, _ = make_client(handler, lat=None, lon=9.0)
    assert client.current_temp() is None
    client2, _ = make_client(handler, lat=45.0, lon=None)
    assert client2.current_temp() is None


@pytest.mark.parametrize("response", [
    httpx.Response(500),
    httpx.Response(200, json={"oops": 1}),
    httpx.Response(200, content=b"not json"),
])
def test_errors_return_none(response: httpx.Response) -> None:
    client, _ = make_client(lambda req: response)
    assert client.current_temp() is None


def test_transport_error_returns_none_and_backs_off() -> None:
    calls = []

    def handler(req: httpx.Request) -> httpx.Response:
        calls.append(1)
        raise httpx.ConnectError("down")

    client, clock = make_client(handler)
    assert client.current_temp() is None
    assert client.current_temp() is None
    assert len(calls) == 1
    clock.advance(timedelta(minutes=6))
    assert client.current_temp() is None
    assert len(calls) == 2


def test_runtime_settings_defaults_and_persistence() -> None:
    storage = Storage()
    settings = Settings(_env_file=None, api_token="t", away_temp=16.0)
    rt = RuntimeSettings(settings, storage)
    assert rt.smart_start_enabled is True
    assert rt.smart_start_max_minutes == 120
    assert rt.presence_enabled is False
    assert rt.away_temp == 16.0
    rt.update(smart_start_enabled=False, smart_start_max_minutes=60,
              presence_enabled=True, away_temp=15.5)
    again = RuntimeSettings(settings, storage)  # new instance: persisted
    assert again.smart_start_enabled is False
    assert again.smart_start_max_minutes == 60
    assert again.presence_enabled is True
    assert again.away_temp == 15.5
    rt.update(away_temp=None)  # ignored
    assert rt.away_temp == 15.5


@pytest.mark.parametrize("changes", [
    {"nope": 1}, {"away_temp": 2.0}, {"away_temp": 17.3}, {"smart_start_max_minutes": -1},
    {"smart_start_enabled": "yes"}, {"presence_enabled": 1},
])
def test_runtime_settings_validation(changes: dict) -> None:
    rt = RuntimeSettings(Settings(_env_file=None, api_token="t"), Storage())
    with pytest.raises(ValueError):
        rt.update(**changes)
