"""Shared domain models."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, time
from enum import StrEnum


class DeviceMode(StrEnum):
    MANUAL = "MANUAL"
    PROGRAM = "PROGRAM"
    OFF = "OFF"


class OverrideSource(StrEnum):
    APP = "APP"
    EXTERNAL = "EXTERNAL"
    PRESENCE = "PRESENCE"
    SMART_START = "SMART_START"


@dataclass(frozen=True, slots=True)
class Slot:
    """A schedule slot: lasts from `start` until the next slot."""

    start: time
    temp: float


@dataclass(frozen=True, slots=True)
class DeviceStatus:
    current_temp: float
    setpoint: float
    heating: bool
    power: bool
    mode: DeviceMode
    child_lock: bool
    battery_low: bool
    read_at: datetime


@dataclass(slots=True)
class NativeProgram:
    """Device native weekly program: 7 days (0 = Monday) of slots."""

    days: list[list[Slot]] = field(default_factory=lambda: [[] for _ in range(7)])

    def __post_init__(self) -> None:
        if len(self.days) != 7:
            raise ValueError("NativeProgram needs exactly 7 days")


@dataclass(frozen=True, slots=True)
class Override:
    temp: float
    until: datetime | None
    source: OverrideSource
    created_at: datetime


@dataclass(slots=True)
class Profile:
    id: str
    name: str
    smart_start: bool = True
    days: dict[int, list[Slot]] = field(default_factory=dict)
    active: bool = False
