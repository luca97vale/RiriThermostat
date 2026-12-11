from datetime import timedelta

import pytest
from fastapi.testclient import TestClient

from riri.api.app import create_app
from riri.clock import FakeClock
from riri.config import Settings
from riri.device.simulator import SimulatedW506
from riri.service import RiriService

TOKEN = "secret-token"
AUTH = {"Authorization": f"Bearer {TOKEN}"}


def make_settings(**kw) -> Settings:
    return Settings(_env_file=None, api_token=TOKEN, db_path=":memory:", **kw)


@pytest.fixture
def service(clock: FakeClock) -> RiriService:
    svc = RiriService(make_settings(presence_members="anna,marco"), clock=clock,
                      device=SimulatedW506(clock))
    svc.startup()
    svc.poll_once()
    return svc


@pytest.fixture
def client(service: RiriService):
    with TestClient(create_app(service=service, run_loop=False)) as c:
        yield c


class Gql:
    def __init__(self, client: TestClient) -> None:
        self.client = client

    def raw(self, query: str, variables: dict | None = None) -> dict:
        resp = self.client.post("/graphql", json={"query": query, "variables": variables or {}},
                                headers=AUTH)
        assert resp.status_code == 200, resp.text
        return resp.json()

    def __call__(self, query: str, variables: dict | None = None) -> dict:
        body = self.raw(query, variables)
        assert "errors" not in body, body["errors"]
        return body["data"]

    def error(self, query: str, variables: dict | None = None) -> str:
        body = self.raw(query, variables)
        assert body.get("errors"), body
        return body["errors"][0]["message"]


@pytest.fixture
def gql(client: TestClient) -> Gql:
    return Gql(client)


def full_week(temp: float = 20.0) -> list[dict]:
    return [{"weekday": d, "slots": [{"start": "06:00", "temp": temp},
                                     {"start": "22:00", "temp": 17.0}]} for d in range(7)]


# --- health / auth ---------------------------------------------------------------
def test_health_is_open(client: TestClient) -> None:
    assert client.get("/health").json() == {"status": "ok"}


def test_graphql_requires_token(client: TestClient) -> None:
    body = {"query": "{ status { power } }"}
    assert client.post("/graphql", json=body).status_code == 401
    bad = client.post("/graphql", json=body, headers={"Authorization": "Bearer nope"})
    assert bad.status_code == 401
    assert client.post("/graphql", json=body, headers=AUTH).status_code == 200


def test_graphiql_disabled_by_default(client: TestClient) -> None:
    resp = client.get("/graphql", headers={**AUTH, "Accept": "text/html"})
    assert "graphiql" not in resp.text.lower()


# --- queries ----------------------------------------------------------------------
def test_status(gql: Gql) -> None:
    s = gql("{ status { currentTemp setpoint heating power mode childLock batteryLow readAt "
            "online } }")["status"]
    assert s["power"] is True and s["online"] is True
    assert s["mode"] == "PROGRAM" and s["readAt"].endswith("+01:00")  # local tz in winter


def test_status_offline_after_three_intervals(gql: Gql, service: RiriService,
                                              clock: FakeClock) -> None:
    clock.advance(timedelta(seconds=3 * 120 + 1))
    assert gql("{ status { online } }")["status"]["online"] is False


def test_control_initial(gql: Gql) -> None:
    c = gql("{ control { target targetSource nextSlotAt nextSlotTemp suspended strategy "
            "override { temp } } }")["control"]
    assert c["target"] == 21.0 and c["targetSource"] == "schedule"
    assert c["nextSlotTemp"] == 18.0 and c["suspended"] is False
    assert c["strategy"] == "PROGRAM_HOLD" and c["override"] is None
    assert c["nextSlotAt"].startswith("2026-01-05T08:30:00")


def test_profiles(gql: Gql) -> None:
    data = gql("{ profiles { id name active smartStart days { weekday slots { start temp } } } "
               "a: profile(id: \"normale\") { name } b: profile(id: \"zzz\") { name } }")
    p = data["profiles"][0]
    assert p["id"] == "normale" and p["active"] is True
    assert [d["weekday"] for d in p["days"]] == list(range(7))
    assert p["days"][0]["slots"][0] == {"start": "06:30:00", "temp": 21.0}
    assert data["a"]["name"] == "Normale" and data["b"] is None


