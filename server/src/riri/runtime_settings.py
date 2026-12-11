"""Runtime-changeable settings: settings_kv value if present, else the env default."""

from __future__ import annotations

from typing import Any

from riri.config import Settings
from riri.schedule.model import MAX_TEMP, MIN_TEMP, TEMP_STEP
from riri.storage import Storage

KEYS = ("smart_start_enabled", "smart_start_max_minutes", "presence_enabled", "away_temp")
MAX_LEAD_LIMIT = 24 * 60
_TRUE = {"1", "true", "yes", "on"}


class RuntimeSettings:
    def __init__(self, settings: Settings, storage: Storage) -> None:
        self.settings = settings
        self._storage = storage

    def _raw(self, key: str) -> str | None:
        return self._storage.get_setting(key)

    @property
    def smart_start_enabled(self) -> bool:
        raw = self._raw("smart_start_enabled")
        return self.settings.smart_start_enabled if raw is None else raw.lower() in _TRUE

    @property
    def smart_start_max_minutes(self) -> int:
        raw = self._raw("smart_start_max_minutes")
        return self.settings.smart_start_max_minutes if raw is None else int(raw)

    @property
    def presence_enabled(self) -> bool:
        raw = self._raw("presence_enabled")
        return self.settings.presence_enabled if raw is None else raw.lower() in _TRUE

    @property
    def away_temp(self) -> float:
        raw = self._raw("away_temp")
        return self.settings.away_temp if raw is None else float(raw)

    def update(self, **changes: Any) -> None:
        """Validate and persist the given settings (None values are ignored)."""
        changes = {k: v for k, v in changes.items() if v is not None}
        unknown = set(changes) - set(KEYS)
        if unknown:
            raise ValueError(f"unknown setting(s): {', '.join(sorted(unknown))}")
        for key in ("smart_start_enabled", "presence_enabled"):
            if key in changes and not isinstance(changes[key], bool):
                raise ValueError(f"{key} must be a boolean")
        if "smart_start_max_minutes" in changes:
            v = changes["smart_start_max_minutes"]
            if isinstance(v, bool) or not isinstance(v, int) or not 0 <= v <= MAX_LEAD_LIMIT:
                raise ValueError(f"smart_start_max_minutes must be an integer 0-{MAX_LEAD_LIMIT}")
        if "away_temp" in changes:
            t = float(changes["away_temp"])
            if not MIN_TEMP <= t <= MAX_TEMP or abs(t / TEMP_STEP - round(t / TEMP_STEP)) > 1e-9:
                raise ValueError(f"away_temp must be {MIN_TEMP}-{MAX_TEMP} in steps of {TEMP_STEP}")
            changes["away_temp"] = t
        for key, value in changes.items():
            text = str(value).lower() if isinstance(value, bool) else str(value)
            self._storage.set_setting(key, text)
