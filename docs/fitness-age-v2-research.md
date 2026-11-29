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
  factor-level contribution explanation. Method changes may affect the displayed trend.
- Owner decision: preserve existing Pace of Aging behavior using the continuous stored
  Fitness Age history across method versions, with no additional calibration period.
- Run full Personal regression, including sleep/nap and HR, before signing.
- No clinical validation or guarantee of agreement with another product.

## Owner-approved scope lock
- 90 calendar days, weekly Saturday publication; no change to data retention or history routing.
- Fitness Age consumes existing outputs; no changes to VO2max, HR, sleep, recovery, strain, HRV, steps, calories, workouts, BLE, sync, database, backup, Drive, snapshots, cloud worker, AI configuration, UI design or navigation.
- Preserve the V1 history and keep the existing continuous Pace of Aging calculation.
- No production activation until the candidate and its source-of-truth integration pass regression.

## Provisional candidate implementation
- FRIEND 2022 Table 3 treadmill RER >= 1.0 medians are transcribed by sex;
  https://doi.org/10.1016/j.mayocp.2021.08.020. The US sample and CPET vs wearable
  differences limit transfer. Decade midpoint interpolation is a product policy.
- CRF sensitivity scenarios use 0.89 and 0.83 per MET from
  https://doi.org/10.1136/bjsports-2023-107849; the age slope 0.1 is illustrative.
- The joint PA/sleep cohort, https://doi.org/10.1016/j.jshs.2022.07.003,
  supplies adjusted recommended-sleep stratum hazard ratios for aerobic and
  strength guideline status. No estimate for unknown status or other sleep
  strata. Wearable/log equivalence to self-reported exposure is NOT validated.
- Overlapping CRF and joint behavior contrasts are not multiplied; their
  midpoint is a provisional sensitivity heuristic, not a clinical model.
- The weekly adapter reads existing VO2 outputs and daily metrics with a
  Saturday anchor, excludes future records, and requires three weekly VO2
  points. It is not yet hooked into the automatic publication pipeline.
- Steps, HR zone dose-response, sleep regularity, body composition, and labs
  still require defensible incremental calibration/coverage; no fabricated
  age deltas. The candidate does not yet replace the V1 headline.

## Owner decision: continuous Pace of Aging
- Restore the existing pace calculation and history reader exactly, including the
  original minimum four points and maximum twelve points. No V2-specific reset,
  version filtering, or additional calibration. Method changes may contribute
  to the displayed trend; it is a trend in Fitness Age estimates, not a measured
  physiological aging rate. Keep the original score history unchanged.
