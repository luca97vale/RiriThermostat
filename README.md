# RiriThermostat

Controller locale per il termostato **BEOK BOT-W506-WIFI** (Tuya): programmazione settimanale con fasce illimitate,
storico delle ore di riscaldamento, avvio intelligente e geolocalizzazione. L'app SmartLife continua a funzionare.

- `server/` – servizio Python per Raspberry Pi (simulatore incluso). Vedi [server/README.md](server/README.md).
- `android/` – app Android nativa "RiriThermostat". Vedi [android/README.md](android/README.md).
- `docs/` – requisiti, architettura, ADR, specifiche ([docs/plan.md](docs/plan.md)).

## Avvio rapido (PC, con il termostato simulato)
```powershell
cd server
$env:API_TOKEN="scegli-un-token"; uv run python -m riri
```
Nell'app: Impostazioni → server `http://<ip-del-pc>:8080`, token come sopra.

## Stato
Versione 0.1.0: tutto sviluppato e testato contro il simulatore. Manca l'integrazione col termostato reale
(local key, verifica dei DP, test in Wi-Fi a batteria) – vedi [CHANGELOG.md](CHANGELOG.md).
