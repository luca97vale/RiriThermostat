# S-002 Android app "RiriThermostat"

SDLC: Design + Plan. Covers REQ-010, REQ-008 AC2, REQ-002/003/006/007 (UI side).
Read first: [../requirements.md](../requirements.md), [../architecture.md](../architecture.md), ADR-0006, contract [api.graphql](api.graphql).

## Build environment (ADR-0006)
- JDK: `D:\Android\jdk25` (only JDK available; do not install another). Set `org.gradle.java.home` in `android/gradle.properties` **only if** needed; prefer `JAVA_HOME` in the build command.
- Android SDK: `D:\Android\Sdk` (platforms android-36, android-37.0; build-tools 36.0.0). Write `android/local.properties` with `sdk.dir=D\:\\Android\\Sdk` (gitignored).
- Local Gradle distribution: `D:\Android\gradle-9.9.1` — use it to generate the wrapper (`gradle wrapper --gradle-version 9.9.1`) or pin a newer version if required for Java 25.
- Pick the newest AGP / Kotlin / Compose BOM / Apollo versions that resolve from Maven and run on Java 25; use a version catalog `gradle/libs.versions.toml`. `compileSdk` = 36 (use 37 only if AGP supports it), `minSdk` = 33, `targetSdk` = compileSdk. Java/Kotlin bytecode target 17, no toolchain auto-provisioning.
- Build: `./gradlew :app:assembleDebug :app:testDebugUnitTest` (on Windows `gradlew.bat`).

## App structure (`android/app`, package `it.riri.thermostat`)
- Apollo Kotlin 4: `app/src/main/graphql/schema.graphqls` = copy of `docs/specs/api.graphql`; custom scalars mapped: DateTime → `java.time.OffsetDateTime`, Date → `java.time.LocalDate`, Time → `java.time.LocalTime` (write adapters).
- `data/`: `SettingsStore` (DataStore Preferences: serverUrl, apiToken, memberName, geofenceEnabled), `ApolloProvider` (HTTP interceptor adding `Authorization: Bearer`), `ThermostatRepository` (suspend functions returning `Result<T>`; never throws to UI).
- `ui/`: Navigation Compose with bottom bar — **Casa**, **Programma**, **Statistiche**, **Impostazioni**. ViewModels expose `StateFlow<UiState>`; Home refreshes every 30 s while visible and on pull-to-refresh.
- Theme: Material 3, dynamic color, warm orange accent for "sta scaldando".

### Casa (Home)
Big current temp; setpoint with −/+ (0.5 °C) → bottom sheet "Fino alla prossima fascia / Per 1 ora / Per 2 ore / Fino alle…" → `setSetpoint`; heating indicator; target source (Programma / Modifica temporanea fino alle HH:MM / Avvio intelligente / Assenza / Controllo sospeso + "Riprendi"); next slot "Alle 17:30 → 21,0°"; today card: hours "3 h 25 min" + 24 h bar of intervals (Canvas); offline banner if `status.online == false`; device battery low warning; power and child-lock toggles.

### Programma (Schedule)
Profile list (active marked, activate, rename, delete non-active, new/duplicate). Profile editor: 7 rows (Lun…Dom) each a 24 h bar colored by temperature; tap a day → day editor list of slots (time picker 5-min steps, temperature stepper 0.5 °C), add/delete slot (min 1), "Copia su…" multi-select days; smart start switch; Save → `saveProfile`. Fallback preview section: per day compressed bar + "errore max X°" and an info text explaining the native fallback.

### Statistiche (Stats)
Segmented control Giorno/Settimana/Mese → `heatingStats` (last 14 days / 12 weeks / 12 months) as Canvas bar chart with value labels and totals/average; temperature chart for the last 24 h / 7 days (`temperatureHistory`): room temp line, setpoint step line, heating shaded areas.

### Impostazioni (Settings)
Server URL + token (masked) with "Prova connessione"; member name; presence: enable geofence (requests fine + background location permission with rationale, then registers geofences), shows members and states; away temperature; smart start enable, max minutes, learned info (observations, rate, next pre-heat); strategy (read-only display).

### Geofencing (`geofence/`)
Play Services `GeofencingClient`: two circular geofences around home coordinates from `presence.homeLatitude/homeLongitude` (if null: "Usa posizione attuale come casa" stores coords locally and in app settings) with radii exit/enter from the server; `GeofenceBroadcastReceiver` → enqueue `PresenceWorker` (WorkManager, network constraint, retries) → `reportPresence(member, ENTER|EXIT|APPROACH)` (inner geofence ENTER = ENTER, outer EXIT = EXIT, outer ENTER = APPROACH). Re-register on boot (`RECEIVE_BOOT_COMPLETED`).

## Tests
- Unit tests (JVM): scalar adapters, schedule editing logic (pure Kotlin `ScheduleEditor` model: add/remove/copy/validate slots), duration formatting ("3 h 25 min"), chart bucket math, geofence event → PresenceEvent mapping, ViewModel state mapping with a fake repository.

## Done criteria
- `assembleDebug` and `testDebugUnitTest` succeed with JDK 25.
- All texts in Italian (strings.xml). No crash when server unreachable.
- Reviewer checklist (compile + unit tests; UI not yet run on a device): [x] REQ-010 AC1–4  [x] REQ-008 AC2  [x] UI covers REQ-002, REQ-003 (AC2/3), REQ-006 (AC2–4), REQ-007 AC4.
