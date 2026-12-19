# Changelog

## 0.1.1 (2026-12-19)

* Servers without pretty URLs: a 404 on the pretty ingest path is retried once with `/index.php` inserted
  and the choice is remembered for later syncs (PR #3, thanks @Hayqe). The server (Health Check 0.13.7) also
  embeds the exact ingest URL in the pairing QR now.
* Workouts: calories now include Health Connect total calories (with the missing
  `READ_TOTAL_CALORIES_BURNED` permission declared), and workout names use the session title
  (e.g. "CrossFit") instead of falling back to "Other" (PR #2, thanks @Hayqe).

## 0.1.0 (2026-12-03)

First release.

* Reads steps, distance, active calories, floors, heart rate, resting heart rate, HRV (RMSSD), SpO2, VO2 max, weight,
  body fat, blood pressure, blood glucose, sleep (with stages) and exercise sessions from Health Connect (read-only).
* Pairing by QR code (CameraX + bundled ML Kit), pairing link or manual server + token; connection test through the
  server's ping endpoint; token in EncryptedSharedPreferences; HTTPS only (opt-in "unsafe LAN" for private addresses).
* WorkManager sync every 1-24 h (default 6 h) plus "Sync now"; 30-day first backfill (max 45, the server window);
  2-hour overlap; cursor advances only after the server accepted a window; chunking, retry with back-off.
* Home ring, per-type freshness, log of the last 50 syncs with plain-language errors, settings, EN/DE/IT, dark/light.
* Implements Health Check contract `android-sync-contract` v1.
