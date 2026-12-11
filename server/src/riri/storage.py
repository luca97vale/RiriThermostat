"""SQLite repository (WAL, one connection, one lock).

Datetimes are stored as ISO-8601 strings in UTC (offset ``+00:00``) so that string
comparison matches chronological order; they are returned tz-aware (UTC).
"""

from __future__ import annotations

import json
import sqlite3
import threading
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import UTC, datetime, time
from pathlib import Path
from typing import Any

from riri.models import DeviceMode, Override, OverrideSource, Profile, Slot

SCHEMA = """
CREATE TABLE IF NOT EXISTS samples(
  at TEXT NOT NULL, current_temp REAL, setpoint REAL,
  heating INTEGER NOT NULL, power INTEGER NOT NULL, mode TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS idx_samples_at ON samples(at);
CREATE TABLE IF NOT EXISTS heating_intervals(
  id INTEGER PRIMARY KEY AUTOINCREMENT, start TEXT NOT NULL, "end" TEXT);
CREATE INDEX IF NOT EXISTS idx_heating_start ON heating_intervals(start);
CREATE TABLE IF NOT EXISTS events(
  at TEXT NOT NULL, kind TEXT NOT NULL, payload_json TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS profiles(
  id TEXT PRIMARY KEY, name TEXT NOT NULL, smart_start INTEGER NOT NULL,
  days_json TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS override(
  id INTEGER PRIMARY KEY CHECK (id = 1), temp REAL NOT NULL, until TEXT,
  source TEXT NOT NULL, created_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS presence(
  member TEXT PRIMARY KEY, state TEXT NOT NULL, updated_at TEXT NOT NULL, source TEXT);
CREATE TABLE IF NOT EXISTS warmup_observations(
  at TEXT NOT NULL, start_temp REAL NOT NULL, target REAL NOT NULL,
  outdoor REAL, rate REAL NOT NULL);
CREATE TABLE IF NOT EXISTS settings_kv(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);
"""

SEED_PROFILE_ID = "normale"


def to_iso(value: datetime) -> str:
    """Serialise a tz-aware datetime (converted to UTC)."""
    if value.tzinfo is None:
        raise ValueError("naive datetime not allowed")
    return value.astimezone(UTC).isoformat(timespec="microseconds")


def from_iso(value: str) -> datetime:
    return datetime.fromisoformat(value)


def _opt_iso(value: datetime | None) -> str | None:
    return None if value is None else to_iso(value)


def _opt_dt(value: str | None) -> datetime | None:
    return None if value is None else from_iso(value)


@dataclass(frozen=True, slots=True)
class SampleRow:
    at: datetime
    current_temp: float | None
    setpoint: float | None
    heating: bool
    power: bool
    mode: DeviceMode


@dataclass(frozen=True, slots=True)
class IntervalRow:
    id: int
    start: datetime
    end: datetime | None


@dataclass(frozen=True, slots=True)
class EventRow:
    at: datetime
    kind: str
    payload: dict[str, Any]


@dataclass(frozen=True, slots=True)
class PresenceRow:
    member: str
    state: str
    updated_at: datetime
    source: str | None


@dataclass(frozen=True, slots=True)
class WarmupRow:
    at: datetime
    start_temp: float
    target: float
    outdoor: float | None
    rate: float


def _days_to_json(days: dict[int, list[Slot]]) -> str:
    return json.dumps(
        {str(d): [[s.start.strftime("%H:%M"), s.temp] for s in slots] for d, slots in days.items()}
    )


def _days_from_json(raw: str) -> dict[int, list[Slot]]:
    return {
        int(d): [Slot(time.fromisoformat(start), float(temp)) for start, temp in slots]
        for d, slots in json.loads(raw).items()
    }


def seed_profile() -> Profile:
    """The default profile "Normale"."""
    weekday = [Slot(time(6, 30), 21.0), Slot(time(8, 30), 18.0),
               Slot(time(17, 30), 21.0), Slot(time(22, 30), 17.0)]
    weekend = [Slot(time(8, 0), 21.0), Slot(time(23, 0), 17.0)]
    days = {d: list(weekday) for d in range(5)} | {d: list(weekend) for d in (5, 6)}
    return Profile(id=SEED_PROFILE_ID, name="Normale", smart_start=True, days=days, active=True)