def test_today_heating_and_stats(gql: Gql, service: RiriService, clock: FakeClock) -> None:
    clock.advance(timedelta(minutes=5))
    service.poll_once()
    t = gql("{ todayHeating { date hours intervals { start end } } }")["todayHeating"]
    assert t["date"] == "2026-01-05" and t["hours"] >= 0
    buckets = gql('{ heatingStats(from: "2026-01-03", to: "2026-01-05", groupBy: DAY) '
                  "{ periodStart hours } }")["heatingStats"]
    assert [b["periodStart"] for b in buckets] == ["2026-01-03", "2026-01-04", "2026-01-05"]
    weeks = gql('{ heatingStats(from: "2026-01-01", to: "2026-01-31", groupBy: WEEK) '
                "{ periodStart } }")["heatingStats"]
    assert weeks[0]["periodStart"] == "2025-12-29"


def test_heating_stats_bad_range(gql: Gql) -> None:
    msg = gql.error('{ heatingStats(from: "2026-02-01", to: "2026-01-01", groupBy: DAY) '
                    "{ hours } }")
    assert "before" in msg


def test_temperature_history(gql: Gql, service: RiriService, clock: FakeClock) -> None:
    clock.advance(timedelta(minutes=30))
    service.poll_once()
    pts = gql('{ temperatureHistory(from: "2026-01-05T00:00:00+01:00", '
              'to: "2026-01-05T23:00:00+01:00") { at currentTemp setpoint heating } }'
              )["temperatureHistory"]
    assert len(pts) >= 1 and pts[0]["at"].endswith("+01:00")


def test_smart_start_presence_settings(gql: Gql) -> None:
    s = gql("{ smartStart { enabled active observations rateIntercept rateSlope outdoorTemp "
            "nextPreheatAt nextPreheatTarget maxLeadMinutes } }")["smartStart"]
    assert s["enabled"] is True and s["active"] is False and s["maxLeadMinutes"] == 120
    p = gql("{ presence { enabled awayTemp allAway members { name state updatedAt source } "
            "exitRadiusMeters enterRadiusMeters homeLatitude } }")["presence"]
    assert p["enabled"] is False and [m["name"] for m in p["members"]] == ["anna", "marco"]
    assert p["members"][0]["state"] == "UNKNOWN" and p["exitRadiusMeters"] == 5000
    st = gql("{ settings { pollIntervalSeconds smartStartEnabled smartStartMaxMinutes "
             "presenceEnabled awayTemp strategy } }")["settings"]
    assert st == {"pollIntervalSeconds": 120, "smartStartEnabled": True,
                  "smartStartMaxMinutes": 120, "presenceEnabled": False, "awayTemp": 17.0,
                  "strategy": "PROGRAM_HOLD"}


def test_fallback_preview(gql: Gql) -> None:
    f = gql("{ fallbackPreview { slotsPerDay dayGrouping writtenAt days { weekday "
            "maxErrorDegrees slots { start temp } } } }")["fallbackPreview"]
    assert f["slotsPerDay"] == 6 and f["dayGrouping"] == "7" and len(f["days"]) == 7
    assert f["writtenAt"] is not None  # written by startup()
    assert f["days"][0]["maxErrorDegrees"] == 0.0


# --- control mutations ---------------------------------------------------------------
SET = ("mutation($t: Float!, $n: Boolean, $m: Int, $u: DateTime) { setSetpoint(temp: $t, "
       "untilNextSlot: $n, minutes: $m, until: $u) { target targetSource suspended "
       "override { temp until source createdAt } } }")


def test_set_setpoint_default_until_next_slot_and_clear(gql: Gql, service: RiriService) -> None:
    c = gql(SET, {"t": 23.5})["setSetpoint"]
    assert c["target"] == 23.5 and c["targetSource"] == "override"
    assert c["override"]["source"] == "APP"
    assert c["override"]["until"].startswith("2026-01-05T08:30")
    assert service.device.read_status().setpoint == 23.5
    assert gql("{ control { override { temp } } }")["control"]["override"]["temp"] == 23.5
    cleared = gql("mutation { clearOverride { target targetSource override { temp } } }"
                  )["clearOverride"]
    assert cleared["override"] is None and cleared["targetSource"] == "schedule"
    assert cleared["target"] == 21.0


