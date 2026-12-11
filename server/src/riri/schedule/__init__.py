"""Schedule model and native fallback compression."""

from riri.schedule.fallback import FallbackDay, FallbackResult, compress, compress_day
from riri.schedule.model import (
    ScheduleValidationError,
    copy_day,
    next_boundary,
    target_at,
    validate_days,
    validate_profile,
    validate_slots,
)

__all__ = [
    "FallbackDay", "FallbackResult", "ScheduleValidationError", "compress", "compress_day",
    "copy_day", "next_boundary", "target_at", "validate_days", "validate_profile",
    "validate_slots",
]
