"""Application settings (env / .env)."""

from __future__ import annotations

from pathlib import Path
from typing import Literal
from zoneinfo import ZoneInfo

from pydantic import BaseModel, Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class TuyaDpMap(BaseModel):
    """Tuya data point numbers and scaling (verified at integration time)."""

    power: int = 1
    setpoint: int = 2
    current_temp: int = 3
    mode: int = 4
    child_lock: int = 6
    heating: int = 102
    battery_low: int = 104
    program: int = 105
    temp_scale: int = 10
    mode_values: dict[str, str] = Field(
        default_factory=lambda: {"manual": "manual", "program": "program"}
    )


class Settings(BaseSettings):
    """All server settings; field names map to upper-case env vars."""

    # env_ignore_empty: `KEY=` (empty) is treated as unset everywhere, so .env.example can be
    # copied verbatim; a required field (api_token) left empty is then reported as missing.
    model_config = SettingsConfigDict(
        env_file=".env", extra="ignore", case_sensitive=False, env_ignore_empty=True
    )

    device: Literal["simulator", "tuya"] = "simulator"
    sim_speed: float = 1.0
    sim_outdoor_temp: float = 8.0

    tuya_device_id: str | None = None
    tuya_ip: str | None = None
    tuya_local_key: str | None = None
    tuya_version: float = 3.4
    tuya_dp_map: TuyaDpMap = Field(default_factory=TuyaDpMap)

    control_strategy: Literal["program_hold", "manual"] = "program_hold"
    native_slots_per_day: int = 6
    native_day_grouping: Literal["7", "5+2", "5+1+1"] = "7"
    poll_interval_seconds: int = 120
    tick_seconds: int = 30

    db_path: Path = Path("./riri.sqlite3")
    api_token: str
    host: str = "0.0.0.0"
    port: int = 8080
    tz: str = "Europe/Rome"

    latitude: float | None = None
    longitude: float | None = None

    smart_start_enabled: bool = True
    smart_start_max_minutes: int = 120

    presence_enabled: bool = False
    presence_members: str = ""
    presence_ping: str = ""
    away_temp: float = 17.0
    exit_radius_m: int = 5000
    enter_radius_m: int = 1000

    @field_validator(
        "latitude", "longitude", "tuya_device_id", "tuya_ip", "tuya_local_key", mode="before"
    )
    @classmethod
    def _blank_to_none(cls, value: object) -> object:
        """Whitespace-only values (not caught by env_ignore_empty) mean unset."""
        if isinstance(value, str) and not value.strip():
            return None
        return value

    @field_validator("api_token")
    @classmethod
    def _token_not_empty(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("API_TOKEN must not be empty")
        return value

    @property
    def timezone(self) -> ZoneInfo:
        return ZoneInfo(self.tz)

    @property
    def members(self) -> list[str]:
        """Presence members parsed from the comma list."""
        return [m.strip() for m in self.presence_members.split(",") if m.strip()]

    @property
    def ping_targets(self) -> dict[str, str]:
        """Presence ping targets parsed from `name=ip,name=ip`."""
        out: dict[str, str] = {}
        for part in self.presence_ping.split(","):
            if "=" in part:
                name, ip = part.split("=", 1)
                if name.strip() and ip.strip():
                    out[name.strip()] = ip.strip()
        return out