def test_set_setpoint_minutes_and_until(gql: Gql) -> None:
    c = gql(SET, {"t": 22, "m": 90})["setSetpoint"]
    assert c["override"]["until"].startswith("2026-01-05T08:30")  # 07:00 + 90 min
    c = gql(SET, {"t": 22, "u": "2026-01-05T12:00:00+01:00"})["setSetpoint"]
    assert c["override"]["until"].startswith("2026-01-05T12:00")


def test_set_setpoint_validation(gql: Gql) -> None:
    assert "exactly one" in gql.error(SET, {"t": 22, "m": 10, "n": True})
    assert "outside" in gql.error(SET, {"t": 40})
    assert "multiple" in gql.error(SET, {"t": 20.3})
    assert "positive" in gql.error(SET, {"t": 20, "m": 0})


def test_set_power_and_child_lock(gql: Gql, service: RiriService) -> None:
    s = gql("mutation { setChildLock(on: true) { childLock } }")["setChildLock"]
    assert s["childLock"] is True
    off = gql("mutation { setPower(on: false) { power } }")["setPower"]
    assert off["power"] is False
    assert gql("{ control { suspended targetSource } }")["control"] == {
        "suspended": True, "targetSource": "suspended"}
    on = gql("mutation { setPower(on: true) { power mode } }")["setPower"]
    assert on["power"] is True
    assert gql("{ control { suspended } }")["control"]["suspended"] is False


def test_resume_control(gql: Gql, service: RiriService, clock: FakeClock) -> None:
    gql("mutation { setPower(on: false) { power } }")
    c = gql("mutation { resumeControl { suspended } }")["resumeControl"]
    assert c["suspended"] is False


def test_device_unavailable_is_graphql_error(gql: Gql, service: RiriService) -> None:
    service.device.fail_next(1)
    msg = gql.error("mutation { setChildLock(on: true) { childLock } }")
    assert "unavailable" in msg


# --- profiles ---------------------------------------------------------------------------
SAVE = ("mutation($i: ProfileInput!) { saveProfile(input: $i) { id name active smartStart "
        "days { weekday slots { start temp } } } }")


def test_save_profile_create_and_update(gql: Gql) -> None:
    p = gql(SAVE, {"i": {"name": "Smart Working", "smartStart": False,
                         "days": full_week()}})["saveProfile"]
    assert p["id"] == "smart-working" and p["active"] is False and p["smartStart"] is False
    again = gql(SAVE, {"i": {"name": "Smart Working", "smartStart": True,
                             "days": full_week(19)}})["saveProfile"]
    assert again["id"] == "smart-working-2"
    upd = gql(SAVE, {"i": {"id": "smart-working", "name": "SW", "smartStart": True,
                           "days": full_week(19.5)}})["saveProfile"]
    assert upd["id"] == "smart-working" and upd["name"] == "SW"
    assert upd["days"][0]["slots"][0]["temp"] == 19.5


def test_save_profile_validation_errors(gql: Gql) -> None:
    assert "missing day" in gql.error(SAVE, {"i": {"name": "X", "smartStart": True,
                                                   "days": full_week()[:6]}})
    bad = full_week()
    bad[2]["slots"][0]["start"] = "06:03"
    assert "multiple of 5" in gql.error(SAVE, {"i": {"name": "X", "smartStart": True,
                                                     "days": bad}})
    bad = full_week()
    bad[1]["slots"] = []
    assert "at least one slot" in gql.error(SAVE, {"i": {"name": "X", "smartStart": True,
                                                         "days": bad}})
    assert "not found" in gql.error(SAVE, {"i": {"id": "nope", "name": "X", "smartStart": True,
                                                 "days": full_week()}})
    assert "empty" in gql.error(SAVE, {"i": {"name": " ", "smartStart": True,
                                             "days": full_week()}})


def test_activate_profile_changes_target(gql: Gql, service: RiriService) -> None:
    gql(SAVE, {"i": {"name": "Caldo", "smartStart": False, "days": full_week(23)}})
    p = gql('mutation { activateProfile(id: "caldo") { id active } }')["activateProfile"]
    assert p == {"id": "caldo", "active": True}
    assert gql("{ control { target } }")["control"]["target"] == 23.0
    assert service.device.read_status().setpoint == 23.0
    active = [x["id"] for x in gql("{ profiles { id active } }")["profiles"] if x["active"]]
    assert active == ["caldo"]
    assert "not found" in gql.error('mutation { activateProfile(id: "zz") { id } }')


