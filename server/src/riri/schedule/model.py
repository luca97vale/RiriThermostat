"""Schedule model: validation, target resolution, boundaries, day copy."""

from __future__ import annotations

from collections.abc import Iterable, Mapping, Sequence
from dataclasses import replace
from datetime import datetime, time, timedelta

from riri.models import Profile, Slot

MIN_TEMP = 5.0
MAX_TEMP = 35.0
TEMP_STEP = 0.5
TIME_STEP_MINUTES = 5
WEEKDAY_NAMES = ("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")


class ScheduleValidationError(ValueError):
    """Raised when a schedule (profile, day or slot) is invalid."""


def validate_slots(slots: Sequence[Slot], label: str = "day") -> None:
    """Validate the slots of one day (any order accepted)."""
    if not slots:
        raise ScheduleValidationError(f"{label}: at least one slot is required")
    seen: set[time] = set()
    for slot in slots:
        at = slot.start.strftime("%H:%M")
        if slot.start.second or slot.start.microsecond or slot.start.minute % TIME_STEP_MINUTES:
            raise ScheduleValidationError(
                f"{label}: slot start {at} must be a multiple of {TIME_STEP_MINUTES} minutes")
        if slot.start in seen:
            raise ScheduleValidationError(f"{label}: duplicate slot start {at}")
        seen.add(slot.start)
        if not MIN_TEMP <= slot.temp <= MAX_TEMP:
            raise ScheduleValidationError(
                f"{label}: temperature {slot.temp} at {at} outside {MIN_TEMP}-{MAX_TEMP} C")
        if abs(slot.temp / TEMP_STEP - round(slot.temp / TEMP_STEP)) > 1e-9:
            raise ScheduleValidationError(
                f"{label}: temperature {slot.temp} at {at} must be a multiple of {TEMP_STEP}")


def validate_days(days: Mapping[int, Sequence[Slot]]) -> None:
    """Validate a full week: exactly weekdays 0..6, each with valid slots."""
    for weekday in days:
        if not 0 <= weekday <= 6:
            raise ScheduleValidationError(f"invalid weekday {weekday} (expected 0-6)")
    for weekday in range(7):
        if weekday not in days:
            raise ScheduleValidationError(f"{WEEKDAY_NAMES[weekday]}: missing day")
        validate_slots(days[weekday], WEEKDAY_NAMES[weekday])


def validate_profile(profile: Profile) -> None:
    validate_days(profile.days)


def sorted_slots(slots: Iterable[Slot]) -> list[Slot]:
    return sorted(slots, key=lambda s: s.start)


def _day_slots(profile: Profile, weekday: int) -> list[Slot]:
    slots = profile.days.get(weekday)
    if not slots:
        raise ScheduleValidationError(f"{WEEKDAY_NAMES[weekday]}: no slots in profile")
    return sorted_slots(slots)


def target_at(profile: Profile, when: datetime) -> float:
    """Target temperature at `when` (interpreted in its own timezone).

    Before the first slot of the day the last slot of the previous day applies.
    """
    weekday = when.weekday()
    current = when.time()
    earlier = [s for s in _day_slots(profile, weekday) if s.start <= current]
    if earlier:
        return earlier[-1].temp
    return _day_slots(profile, (weekday - 1) % 7)[-1].temp


def next_boundary(profile: Profile, when: datetime) -> tuple[datetime, float]:
    """The next slot start strictly after `when` and its temperature (wraps across week)."""
    current = when.time()
    for offset in range(8):
        day = when.date() + timedelta(days=offset)
        for slot in _day_slots(profile, day.weekday()):
            if offset > 0 or slot.start > current:
                return datetime.combine(day, slot.start, tzinfo=when.tzinfo), slot.temp
    raise ScheduleValidationError("profile has no slots")  # unreachable for valid profiles


def copy_day(profile: Profile, source: int, targets: Iterable[int]) -> Profile:
    """Return a new profile with day `source` copied onto each of `targets`."""
    slots = _day_slots(profile, source)
    days = {d: list(s) for d, s in profile.days.items()}
    for target in targets:
        if not 0 <= target <= 6:
            raise ScheduleValidationError(f"invalid weekday {target} (expected 0-6)")
        days[target] = [replace(s) for s in slots]
    return replace(profile, days=days)
