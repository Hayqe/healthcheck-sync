# Notes for the Health Check server (what the app really sends)

Source of truth is `docs/android-sync-contract.md` in the Health Check repo (payload v1). This file lists what the
Android app does on top of it, for whoever maintains the server side.

## Requests

| What | How |
|---|---|
| Pairing check | `GET {server}/apps/healthcheck/api/ingest/ping` with `Authorization: Bearer hc_…`. Expects `200 {"ok":true,...}`; `user_label` (optional) is shown on the pairing screen. |
| Sync | `POST {server}/apps/healthcheck/api/ingest`, `Content-Type: application/json; charset=utf-8`, **no gzip** (the server reads `php://input` raw), at most one request per chunk. |
| User agent | `HealthCheckSync/<versionName>` (e.g. `HealthCheckSync/0.1.0`; the debug build reports the same number). |
| Auth header | `Authorization: Bearer <token>` only (not `X-HC-Token`). |
| Redirects | **not followed** (a redirect to http would leak the token). A 3xx is shown to the user as "use the final https address". |
| Device label | `device.label` = `Build.MODEL` (e.g. `Pixel 8`), `device.model` = `MANUFACTURER MODEL`, `device.os` = `Android <release>`, `device.app` = versionName. |

## Body details

* `since` / `until` bound the window that was read. Windows are at most 7 local days, oldest first, contiguous.
* `hourly.*`: output of `aggregateGroupByDuration(1 h)` per metric (steps, distanceM, activeKcal, floors). Buckets are
  aligned to the local hour; the offset is the bucket's `zoneOffset`. Zero buckets are not sent. The current partial
  hour is sent too and re-sent later with a larger value (server keeps the larger one, per contract).
* `days[]`: `restingHr`, `hrv`, `spo2`, `bodyFatPct` = mean (rest/hrv/spo2) or latest (vo2max/bodyFat/weight) of the
  local day. `weightKg` is sent in `days` **and** as `samples.weight` (same values; idempotent).
* `samples.heartRate`: one value per minute (mean of the raw samples; values outside 20..250 dropped).
* `samples.sleep`: one entry per stage; stage ids map `1,7→awake 2→sleeping 3→out_of_bed 4→light 5→deep 6→rem else unknown`;
  a session without stages becomes one `sleeping` entry. Sessions overlapping the window are sent whole.
* `samples.glucose`: `mgdl` plus `meal` (`general|fasting|before_meal|after_meal`, omitted when unknown).
* `samples.workouts`: `type` is the session `title` when present (the original name, e.g. "CrossFit"), otherwise a
  readable name derived from the exercise type (`Running`, `Biking`, `StrengthTraining`, ...; `Other` if unknown).
  `distanceM`, `kcal` and `hrAvg` come from a Health Connect aggregate over the session, restricted to the session's
  own `dataOrigin` (records from other apps, e.g. the phone tracker, are ignored). `kcal` prefers total over active
  energy from the same origin, with a raw-record fallback when the aggregate is empty; omitted when not
  permitted/available. When `SpeedRecord` samples exist for the session origin (Fitbit writes speed instead of a
  usable distance record for cycling), distance is also integrated from them and the larger value is sent; this needs
  the supplementary `READ_SPEED` permission.
* Blood pressure `pulse` and weight `fatPct` are not sent.

## Cursor and retries (client behaviour)

* First run: backfill N days (default 30, **max 45**: the server window), from local midnight.
* Later runs: `since = min(last successful until - 2 h, start of yesterday)`; the cursor moves only after the server
  accepted every part of a window (HTTP 2xx and `ok != false`).
* 413: the part is halved and re-sent. 5xx / network: 3 tries (2 s, 4 s) inside the run, then WorkManager back-off
  (exponential, 1 min base). 401/403/400: not retried; shown in plain language in the log.
* **429 is not retried inside a run**; the next WorkManager run continues from the cursor. A 365-day backfill cannot
  exist because of the 45-day server window; a 45-day first run is about 7 requests.
* Chunking: parts of at most 12 000 rows (the heart-rate list is the only one that realistically needs it).

## Data the server may rely on

* Every timestamp is ISO 8601 with offset (`yyyy-MM-dd'T'HH:mm:ssXXX`, `Z` for UTC).
* The app never sends data older than 44 local days.
* Requests are idempotent: the same window re-sent produces byte-identical JSON for unchanged data. A workout re-sent
  with corrected values (`distanceM`, `kcal`, `hrAvg`) updates the stored workout of the same start time/source; the
  response reports it in `workouts_updated`.
