"""Strawberry GraphQL schema; must match docs/specs/api.graphql exactly."""

import asyncio
import datetime as dt
from typing import Annotated, Any

import strawberry
from strawberry.types import Info

from riri import presence as presence_mod
from riri import stats as stats_mod
from riri.models import DeviceMode, OverrideSource, Slot
from riri.schedule.engine import ControlStrategy
from riri.service import RiriService

DeviceModeEnum = strawberry.enum(DeviceMode, name="DeviceMode")
OverrideSourceEnum = strawberry.enum(OverrideSource, name="OverrideSource")
StatsGroupByEnum = strawberry.enum(stats_mod.StatsGroupBy, name="StatsGroupBy")
PresenceStateEnum = strawberry.enum(presence_mod.PresenceState, name="PresenceState")
PresenceEventEnum = strawberry.enum(presence_mod.PresenceEvent, name="PresenceEvent")
ControlStrategyEnum = strawberry.enum(ControlStrategy, name="ControlStrategy")


def _opt(value: Any) -> Any:
    """Map strawberry.UNSET to None."""
    return None if value is strawberry.UNSET else value


# --- output types -------------------------------------------------------------
@strawberry.type(name="DeviceStatus")
class DeviceStatusType:
    current_temp: float | None
    setpoint: float | None
    heating: bool
    power: bool
    mode: DeviceModeEnum
    child_lock: bool
    battery_low: bool
    read_at: dt.datetime | None
    online: bool


@strawberry.type(name="Override")
class OverrideType:
    temp: float
    until: dt.datetime | None
    source: OverrideSourceEnum
    created_at: dt.datetime


@strawberry.type(name="Slot")
class SlotType:
    start: dt.time
    temp: float


@strawberry.type(name="DaySchedule")
class DayScheduleType:
    weekday: int
    slots: list[SlotType]


@strawberry.type(name="Profile")
class ProfileType:
    id: strawberry.ID
    name: str
    active: bool
    smart_start: bool
    days: list[DayScheduleType]


@strawberry.type(name="FallbackDay")
class FallbackDayType:
    weekday: int
    slots: list[SlotType]
    max_error_degrees: float


@strawberry.type(name="FallbackPreview")
class FallbackPreviewType:
    slots_per_day: int
    day_grouping: str
    days: list[FallbackDayType]
    written_at: dt.datetime | None


@strawberry.type(name="ControlState")
class ControlStateType:
    target: float | None
    target_source: str
    next_slot_at: dt.datetime | None
    next_slot_temp: float | None
    suspended: bool
    strategy: ControlStrategyEnum
    override: OverrideType | None


@strawberry.type(name="HeatingInterval")
class HeatingIntervalType:
    start: dt.datetime
    end: dt.datetime | None


@strawberry.type(name="HeatingBucket")
class HeatingBucketType:
    period_start: dt.date
    hours: float


@strawberry.type(name="TodayHeating")
class TodayHeatingType:
    date: dt.date
    hours: float
    intervals: list[HeatingIntervalType]


@strawberry.type(name="TempPoint")
class TempPointType:
    at: dt.datetime
    current_temp: float | None
    setpoint: float | None
    heating: bool


@strawberry.type(name="SmartStartInfo")
class SmartStartInfoType:
    enabled: bool
    active: bool
    observations: int
    rate_intercept: float | None
    rate_slope: float | None
    outdoor_temp: float | None
    next_preheat_at: dt.datetime | None
    next_preheat_target: float | None
    max_lead_minutes: int


@strawberry.type(name="Member")
class MemberType:
    name: str
    state: PresenceStateEnum
    updated_at: dt.datetime | None
    source: str | None


@strawberry.type(name="PresenceInfo")
class PresenceInfoType:
    enabled: bool
    away_temp: float
    all_away: bool
    members: list[MemberType]
    home_latitude: float | None
    home_longitude: float | None
    exit_radius_meters: int
    enter_radius_meters: int


@strawberry.type(name="Settings")
class SettingsType:
    poll_interval_seconds: int
    smart_start_enabled: bool
    smart_start_max_minutes: int
    presence_enabled: bool
    away_temp: float
    strategy: ControlStrategyEnum


# --- inputs -------------------------------------------------------------------
@strawberry.input(name="SlotInput")
class SlotInput:
    start: dt.time
    temp: float


@strawberry.input(name="DayScheduleInput")
class DayScheduleInput:
    weekday: int
    slots: list[SlotInput]


@strawberry.input(name="ProfileInput")
class ProfileInput:
    name: str
    smart_start: bool
    days: list[DayScheduleInput]
    id: strawberry.ID | None = strawberry.UNSET


