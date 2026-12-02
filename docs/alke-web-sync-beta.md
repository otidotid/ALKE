# ALKE Web Sync — daily-metric integration beta

Draft, not production-ready. Base: ALKE main 08939a59928735117c969792c281114fba41765c (679).
No version bump, release, signing, actual health upload or main merge.

- Me > Data Management > Web Sync; opt-in, initially off.
- Existing WhoopRepository.daysMerged(activeDeviceId) provides daily rows, preserving imported/computed/edited precedence. No score engine changes or Room migration.
- Schema v1 POST /v1/sync, source android-primary, category daily, day-based record IDs, up to 25 rows per batch. Stable revisions and hash/ack ledger written before/after request. Initial history and changed rows only are uploaded. The full local daily cache is scanned each pass; not a full DB upload.
- WorkManager constrained to network, periodic 30 min, startup catch-up, dailyMetric invalidation trigger, manual Sync now. Android may defer jobs. In-flight writes may complete when paused.
- AES-GCM Android Keystore credential, config and ledger in noBackupFilesDir. HTTPS workers.dev only; no redirects, no token logs, no MAC/serial/device ID sent.
- Enable requires a fresh 64-hex write token, explicit consent and successful no-data authentication probe. Rotate exposed READ and WRITE tokens, update Netlify READ secret, then pass auth tests before enabling.
- Limitations: daily metrics only; not yet Fitness Age, Sleep sessions, HR samples, workout records, labs, journal, insight snapshots, or deletion/tombstone reconciliation. Cloud ledger reconciliation after local app-data wipe / DB restore and single-writer enforcement are not complete. Equal revision conflict requires review. The Android client now requires Worker 1.0.1's strict-v1 revision policy before uploading and on every batch acknowledgment. The companion Worker revision hardening rejects stale revisions and divergent equal-revision writes atomically; identical retries remain successful. Production Worker must be upgraded before connecting. Do not use with production data until all remaining reconciliation cases are reviewed.
- UI shows actual sync state, no simulated health numbers. No website input.
- Build and device tests pending; test origin and revision with WebSyncContractTest. Validate compilation, opt-in, no unauthorized requests, retry after offline, process death, ledger persistence and duplicate handling with a disposable database before enabling real data.

## Coverage v2

Adds the existing `metricSeriesComputedUnion` values `fitness_age`, `fitness_age_confidence`, and `vo2max_est` (stored weekly observations, not recalculated) and `allSleepSessionsUnion` selected sleep blocks. Reconsent is required on upgrade. Batches limited to 15 records and 12 KiB per serialized record, with a coverage flag for oversized omitted stage JSON. Workout UI reconciliation, raw HR/RR, Fitness Age factor provenance, labs, insights and deletion propagation remain out of scope. Missing local history is not interpreted as deletion because ALKE supports archived history. Historical access is subject to the existing repository window/availability, not a guarantee of all archive contents. No note, route, hardware identifier or token uploaded as record data. Build and end-to-end tests for this expansion pending.
