# RiriThermostat Android app

Kotlin + Jetpack Compose, package `it.riri.thermostat`, minSdk 33, compileSdk 37, targetSdk 36.

## Build (JDK 25 only, ADR-0006)
```
set JAVA_HOME=D:\Android\jdk25
gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```
`local.properties` (gitignored) must contain `sdk.dir=D:/Android/Sdk`. Gradle user home on this machine: `D:\Android\gradle-home`.

## Versions
| Component | Version |
|---|---|
| Gradle (wrapper) | 9.9.1 |
| Android Gradle Plugin | 9.5.1 (built-in Kotlin, no kotlin-android plugin) |
| Kotlin | 2.4.21 (Compose compiler plugin same version) |
| Compose BOM | 2026.09.00 |
| Lifecycle / Navigation Compose | 2.11.0 / 2.10.2 |
| DataStore / WorkManager / Play Services Location | 1.3.0 / 2.12.0 / 21.4.0 |
| Apollo Kotlin | 4.4.4 |
| kotlinx-coroutines | 1.11.0 |

## Notes
- Java 25 workaround: none needed beyond these versions. Bytecode target is 17 (`compileOptions` + `kotlin.compilerOptions.jvmTarget`); no toolchain is configured, so nothing is provisioned.
- compileSdk is 37 because lifecycle 2.11 / core 1.19 require it. Compose BOM 2026.12.00 requires SDK 37.1 (not installed), so 2026.09.00 is used.
- Apollo schema is a copy of `docs/specs/api.graphql` (`app/src/main/graphql/schema.graphqls`); keep it in sync.
- Cleartext HTTP is allowed (LAN server without TLS).