@strawberry.input(name="SettingsInput")
class SettingsInput:
    smart_start_enabled: bool | None = strawberry.UNSET
    smart_start_max_minutes: int | None = strawberry.UNSET
    presence_enabled: bool | None = strawberry.UNSET
    away_temp: float | None = strawberry.UNSET


# --- converters ---------------------------------------------------------------
def _service(info: Info) -> RiriService:
    return info.context["service"]


async def _run(info: Info, fn, *args, **kwargs):
    """Run a blocking service call in a worker thread."""
    return await asyncio.to_thread(fn, *args, **kwargs)


def _slots(slots: list[Slot]) -> list[SlotType]:
    return [SlotType(start=s.start, temp=s.temp) for s in sorted(slots, key=lambda s: s.start)]


def _status(svc: RiriService, result) -> DeviceStatusType:
    status, online = result
    if status is None:
        return DeviceStatusType(
            current_temp=None, setpoint=None, heating=False, power=False,
            mode=DeviceMode.OFF, child_lock=False, battery_low=False, read_at=None,
            online=False)
    return DeviceStatusType(
        current_temp=status.current_temp, setpoint=status.setpoint, heating=status.heating,
        power=status.power, mode=status.mode, child_lock=status.child_lock,
        battery_low=status.battery_low, read_at=svc.local(status.read_at), online=online)


def _override(svc: RiriService, ov) -> OverrideType | None:
    if ov is None:
        return None
    return OverrideType(temp=ov.temp, until=svc.local(ov.until), source=ov.source,
                        created_at=svc.local(ov.created_at))


def _control(svc: RiriService, c) -> ControlStateType:
    return ControlStateType(
        target=c.target, target_source=c.target_source, next_slot_at=svc.local(c.next_slot_at),
        next_slot_temp=c.next_slot_temp, suspended=c.suspended, strategy=c.strategy,
        override=_override(svc, c.override))


def _profile(p) -> ProfileType:
    return ProfileType(
        id=strawberry.ID(p.id), name=p.name, active=p.active, smart_start=p.smart_start,
        days=[DayScheduleType(weekday=d, slots=_slots(p.days.get(d, []))) for d in range(7)])


def _presence(svc: RiriService, p) -> PresenceInfoType:
    return PresenceInfoType(
        enabled=p.enabled, away_temp=p.away_temp, all_away=p.all_away,
        members=[MemberType(name=m.name, state=m.state, updated_at=svc.local(m.updated_at),
                            source=m.source) for m in p.members],
        home_latitude=p.home_latitude, home_longitude=p.home_longitude,
        exit_radius_meters=p.exit_radius_meters, enter_radius_meters=p.enter_radius_meters)


def _settings(svc: RiriService) -> SettingsType:
    r = svc.runtime
    return SettingsType(
        poll_interval_seconds=svc.settings.poll_interval_seconds,
        smart_start_enabled=r.smart_start_enabled,
        smart_start_max_minutes=r.smart_start_max_minutes, presence_enabled=r.presence_enabled,
        away_temp=r.away_temp, strategy=svc.engine.strategy)


# --- queries ------------------------------------------------------------------
@strawberry.type
class Query:
    @strawberry.field
    async def status(self, info: Info) -> DeviceStatusType:
        svc = _service(info)
        return _status(svc, await _run(info, svc.get_status))

    @strawberry.field
    async def control(self, info: Info) -> ControlStateType:
        svc = _service(info)
        return _control(svc, await _run(info, svc.control))

    @strawberry.field
    async def profiles(self, info: Info) -> list[ProfileType]:
        svc = _service(info)
        return [_profile(p) for p in await _run(info, svc.list_profiles)]

    @strawberry.field
    async def profile(self, info: Info, id: strawberry.ID) -> ProfileType | None:
        svc = _service(info)
        p = await _run(info, svc.get_profile, str(id))
        return None if p is None else _profile(p)

    @strawberry.field
    async def fallback_preview(self, info: Info) -> FallbackPreviewType:
        svc = _service(info)
        result, written_at = await _run(info, svc.fallback_preview)
        return FallbackPreviewType(
            slots_per_day=result.slots_per_day, day_grouping=result.day_grouping,
            days=[FallbackDayType(weekday=d.weekday, slots=_slots(d.slots),
                                  max_error_degrees=d.max_error_degrees) for d in result.days],
            written_at=svc.local(written_at))

    @strawberry.field
    async def today_heating(self, info: Info) -> TodayHeatingType:
        svc = _service(info)
        t = await _run(info, svc.today_heating)
        return TodayHeatingType(
            date=t.date, hours=t.hours,
            intervals=[HeatingIntervalType(start=svc.local(i.start), end=svc.local(i.end))
                       for i in t.intervals])

    @strawberry.field
    async def heating_stats(
        self, info: Info, from_: Annotated[dt.date, strawberry.argument(name="from")],
        to: dt.date, group_by: StatsGroupByEnum,
    ) -> list[HeatingBucketType]:
        svc = _service(info)
        buckets = await _run(info, svc.heating_stats, from_, to, group_by)
        return [HeatingBucketType(period_start=b.period_start, hours=b.hours) for b in buckets]

    @strawberry.field
    async def temperature_history(
        self, info: Info, from_: Annotated[dt.datetime, strawberry.argument(name="from")],
        to: dt.datetime,
    ) -> list[TempPointType]:
        svc = _service(info)
        points = await _run(info, svc.temperature_history, from_, to)
        return [TempPointType(at=svc.local(p.at), current_temp=p.current_temp,
                              setpoint=p.setpoint, heating=p.heating) for p in points]

    @strawberry.field
    async def smart_start(self, info: Info) -> SmartStartInfoType:
        svc = _service(info)
        s = await _run(info, svc.smart_start_info)
        return SmartStartInfoType(
            enabled=s.enabled, active=s.active, observations=s.observations,
            rate_intercept=s.rate_intercept, rate_slope=s.rate_slope,
            outdoor_temp=s.outdoor_temp, next_preheat_at=svc.local(s.next_preheat_at),
            next_preheat_target=s.next_preheat_target, max_lead_minutes=s.max_lead_minutes)

    @strawberry.field
    async def presence(self, info: Info) -> PresenceInfoType:
        svc = _service(info)
        return _presence(svc, await _run(info, svc.presence_info))

    @strawberry.field
    async def settings(self, info: Info) -> SettingsType:
        return _settings(_service(info))


