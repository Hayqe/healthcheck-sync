# Health Check Sync (Gadgetbridge fork)

> **Fork of [Mikweb2025-design/healthcheck-sync](https://github.com/Mikweb2025-design/healthcheck-sync)** that sources health data from **Gadgetbridge** instead of Google Health Connect. Tested with a **Huawei Watch GT 4**. Upstream fixes can be merged back into this fork.

Android companion app for the **Health Check** Nextcloud app. It reads the data that [Gadgetbridge](https://gadgetbridge.org/) collects from your watch or band and pushes it, by itself every few hours, to **your own Nextcloud** and nowhere else.

Why Gadgetbridge: no Google services, no Health Connect, no vendor cloud. Gadgetbridge talks to the wearable directly over Bluetooth and periodically auto-exports its database; this app reads that export.

* Read-only: steps, distance, active calories, heart rate, resting heart rate, blood oxygen (SpO₂), sleep with stages, workouts. Types the watch does not provide stay empty.
* Pairing by QR code, link or manual entry. Token kept in `EncryptedSharedPreferences`.
* HTTPS only (an opt-in switch allows plain http for private LAN addresses).
* WorkManager every 1-24 h (default 6 h) + "Sync now"; first run backfills up to 45 days; later runs re-send recent days; the cursor moves only when the server accepted the data.
* Home ring, freshness per data type, log of the last 50 syncs with plain-language errors, EN / DE / IT, dark and light.
* **No analytics, no telemetry, no ads, no Google services, no network calls except to the server you pair.**
* License: AGPL-3.0-or-later. Protocol: `android-sync-contract` v1 of the Health Check repo (`docs/server-notes.md` lists what the app sends).

## Differences from upstream

| | Upstream | This fork |
|---|---|---|
| Data source | Google Health Connect | Gadgetbridge SQLite auto-export |
| Google services | required | none |
| Devices | anything that writes to Health Connect | Huawei / Honor wearables supported by Gadgetbridge |

The rest of the pipeline (Nextcloud pairing, `android-sync-contract` payload, cursor/backfill/chunking, UI, scheduler) is unchanged from upstream.

## Setup

1. Install **Gadgetbridge** from [F-Droid](https://f-droid.org/packages/nodomain.freeyourgadget.gadgetbridge/) and pair your Huawei/Honor watch or band there.
2. In Gadgetbridge enable **Settings → Auto export** (pick an interval and location).
3. In this app, pair with your Nextcloud: Health Check → Data → Android sync → scan the QR code or paste the link.
4. In **Settings → Choose export file**, pick the exported `Gadgetbridge` file (once; the app asks for read access to it).
5. Tap **Sync now**. Automatic sync runs every few hours after that.

## Status of verification

| What | State |
|---|---|
| Unit tests (mapper, planner, chunking, pairing, errors): 37 tests | pass (`./gradlew testDebugUnitTest`) |
| Debug APK build | pass |
| Full loop with a real **Huawei Watch GT 4** + Gadgetbridge export + Nextcloud Health Check | in progress — heart rate, active calories, distance and a workout confirmed coming through; steps/sleep/SpO₂ pending more watch data |

Upstream's Health Connect emulator smoke test no longer applies: the Health Connect source has been removed.

## Limits

* The server accepts data up to 45 days old: the first sync goes back at most 45 days.
* A watch provides a subset of upstream's data types: steps, distance, active calories, heart rate, resting heart rate, SpO₂, sleep and workouts. Floors, HRV, VO₂ max, weight, body fat, blood pressure and glucose are not available from a watch and stay empty.
* Heart rate is thinned to one value per minute.
* The release APK is not minified (R8 off, by design: simple and reproducible), so it is ~54 MB. Only arm64, armeabi-v7a and x86_64 are included.
* Not on Google Play. Updates are manual (download the new APK; same signing key).

## Build

```bash
export ANDROID_HOME=/path/to/android-sdk   # platform 36, build-tools 35/36, JDK 17
./gradlew testDebugUnitTest
./gradlew assembleDebug            # app/build/outputs/apk/debug/
./gradlew assembleRelease          # signed only if ~/.android-keys/healthcheck-sync.properties exists
```

Signing keys are never in this repository. `tools/mock_server.py` is a stdlib-only mock of the ingest endpoint that validates payloads against the contract.

## Privacy in one paragraph

The app reads only the Gadgetbridge export file you choose and sends it over HTTPS to the Nextcloud you paired, using the token you created. No Google services, no Health Connect, no other server, no analytics, no crash reporting, no ads. Settings, the sync log and the encrypted token stay on the phone.

## Deutsch (kurz)

Fork, der Gesundheitsdaten (Schritte, Puls, Schlaf, SpO₂, Training …) aus **Gadgetbridge** statt Health Connect liest und automatisch an die Health-Check-App in **deiner eigenen Nextcloud** sendet. Keine Google-Dienste, kein Health Connect, kein Dritt-Server. Getestet mit einer Huawei Watch GT 4. Installation per APK (Sideload), Kopplung per QR-Code aus *Health Check → Daten → Android-Sync*, dann die exportierte Gadgetbridge-Datei in den Einstellungen wählen.

## Italiano (breve)

Fork che legge i dati sanitari (passi, battito, sonno, SpO₂, allenamenti …) da **Gadgetbridge** invece di Health Connect e li invia automaticamente all'app Health Check sulla **tua** Nextcloud. Nessun servizio Google, nessun Health Connect, nessun server di terzi. Testato con un Huawei Watch GT 4. Installazione da APK, abbinamento col QR in *Health Check → Dati → Sincronizzazione Android*, poi scegli il file Gadgetbridge esportato nelle impostazioni.