class Storage:
    """Thread-safe SQLite access."""

    def __init__(self, path: str | Path = ":memory:") -> None:
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(str(path), check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL")
            self._conn.executescript(SCHEMA)
            self._conn.commit()
        self._seed()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    @contextmanager
    def _tx(self) -> Iterator[sqlite3.Connection]:
        with self._lock:
            try:
                yield self._conn
                self._conn.commit()
            except Exception:
                self._conn.rollback()
                raise

    def _seed(self) -> None:
        if not self.list_profiles():
            self.save_profile(seed_profile())

    # --- samples -------------------------------------------------------------
    def add_sample(self, at: datetime, current_temp: float | None, setpoint: float | None,
                   heating: bool, power: bool, mode: DeviceMode) -> None:
        with self._tx() as c:
            c.execute("INSERT INTO samples VALUES (?,?,?,?,?,?)",
                      (to_iso(at), current_temp, setpoint, int(heating), int(power), str(mode)))

    @staticmethod
    def _sample(r: sqlite3.Row) -> SampleRow:
        return SampleRow(from_iso(r["at"]), r["current_temp"], r["setpoint"],
                         bool(r["heating"]), bool(r["power"]), DeviceMode(r["mode"]))

    def last_sample(self) -> SampleRow | None:
        with self._lock:
            r = self._conn.execute("SELECT * FROM samples ORDER BY at DESC LIMIT 1").fetchone()
        return self._sample(r) if r else None

    def samples_between(self, start: datetime, end: datetime) -> list[SampleRow]:
        """Samples with start <= at < end, ascending."""
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM samples WHERE at >= ? AND at < ? ORDER BY at",
                (to_iso(start), to_iso(end))).fetchall()
        return [self._sample(r) for r in rows]

    # --- heating intervals ---------------------------------------------------
    def open_interval(self, start: datetime) -> int:
        with self._tx() as c:
            cur = c.execute("INSERT INTO heating_intervals(start, \"end\") VALUES (?, NULL)",
                            (to_iso(start),))
            return int(cur.lastrowid or 0)

    def close_interval(self, interval_id: int, end: datetime) -> None:
        with self._tx() as c:
            c.execute("UPDATE heating_intervals SET \"end\" = ? WHERE id = ?",
                      (to_iso(end), interval_id))

    @staticmethod
    def _interval(r: sqlite3.Row) -> IntervalRow:
        return IntervalRow(r["id"], from_iso(r["start"]), _opt_dt(r["end"]))

    def get_open_interval(self) -> IntervalRow | None:
        with self._lock:
            r = self._conn.execute(
                "SELECT * FROM heating_intervals WHERE \"end\" IS NULL "
                "ORDER BY id DESC LIMIT 1").fetchone()
        return self._interval(r) if r else None

    def intervals_between(self, start: datetime, end: datetime) -> list[IntervalRow]:
        """Intervals overlapping [start, end) (open ones included), ascending."""
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM heating_intervals WHERE start < ? "
                "AND (\"end\" IS NULL OR \"end\" > ?) ORDER BY start",
                (to_iso(end), to_iso(start))).fetchall()
        return [self._interval(r) for r in rows]

    # --- events --------------------------------------------------------------
    def add_event(self, at: datetime, kind: str, payload: dict[str, Any] | None = None) -> None:
        with self._tx() as c:
            c.execute("INSERT INTO events VALUES (?,?,?)",
                      (to_iso(at), kind, json.dumps(payload or {})))

    def list_events(self, kind: str | None = None, limit: int = 100) -> list[EventRow]:
        sql = "SELECT * FROM events" + (" WHERE kind = ?" if kind else "")
        sql += " ORDER BY at DESC LIMIT ?"
        args: tuple[Any, ...] = (kind, limit) if kind else (limit,)
        with self._lock:
            rows = self._conn.execute(sql, args).fetchall()
        return [EventRow(from_iso(r["at"]), r["kind"], json.loads(r["payload_json"])) for r in rows]

    # --- profiles ------------------------------------------------------------
    @staticmethod
    def _profile(r: sqlite3.Row) -> Profile:
        return Profile(r["id"], r["name"], bool(r["smart_start"]),
                       _days_from_json(r["days_json"]), bool(r["active"]))

    def save_profile(self, profile: Profile) -> None:
        """Insert or update (the `active` flag is stored as given)."""
        with self._tx() as c:
            if profile.active:
                c.execute("UPDATE profiles SET active = 0")
            c.execute(
                "INSERT INTO profiles(id, name, smart_start, days_json, active) VALUES (?,?,?,?,?)"
                " ON CONFLICT(id) DO UPDATE SET name=excluded.name,"
                " smart_start=excluded.smart_start,"
                " days_json=excluded.days_json, active=excluded.active",
                (profile.id, profile.name, int(profile.smart_start),
                 _days_to_json(profile.days), int(profile.active)))

    def get_profile(self, profile_id: str) -> Profile | None:
        with self._lock:
            r = self._conn.execute("SELECT * FROM profiles WHERE id = ?", (profile_id,)).fetchone()
        return self._profile(r) if r else None

    def list_profiles(self) -> list[Profile]:
        with self._lock:
            rows = self._conn.execute("SELECT * FROM profiles ORDER BY rowid").fetchall()
        return [self._profile(r) for r in rows]

    def active_profile(self) -> Profile | None:
        with self._lock:
            r = self._conn.execute("SELECT * FROM profiles WHERE active = 1").fetchone()
        return self._profile(r) if r else None

    def set_active_profile(self, profile_id: str) -> bool:
        with self._tx() as c:
            if not c.execute("SELECT 1 FROM profiles WHERE id = ?", (profile_id,)).fetchone():
                return False
            c.execute("UPDATE profiles SET active = (id = ?)", (profile_id,))
        return True

    def delete_profile(self, profile_id: str) -> bool:
        """Delete a non-active profile; False if missing or active."""
        with self._tx() as c:
            cur = c.execute("DELETE FROM profiles WHERE id = ? AND active = 0", (profile_id,))
            return cur.rowcount > 0

    # --- override ------------------------------------------------------------
    def set_override(self, override: Override) -> None:
        with self._tx() as c:
            c.execute(
                "INSERT INTO override(id, temp, until, source, created_at) VALUES (1,?,?,?,?)"
                " ON CONFLICT(id) DO UPDATE SET temp=excluded.temp, until=excluded.until,"
                " source=excluded.source, created_at=excluded.created_at",
                (override.temp, _opt_iso(override.until), str(override.source),
                 to_iso(override.created_at)))

    def get_override(self) -> Override | None:
        with self._lock:
            r = self._conn.execute("SELECT * FROM override WHERE id = 1").fetchone()
        if not r:
            return None
        return Override(r["temp"], _opt_dt(r["until"]), OverrideSource(r["source"]),
                        from_iso(r["created_at"]))

    def clear_override(self) -> None:
        with self._tx() as c:
            c.execute("DELETE FROM override")

    # --- presence ------------------------------------------------------------
    def set_presence(self, member: str, state: str, updated_at: datetime,
                     source: str | None) -> None:
        with self._tx() as c:
            c.execute(
                "INSERT INTO presence(member, state, updated_at, source) VALUES (?,?,?,?)"
                " ON CONFLICT(member) DO UPDATE SET state=excluded.state,"
                " updated_at=excluded.updated_at, source=excluded.source",
                (member, state, to_iso(updated_at), source))

    @staticmethod
    def _presence(r: sqlite3.Row) -> PresenceRow:
        return PresenceRow(r["member"], r["state"], from_iso(r["updated_at"]), r["source"])

    def get_presence(self, member: str) -> PresenceRow | None:
        with self._lock:
            r = self._conn.execute("SELECT * FROM presence WHERE member = ?", (member,)).fetchone()
        return self._presence(r) if r else None

    def list_presence(self) -> list[PresenceRow]:
        with self._lock:
            rows = self._conn.execute("SELECT * FROM presence ORDER BY member").fetchall()
        return [self._presence(r) for r in rows]

    # --- warm-up observations ------------------------------------------------
    def add_warmup(self, at: datetime, start_temp: float, target: float,
                   outdoor: float | None, rate: float) -> None:
        with self._tx() as c:
            c.execute("INSERT INTO warmup_observations VALUES (?,?,?,?,?)",
                      (to_iso(at), start_temp, target, outdoor, rate))

    def list_warmups(self) -> list[WarmupRow]:
        with self._lock:
            rows = self._conn.execute("SELECT * FROM warmup_observations ORDER BY at").fetchall()
        return [WarmupRow(from_iso(r["at"]), r["start_temp"], r["target"], r["outdoor"], r["rate"])
                for r in rows]

    # --- key/value tables ----------------------------------------------------
    def _kv_get(self, table: str, key: str) -> str | None:
        with self._lock:
            r = self._conn.execute(f"SELECT value FROM {table} WHERE key = ?", (key,)).fetchone()
        return r["value"] if r else None

    def _kv_set(self, table: str, key: str, value: str) -> None:
        with self._tx() as c:
            c.execute(f"INSERT INTO {table}(key, value) VALUES (?,?) "
                      "ON CONFLICT(key) DO UPDATE SET value=excluded.value", (key, value))

    def get_setting(self, key: str) -> str | None:
        return self._kv_get("settings_kv", key)

    def set_setting(self, key: str, value: str) -> None:
        self._kv_set("settings_kv", key, value)

    def all_settings(self) -> dict[str, str]:
        with self._lock:
            rows = self._conn.execute("SELECT key, value FROM settings_kv").fetchall()
        return {r["key"]: r["value"] for r in rows}

    def get_meta(self, key: str) -> str | None:
        return self._kv_get("meta", key)

    def set_meta(self, key: str, value: str) -> None:
        self._kv_set("meta", key, value)
