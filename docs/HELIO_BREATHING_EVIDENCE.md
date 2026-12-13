# Helio breathing evidence capture (experimental)

Source: pinned Unstrap commit 0d323c9bfb74f5374e49f90013888fb0e57fdc57, docs/protocol/02-history-sync.md §3.5 and §3.8, HistoryTypeSpec.kt and RecordParsers.kt.

Only advertised, feature-gated types are fetched: decimal 39 (0x27) and 43 (0x2b) OSA desaturation observations; 57 (0x39) opaque sleep respiratory events; 74 (0x4a) ODI result. Keep vendor fields in distinct timestamped Helio event records. The raw 57 record is encoded losslessly. Do not interpret padded slots, units, or ODI as hypopnea/AHI. No change to existing sleep/rhythm scoring or cloud requests. First capture is bounded to two days; existing normal sync remains unchanged, optional failures are reported separately. Actual Helio firmware support and payload interpretation require physical-device evidence. Type 44 device statistics is not requested because its relation to breathing is unknown.

## Exploratory scoring integration

Positive-only desaturation records of types 39/43 within confirmed Helio wear are clustered across formats (30 s conservative overlap rule), divided by the full selected session duration. This is a vendor-recorded cluster rate, not ODI/AHI or a hypopnea rate. An engineering support flag at 5 clusters/session-hour can raise an existing low CVHR result to medium only with >=50% assessed pulse coverage and >=50% confirmed Helio wear. No negative inference from missing events; no additive CVHR+desaturation count; no clinical subtype assignment. The threshold is unvalidated for Helio and must be calibrated against real captures; raw 57 and 74 remain preserved until units/time alignment are verified. Scientific background: https://pubmed.ncbi.nlm.nih.gov/32333683/ and https://pmc.ncbi.nlm.nih.gov/articles/PMC5359337/ (ODI screening and method dependence, not validation of this heuristic). Existing pinned nights remain immutable; new nights use new evidence.

## Extended data preservation

Additional optional advertised types 13,59,61,66,70,88 are fetched through pinned feature gates, bounded to two days. Preserve decoded vendor fields in typed events; legacy temperature type 4 and device statistics 44 are marked not applicable by the pinned protocol, and types 47/48/84 lack parsers. No replacement of ALKE scores, no interpretation of unverified durations, no new cloud dependency. Standard BLE measured RR is retained even when duplicate BPM is suppressed by the authenticated channel. Device support and actual RR availability remain unverified. Workout details are limited to upstream decoded HR and event codes; GPS/pace not fabricated.

## Consumer integration and evidence gates

- Fix DailyMaxHeartRate parser field (maxHeartRate); reject extended-activity blank version 255. Keep measured RR path.
- Confirmed walking/running minute modes plus positive recorded steps supplement the existing stress activity mask (full-hour denominator) in Stress, Today/widget and Coach. No conversion into gravity or RR.
- Activity Intelligence persists bounded continuous recorded walking when the existing cloud motion protocol cannot submit; existing overlap checks and dismissal apply. Native detection is labelled Helio Detected, not AI. No fabricated cadence, elevation, or workout type.
- Helio HRR uses its own timestamped HR, including the type 6 recovery tail, with existing HRR gates. Type 70 has unverified cadence, so preserve only.
- Coach receives bounded descriptive vendor context when signal context is enabled. The existing sustained peak HR calibration, Charge, Effort, Readiness, Fitness Age, active calorie, steps formulas are unchanged. Vendor PAI, HR baseline/max, VO2max, training effects are comparisons, not replacements. Extended energy/duration semantics and overlap need validation; no addition to calories. Opaque SpO2 quality/respiratory type 57/74 remain raw; no invented hypopnea subtype, RR, or motion coverage.
- Unsupported legacy types 4/44 and parserless types 47/48/84 are not fetched; no clinical ECG/AF sensor claimed. Physical-device support and raw units remain unverified.
