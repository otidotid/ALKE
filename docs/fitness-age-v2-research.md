# Fitness Age V2 — research and release gates

Baseline: v666 (104eb8f09474127a07977d2cb2bc0877429de52c).
This checkpoint contains an isolated research calculator and tests; it does
NOT activate a new score or change the APK version.

## Evidence
- BJSM 2024 CRF umbrella review: https://pubmed.ncbi.nlm.nih.gov/38599681/
- FRIEND 2022 age/sex/modality reference standards: https://pubmed.ncbi.nlm.nih.gov/34809986/
- Aerobic and muscle-strengthening dose-response cohort: https://pubmed.ncbi.nlm.nih.gov/35953241/
- Combined aerobic, strength and sleep cohort: https://pubmed.ncbi.nlm.nih.gov/35872092/
- WHOOP effective-age framework and component descriptions: https://www.whoop.com/us/en/thelocker/Healthspan-Data-Meets-Longevity/

## Integration contract
- Use the same as-of anchor for manual and automatic weekly publication.
  Use 90 calendar days inclusive; distinguish missing days from inactive days.
- Resolve measured/estimated VO2 provenance and age/sex/modality referent before
  treating it as a direct contributor. Never treat an estimated value as CPET.
- Extract actual HR exposure, strength duration, steps, sleep duration and timing
  from deduplicated evidence; avoid inventing zero when data are absent.
- Body composition and validated labs must be independent of duplicated BMI
  or AI-generated age penalties. A normal lab must not pull the headline toward
  chronological age merely through averaging.
- Do not sum marginal log-hazards from independent studies as if they were a
  jointly adjusted risk model. Joint calibration or conservative documented
  provisional model and sensitivity testing is required before activation.
- Preserve V1 historical rows and provenance; do not backdate new coefficients
  into an old snapshot. Introduce explicit V2 method metadata, coverage, and
  factor-level contribution explanation. Do not compare across a method
  discontinuity as if it were a change in physiology.
- Pace of aging must use the same model on comparable time horizons.
- Run full Personal regression, including sleep/nap and HR, before signing.
- No clinical validation or guarantee of agreement with another product.

## Owner-approved scope lock
- 90 calendar days, weekly Saturday publication; no change to data retention or history routing.
- Fitness Age consumes existing outputs; no changes to VO2max, HR, sleep, recovery, strain, HRV, steps, calories, workouts, BLE, sync, database, backup, Drive, snapshots, cloud worker, AI configuration, UI design or navigation.
- Preserve the V1 history and isolate the method transition for pace of aging.
- No production activation until the candidate and its source-of-truth integration pass regression.
