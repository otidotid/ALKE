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
  supplies adjusted age-specific sleep stratum hazard ratios for aerobic and
  strength guideline status. Unknown status and fractional category gaps remain unclassified. Wearable/log equivalence to self-reported exposure is NOT validated.
- Overlapping CRF and joint behavior contrasts are not multiplied or averaged;
  CRF remains the center and behavior is a separate sensitivity scenario until
  a defensible incremental coefficient is available. A neutral behavior factor
  cannot pull a favorable CRF estimate toward chronological age.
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

## Verified reference and workout coverage refinement
- Rechecked the FRIEND registry medians (PMID 34809986), CRF umbrella review
  (PMID 38599681), and the full joint activity/sleep Table 2 (PMC9923431).
- Estimated CRF also has population-level outcome associations (PMID 39271056);
  this does not establish individual accuracy of ALKE's specific VO2 estimator.
- Read-only strength evidence counts distinct recorded training days after
  unioning overlapping sessions. A positive lower bound can establish an
  average of two recorded days per week; absence of records cannot establish
  non-adherence. Never use strength minutes as strength training frequency.
- The candidate adapter reads a bounded existing workout query only; no
  changes to workout detection, source metrics or storage. Aerobic status
  still requires validated measured exposure and is not inferred from labels.
- These are candidate calculation changes, not a production activation.

## Aerobic exposure candidate (read-only)
- ACSM/ESSA intensity consensus (doi:10.1249/mss.0000000000003795): use 40% to below 60% HR reserve as moderate, and 60% or above as vigorous-or-higher, separate from the existing 30/70 research bands.
- WHO guideline: https://www.who.int/health-topics/noncommunicable-diseases/physical-activity — 150 moderate-equivalent minutes per week. The 90-day lower bound uses moderate seconds plus twice vigorous seconds; incomplete logs can establish a positive lower bound but never non-adherence. A 90-day average does not prove adherence in every week.
- The adapter is not wired to this helper: callers must provide independently verified aerobic windows, canonical HR samples and validated HR reserve inputs. No inference from HR alone, no change to existing activity detection or HR zone UI. Wearable exposure has not been calibrated against the cohort's self-reported exposure.
- Tests cover boundaries, overlapping workouts, missing coverage, mixed dose and impossible exposure totals. Production publication remains unchanged.

## Current-Saturday integration checkpoint
- Both automatic and manual current-Saturday writes now share one publication helper. The experimental branch replaces only the Fitness Age headline and its matching provenance when the 90-day CRF candidate has sufficient evidence; otherwise it retains V1. Existing VO2 calculations, other metric rows, older weekly backfill and Pace of Aging remain unchanged.
- This supersedes earlier statements that the candidate is disconnected from publication. It is connected on this draft branch, NOT released to main.
- The provisional CRF contrast still uses an illustrative age slope and is NOT a validated multifactor fitness age. Sleep, activity, steps, composition and labs do not have independently calibrated incremental effects in this headline. Do not merge or sign this checkpoint as a final weighted multifactor model. Tests and clinical-model limitations remain release gates.

## Estimator provenance and joint-model evidence review
- The weekly reader now requires exact matching historical VO2 provenance (device, day, key, source and known estimator version: Nes, Uth, or pace-corrected). The current point comes from the unchanged current publication path. Unversioned historical points are not deleted or modified; they simply cannot establish V2 coverage. If fewer than three valid weekly points remain, the existing V1 fallback applies.
- NHANES III eCRF mortality study (PMC6135017) used a different eCRF equation; age was dichotomized because continuous age violated proportional hazards. It does not supply a transferable continuous age slope for ALKE.
- UK Biobank fitness/activity/grip study (PMC5837781) did not adjust the main activity or grip-strength models for CRF; grip strength is not strength workout frequency. The FIT study (PMID 25439450) adjusted RHR for exercise-test CRF, not an eCRF equation using RHR as input. Do not apply these coefficients on top of ALKE's RHR-derived estimate.
- Exercise-test physical activity study (PMC12499909) reports mutually adjusted fitness and activity coefficients but is 96% male and measures a brief self-reported activity proxy, not ALKE wearable exposure. It does not establish a joint model of all ALKE factors or an age slope.
- These findings support keeping independent age adjustments unassigned rather than inventing a weight or assuming independence. Clinical calibration and the complete multifactor headline remain unresolved; the draft is not a signed release.

## Owner-authorized final product policy (supersedes earlier CRF-only scientific gate)
The CRF anchor remains the existing 90-day estimated VO2 contrast. Optional secondary age offsets use half-strength existing Vitality sleep-duration/consistency, HRV and steps curves (at least 28 observed days per factor), capped at +/-1.5 years per group. Strength guideline evidence contributes -0.5 years when supported; unknown is omitted. Valid 90-day body-fat and existing deterministic custom glycemic evidence contribute a half-strength combined penalty capped at 2 years; no AI scalar, BMI or waist duplicate. Total secondary adjustment is capped at +/-4 years, with final age bounded to 20–80. These explicit product heuristics are not clinical coefficients or a fitted mortality model. No separate aerobic adjustment because aerobic exposure overlaps VO2 and steps and measured coverage is not wired. Sleep consistency is duration consistency, not sleep timing regularity. All source engines and historical rows remain unchanged. Full CI and release verification are required.
