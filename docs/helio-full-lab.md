# ALKE - HELIO Full Lab (reference-based hardware test)

This is an independent Android test application derived from unstrap v3.1.0, pinned at 0d323c9bfb74f5374e49f90013888fb0e57fdc57 (MIT or Apache-2.0). It is NOT the production ALKE UI or scoring engine. The purpose is to test Helio's real authenticated protocol and historical data in one build before production integration. Original ALKE main and the Phase 1 probe remain unchanged. The package com.otidotid.alke.helio.full has its own empty data storage, no restoration, no sample data, no Health Connect grants, and no upstream auto-updater.

## Smoke test
1. Install beside production ALKE and Phase 1. Android 11+ on ARM64.
2. In Zepp complete current sync; do not unpair/reset. Put the strap on its charger and force-stop Zepp and Phase 1 if they hold the connection. Do NOT disconnect WHOOP.
3. In the lab: You > your strap > Enter it yourself (manual 32-hex auth key), or use the upstream Zepp account sign-in with the user's explicit consent. Manual key guide: https://gadgetbridge.org/basics/pairing/huami-xiaomi-server/#on-a-computer . Keep keys private; never paste them into chat.
4. Confirm authenticated connection, battery, live HR, reconnect with screen off, background sync, and manual sync. Check the actual timestamp and count of records.
5. Check historical HR, resting HR, HRV, SpO2, steps, stress, sleep stages, night metrics, workouts. Compare against Zepp over the same time interval. A missing metric is not PASS.
6. Test a short walk with phone GPS, workout end/save, route and HR zones. Check sync backfill without the phone.
7. Copy diagnostics, redacting personal identifiers and keys if any. Do not test firmware update, factory reset, or device unlink.
8. Recovery/energy/score values are upstream reference estimates, not ALKE algorithms. No data from the main ALKE installation is imported.

The build uses the upstream documented protocol and feature suite. Support varies by hardware and firmware. CI does not prove this particular strap's behavior. RR beat intervals and skin temperature must not be claimed present without hardware evidence.