# --- mutations ----------------------------------------------------------------
@strawberry.type
class Mutation:
    @strawberry.mutation
    async def set_setpoint(
        self, info: Info, temp: float, until_next_slot: bool | None = strawberry.UNSET,
        minutes: int | None = strawberry.UNSET, until: dt.datetime | None = strawberry.UNSET,
    ) -> ControlStateType:
        svc = _service(info)
        c = await _run(info, svc.set_setpoint, temp, _opt(until_next_slot), _opt(minutes),
                       _opt(until))
        return _control(svc, c)

    @strawberry.mutation
    async def clear_override(self, info: Info) -> ControlStateType:
        svc = _service(info)
        return _control(svc, await _run(info, svc.clear_override))

    @strawberry.mutation
    async def set_power(self, info: Info, on: bool) -> DeviceStatusType:
        svc = _service(info)
        return _status(svc, await _run(info, svc.set_power, on))

    @strawberry.mutation
    async def set_child_lock(self, info: Info, on: bool) -> DeviceStatusType:
        svc = _service(info)
        return _status(svc, await _run(info, svc.set_child_lock, on))

    @strawberry.mutation
    async def resume_control(self, info: Info) -> ControlStateType:
        svc = _service(info)
        return _control(svc, await _run(info, svc.resume_control))

    @strawberry.mutation
    async def save_profile(self, info: Info, input: ProfileInput) -> ProfileType:
        svc = _service(info)
        days: dict[int, list[Slot]] = {}
        for day in input.days:
            if day.weekday in days:
                raise ValueError(f"duplicate weekday {day.weekday}")
            days[day.weekday] = [Slot(s.start, s.temp) for s in day.slots]
        pid = _opt(input.id)
        p = await _run(info, svc.save_profile, None if pid is None else str(pid), input.name,
                       input.smart_start, days)
        return _profile(p)

    @strawberry.mutation
    async def delete_profile(self, info: Info, id: strawberry.ID) -> bool:
        return await _run(info, _service(info).delete_profile, str(id))

    @strawberry.mutation
    async def activate_profile(self, info: Info, id: strawberry.ID) -> ProfileType:
        return _profile(await _run(info, _service(info).activate_profile, str(id)))

    @strawberry.mutation
    async def copy_day(self, info: Info, profile_id: strawberry.ID, from_weekday: int,
                       to_weekdays: list[int]) -> ProfileType:
        p = await _run(info, _service(info).copy_day, str(profile_id), from_weekday,
                       list(to_weekdays))
        return _profile(p)

    @strawberry.mutation
    async def report_presence(self, info: Info, member: str,
                              event: PresenceEventEnum) -> PresenceInfoType:
        svc = _service(info)
        return _presence(svc, await _run(info, svc.report_presence, member, event))

    @strawberry.mutation
    async def update_settings(self, info: Info, input: SettingsInput) -> SettingsType:
        svc = _service(info)
        await _run(
            info, svc.update_settings,
            smart_start_enabled=_opt(input.smart_start_enabled),
            smart_start_max_minutes=_opt(input.smart_start_max_minutes),
            presence_enabled=_opt(input.presence_enabled), away_temp=_opt(input.away_temp))
        return _settings(svc)


schema = strawberry.Schema(query=Query, mutation=Mutation)
