# Vault Health Exporter

Save **Health Connect** records, workout routes and daily summaries to a folder you choose. Keep the files on your phone, sync the folder with Syncthing, or send exports to an HTTPS receiver you control.

[Download the latest APK](https://github.com/irontiga/vault-health-exporter/releases/latest/download/app-release.apk) · [Set up a receiver](receiver/README.md) · [Build from source](#build-from-source)

Local export works offline. Server sync is optional and off by default. No app account, analytics or ads.

```
Health Connect ──► Vault Health Exporter ──► <your folder>/snapshots/*.ndjson
                                             <your folder>/deltas/*.ndjson
                                             <your folder>/Summaries/YYYY-MM-DD.md
```

- Package: `com.vaulthealth.exporter`
- Min SDK 26 · target Android 14 (API 34) · compiled against SDK 36
- Kotlin · Jetpack Compose · Room · DataStore · WorkManager · AndroidX Health Connect

---

## Experimental in 0.2.1 · Help test per-workout GPS

Can you try this on a phone with **Health Connect from Google Play**, especially Android 9–13? Reports from devices with built-in Health Connect are welcome too. [Share a test result](https://github.com/irontiga/vault-health-exporter/issues/new) or [open a pull request](https://github.com/irontiga/vault-health-exporter/compare). We'd particularly like help with provider differences, consent cancellation, rotation and device tests.

1. Use a workout whose source saved GPS to Health Connect. Choose a private folder, allow exercise reads and enable **Settings → Export options → GPS routes**. Include **ExerciseSession** in Record types. Leave server sync off for a local-only test.
2. Under **Individual routes · Experimental**, tap **Choose workout**. Only sessions from the last year that Health Connect reports as needing consent can appear. History permissions and provider limits can shorten this window.
3. Choose by time and source, tap **Request this route**, then cancel. There should be no new route file. Open the picker again, select that workout and approve sharing. The system may offer ongoing access. The individual action exports only the chosen workout.
4. Check **Activity → Local files** for a GPS routes entry. The app saves a route patch with the original workout ID, timestamps and points. Server sync, if on, also sends it to your receiver. Already readable routes have a separate bulk action. A repeated identical route patch should be skipped.

Tell us the Android version, Health Connect provider and version, source app, what you tapped, what the consent screen offered, and whether the export succeeded. **Keep location and health data private.** Don't attach exports, maps, workout IDs, private URLs, tokens or unredacted screenshots. Use synthetic fixtures for PRs.

This is an experimental foreground flow. Provider support and prompt options vary. It cannot recover missing GPS, increase sampling frequency or automatically grant access. Heart rate stays at the timestamps provided by Health Connect. See [Android’s route consent contract](https://developer.android.com/reference/kotlin/androidx/health/connect/client/contracts/ExerciseRouteRequestContract).

## What's new in 0.2.0

- **Overview** shows the last local export, counts by record type, the latest upload, and the most recent scan. A scan can find no new files. It never changes the last upload time.
- **Activity → Local files** shows up to 100 recent exports. Tap for changes, deletions, summaries, full path, verification and SHA-256. Type breakdowns start with exports made in 0.2.0. Counts describe records, not measurements such as steps taken.
- **Activity → Transfers** keeps the last 50 receiver events. Uploaded means a successful PUT followed by a matching GET. Matched means the receiver already had those bytes. Confirmed can also refer to older saved receipts. Unconfirmed is not proof a file is missing.
- **Settings** groups permissions, snapshot ranges, automation, data types, GPS and receiver controls. Changing the receiver or its token resets its transfer history and rechecks the folder.

**Setting up a webhook?** Start with the [agent setup guide](receiver/README.md), [Cloudflare Worker](receiver/worker.mjs) and [synthetic smoke test](receiver/smoke.mjs). Other HTTPS servers can implement the same [file protocol](receiver/README.md#wire-contract-for-any-https-server).

## Features

- **Onboarding** — pick the destination folder once via Storage Access Framework; the grant is
  persisted across reboots.
- **Historical snapshot** — one immutable NDJSON file (header → one native record per line →
  manifest) plus a `sha256sum`-compatible `.sha256`, over `30d` / `90d` / `365d` / **All time** /
  a custom range.
- **Incremental deltas** — driven by Health Connect **change tokens**, with upsert records and
  deletion tombstones. When there are new records, the app writes the file and checksum before advancing the change token.
- **Daily summaries** — deterministic Markdown, no LLM, no raw data embedded. Empty days produce
  no note.
- **Scheduled export** — daily or weekly via WorkManager, with catch-up after reboots.
- **Watcher** — optional foreground service that polls for changes every 1/5/15 minutes for
  near-immediate export. Health Connect has no push API (and WorkManager's floor is 15 minutes),
  so a short poll is the only way to get close to real time; it is off by default.
- **Record types** — choose from 41 supported types. Only data made available by Health Connect can be exported.
- **GPS routes** — once granted access, the foreground watcher can collect routes for new exercise sessions. You can also grant access and export routes from Settings. Scheduled jobs omit GPS points. See [Exercise routes](#exercise-routes-gps).
- **Optional server sync** — push NDJSON snapshot/delta files directly to a self-hosted HTTPS endpoint (token auth, checksum verified, retry on next sync) while keeping local files for Syncthing backup.

---

## Privacy

- Local export works with no network access. Optional **Server sync** uses the `INTERNET`
  permission and only talks to the user-configured self-hosted URL (with a token); there are
  no built-in accounts, analytics or ads. Your receiver may use cloud storage. `ACCESS_NETWORK_STATE` is stripped.
- Backups are disabled (`allowBackup=false`). The app keeps configuration (including the upload token), export and transfer history, pending route information and change tokens in private app storage. Protect your export folder and server separately.

---

## Install

Download `app-release.apk` from the [latest release](https://github.com/irontiga/vault-health-exporter/releases/latest), copy it to your
phone, allow "install unknown apps" for the app you open it with, and install.

Or over ADB:

```bash
adb install -r app-release.apk
```

### First run

1. In **Overview**, choose a private folder, then grant the Health Connect access you want. Under **Settings** grant history for older data and background reads for scheduled exports. Choose record types and GPS preferences before exporting.
2. Create your first 30-day snapshot from **Overview** or select a range in **Settings → Full snapshot**. The app creates `snapshots/`, `deltas/` and `Summaries/` in the chosen folder.
3. Use **Check for changes** or configure the watcher or a daily/weekly schedule in **Settings → Automation**.
4. Optional: [set up a receiver](receiver/README.md). Enter its HTTPS base URL and token in **Settings → Server sync** and use **Save & sync now**. This includes **all eligible files already in the chosen folder**, even prior GPS and other health exports. Local files remain in place. Use **Recheck all files** to check the receiver again, including previously confirmed files.

---

## Output

### `snapshots/health-connect-2026-04-16_to_2026-09-14.ndjson`

NDJSON: a header line, one native record per line, then a manifest.

```json
{"schema":"vault-health-exporter/ndjson","version":1,"kind":"snapshot","exported_at":"…","source":"health-connect","requested_range":{"start":"…","end":"…","timezone":"Pacific/Auckland"},"change_token_before":"…","app":{"name":"Vault Health Exporter","version":"0.0.1"}}
{"id":"ce06d323-…","type":"ExerciseSession","source_package":"com.xiaomi.wearable","start_time":"…","end_time":"…","zone_offset":"+12:00","values":{"exerciseType":"running"},"stages":[],"route":{"state":"available","points":[{"t":"…","lat":-43.5212,"lon":172.5646}]}}
{"kind":"manifest","record_total":79677,"record_counts":{"Steps":13275,"…":0},"issue_counts":{"route_consent_required":14},"checksum":{"algorithm":"sha256","scope":"payload_excluding_manifest","value":"…"}}
```

- `manifest.checksum` covers the **payload** (header + records, excluding the manifest line).
- The sibling `.ndjson.sha256` covers the **whole file** including the final newline, in the format `<hex>  <filename>`.
- **Upgrade note** — older streamed snapshots used SHA-256 twice for the manifest and sidecar (the second pass hashed the raw digest bytes). Version 0.2.0 writes standard single-pass hashes. It recognizes legacy snapshot sidecars without modifying old files. The receiver always uses the standard whole-file digest.

### `deltas/health-connect-delta-2026-09-15T020000Z.ndjson`

Same shape; body lines are bare upsert records, and deletions are tombstones:

```json
{"op":"delete","id":"…","deleted_at":"2026-09-15T01:59:00Z"}
```

Route imports are written here too, as `health-connect-route-<timestamp>.ndjson`.

### `Summaries/2026-09-14.md`

```markdown
---
date: 2026-09-14
generated_by: vault-health-exporter
source: health-connect
---
# Health Summary — 2026-09-14

- Steps: 8432
- Distance: 6.21 km
- Exercise: 47 min (2 sessions)
- Sleep: 7h 12m (deep 1h 20m, REM 1h 05m)
- Heart rate: avg 62 bpm (min 48, max 141)
- Weight: 74.2 kg

## Workouts
- 2026-09-14 06:30–07:15 Run 45 min `id=…` `route=available`
```

Sleep is attributed to the day you woke up.

---

## Permissions

Requested on demand from the app (**Settings → Health Connect → Grant**), plus two special grants
(`Read health data history`, `Read health data in background`) and `ACTIVITY_RECOGNITION`
for steps/distance.

Health Connect has no separate cadence permission: steps cadence is governed by `READ_STEPS`
and cycling cadence by `READ_EXERCISE`.

### Exercise routes (GPS)

Routes are only read in the foreground and written to their own immutable file; the foreground
watcher collects them for new sessions once route access is granted, while WorkManager
background work records `consent_required`/`no_data` and never collects routes.

Where the data comes from matters:

- **Strava cannot help.** Its manifest declares `WRITE_DISTANCE`, `WRITE_EXERCISE`,
  `WRITE_TOTAL_CALORIES_BURNED` and `READ_WEIGHT` — there is **no `WRITE_EXERCISE_ROUTE`**, so it
  never writes GPS to Health Connect.
- **Mi Fitness can** (`WRITE_EXERCISE_ROUTE`). Enable its Health Connect sharing so routes land in
  Health Connect, then the app can read them.
- If Health Connect holds no route for a session, nothing can be exported for it; the manifest
  issue counters (`route_consent_required`, `route_no_data`) report this honestly.

---

## Reliability

- Immutable exports use temporary files and unique final names. Snapshot verification reads back the renamed file.
- A snapshot of an already exported date range is normally skipped while the file and a valid change token remain. A missing or invalid token allows a fresh snapshot of the same dates.
- Expired/invalid change tokens surface a clear "run a fresh snapshot" prompt — never guessed.
- WorkManager periodic work plus a boot/app-open catch-up job covers missed runs and reboots.

---

## Build from source

Requires JDK 17 and the Android SDK (platform 36, build-tools 36.0.0).

```bash
./gradlew :core:test            # pure-JVM unit tests, no device needed
./gradlew :app:assembleDebug    # debug-signed APK
./gradlew :app:assembleRelease  # release-signed APK (uses keystore.properties)
```

### Signing

`keystore.properties` (git-ignored) points at a keystore:

```properties
storeFile=../keystore/sideload.p12
storePassword=…
keyAlias=vaulthealth
keyPassword=…
```

Without it, `assembleRelease` produces an unsigned APK and only `assembleDebug` is signed.

---

## Layout

```
health-exporter/
├── core/   pure Kotlin/JVM — models, NDJSON codec, checksums, dedup, token policy, summaries
├── receiver/   Cloudflare Worker, deployment guide and protocol test
└── app/    Android — Health Connect, SAF writer, Room, DataStore, WorkManager, Compose UI
```

Run `:core:test` for the JVM suite and follow [the receiver guide](receiver/README.md) for the HTTP tests.

---

## Known limitations

- Route/GPS availability depends entirely on what source apps write into Health Connect.
- Individual GPS consent requires a compatible Health Connect provider. Test on your device before depending on this experimental flow for a workout.
- There is no managed cloud account or hosted dashboard. You control the optional receiver and its retention policy.

---

## Licence

Provided as-is for personal use.