def test_edit_active_profile_rewrites_fallback(gql: Gql, service: RiriService) -> None:
    writes: list[object] = []
    original = service.device.write_native_program
    service.device.write_native_program = lambda prog: (writes.append(prog), original(prog))[1]
    gql(SAVE, {"i": {"id": "normale", "name": "Normale", "smartStart": True,
                     "days": full_week(22)}})
    assert len(writes) == 1


def test_copy_day(gql: Gql) -> None:
    gql(SAVE, {"i": {"name": "Copia", "smartStart": True, "days": full_week()}})
    q = ("mutation($t: [Int!]!) { copyDay(profileId: \"normale\", fromWeekday: 0, "
         "toWeekdays: $t) { days { weekday slots { start temp } } } }")
    p = gql(q, {"t": [5, 6]})["copyDay"]
    assert p["days"][5]["slots"] == p["days"][0]["slots"] == p["days"][6]["slots"]
    assert "invalid weekday" in gql.error(q, {"t": [7]})


def test_delete_profile(gql: Gql) -> None:
    assert "active" in gql.error('mutation { deleteProfile(id: "normale") }')
    gql(SAVE, {"i": {"name": "Tmp", "smartStart": True, "days": full_week()}})
    assert gql('mutation { deleteProfile(id: "tmp") }')["deleteProfile"] is True
    assert "not found" in gql.error('mutation { deleteProfile(id: "tmp") }')


# --- presence / settings -------------------------------------------------------------------
def test_report_presence(gql: Gql) -> None:
    q = ("mutation($m: String!, $e: PresenceEvent!) { reportPresence(member: $m, event: $e) "
         "{ allAway members { name state source } } }")
    assert "unknown presence member" in gql.error(q, {"m": "bob", "e": "EXIT"})
    r = gql(q, {"m": "anna", "e": "EXIT"})["reportPresence"]
    assert r["allAway"] is False and r["members"][0] == {
        "name": "anna", "state": "AWAY", "source": "geofence"}
    gql("mutation { updateSettings(input: {presenceEnabled: true, awayTemp: 16}) "
        "{ presenceEnabled awayTemp } }")
    r = gql(q, {"m": "marco", "e": "EXIT"})["reportPresence"]
    assert r["allAway"] is True
    c = gql("{ control { target targetSource override { source until } } }")["control"]
    assert c["target"] == 16.0 and c["override"] == {"source": "PRESENCE", "until": None}
    gql(q, {"m": "anna", "e": "ENTER"})
    assert gql("{ control { override { source } } }")["control"]["override"] is None


def test_update_settings(gql: Gql) -> None:
    s = gql("mutation { updateSettings(input: {smartStartEnabled: false, "
            "smartStartMaxMinutes: 60}) { smartStartEnabled smartStartMaxMinutes awayTemp } }"
            )["updateSettings"]
    assert s == {"smartStartEnabled": False, "smartStartMaxMinutes": 60, "awayTemp": 17.0}
    assert gql("{ smartStart { enabled maxLeadMinutes } }")["smartStart"] == {
        "enabled": False, "maxLeadMinutes": 60}
    assert "away_temp" in gql.error("mutation { updateSettings(input: {awayTemp: 50}) "
                                    "{ awayTemp } }")


def test_unknown_field_is_graphql_error_not_500(gql: Gql) -> None:
    assert gql.raw("{ nope }").get("errors")


def test_set_setpoint_while_suspended_resumes_control(gql: Gql, service: RiriService) -> None:
    service.device.set_power(False)  # external OFF
    service.clock.advance(timedelta(seconds=120))
    service.poll_once()
    assert gql("{ control { suspended } }")["control"]["suspended"] is True
    c = gql(SET, {"t": 22.5})["setSetpoint"]
    assert c["suspended"] is False and c["target"] == 22.5
    assert c["targetSource"] == "override"
    status = service.device.read_status()
    assert status.power is True and status.setpoint == 22.5
