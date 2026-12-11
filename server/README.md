# RiriThermostat server

Python 3.12 service that controls a BEOK BOT-W506-WIFI (Tuya) thermostat: device adapter
(real Tuya or a built-in simulator), SQLite history, weekly scheduler with profiles, smart start,
presence, and a token-protected GraphQL API (`/graphql`). `GET /health` is open.
The API contract is `docs/specs/api.graphql`; `server/schema.graphql` is the exported schema.

## Run on a PC with the simulator

```bash
cd server
uv sync
cp .env.example .env          # set API_TOKEN to something random; DEVICE=simulator is the default
uv run python -m riri         # http://localhost:8080
curl localhost:8080/health
curl -H "Authorization: Bearer <API_TOKEN>" -H "Content-Type: application/json" \
     -d '{"query":"{ status { currentTemp setpoint heating online } }"}' localhost:8080/graphql
```

`SIM_SPEED` accelerates the simulated room, `SIM_OUTDOOR_TEMP` sets the outdoor temperature.
Set `DEBUG=1` to enable GraphiQL on `/graphql` (requests still need the bearer token).

Tests and lint: `uv run pytest -q` and `uv run ruff check .`.
Regenerate the schema after API changes: `uv run python -m riri.export_schema`
(a test fails if `schema.graphql` is stale or differs from `docs/specs/api.graphql`).

## Raspberry Pi Zero 2 W setup

1. Raspberry Pi OS Lite (64-bit), network configured, same LAN as the thermostat.
2. Install uv: `curl -LsSf https://astral.sh/uv/install.sh | sh`, then make it system-wide:
   `sudo cp ~/.local/bin/uv /usr/local/bin/uv`.
3. Create the service user and deploy the code:
   ```bash
   sudo useradd --system --create-home --home-dir /opt/riri --shell /usr/sbin/nologin riri
   sudo mkdir -p /opt/riri && sudo git clone <repo-url> /opt/riri   # or copy the repo
   sudo chown -R riri:riri /opt/riri
   cd /opt/riri/server && sudo -u riri uv sync --no-dev
   ```
4. Configure: `sudo -u riri cp .env.example .env`, then edit `/opt/riri/server/.env`
   (`API_TOKEN`, `DEVICE`, `TUYA_*`, `LATITUDE`/`LONGITUDE`, `DB_PATH=/opt/riri/server/riri.sqlite3`).
   Keep it private: `chmod 600 .env`.
5. Install the systemd unit:
   ```bash
   sudo cp deploy/riri.service /etc/systemd/system/riri.service
   sudo systemctl daemon-reload && sudo systemctl enable --now riri
   journalctl -u riri -f
   ```

## Remote access (WireGuard)

Do not expose port 8080 to the internet. Run a WireGuard server on the home router (or on the Pi),
connect the phone through the tunnel, and point the app at `http://<pi-lan-or-tunnel-ip>:8080`.
The bearer token is a second layer, not a substitute for the VPN (the API is plain HTTP).

## Getting the Tuya local key (real-device integration, deferred)

Real-device integration is the last project step; until then use `DEVICE=simulator`.
When ready:

1. Pair the thermostat in the Smart Life app and give it a fixed IP (DHCP reservation).
2. Create a project on the Tuya IoT Platform (iot.tuya.com), link the Smart Life account
   (Devices > Link Tuya App Account), and note the Access ID/Secret.
3. Run `uv run python -m tinytuya wizard` and enter the Access ID/Secret; it writes
   `devices.json` with the `id` and `key` of each device. Put them in `.env` as
   `TUYA_DEVICE_ID`, `TUYA_LOCAL_KEY`, and the LAN address as `TUYA_IP`. Set `DEVICE=tuya`.
4. Re-pairing the device in Smart Life changes the local key: repeat the wizard.
5. Verify the data points (`TUYA_DP_MAP`) and that the battery-powered device answers on the LAN
   at the chosen `POLL_INTERVAL_SECONDS`.
