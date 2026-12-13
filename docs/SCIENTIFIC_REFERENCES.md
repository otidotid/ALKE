# ALKE scientific references and implementation provenance

Source-only audit material. Never bundle this document or the generated inventory in the APK. This is a living register, not a certification that every metric has scientific validation.

## How to audit

Run from repository root:

    python3 android/tools/audit_scientific_references.py --output science-reference-audit

The scanner inventories DOI, PMID, PMCID, arXiv, PhysioNet and author-year candidates in all Git-tracked UTF-8 files, with exact paths and line numbers, a commit identifier and a list of files without matches or skipped files. CI archives this output. It is lexical discovery, not verification: manually review missing and ambiguous references, older ports, upstream provenance and each active caller. Do not interpret a reference in a test, retired algorithm or historical document as proof of production usage. Do not invent references for undocumented coefficients.

## Curated starting register

The following maps inspected implementation files to cited or contextual publications and explains deviations. All paths below are under android/app/src/main/java/com/otidotid/alke/analytics unless otherwise noted. This register is not yet an exhaustive manual review of every module.

| Domain / source file | Scientific reference or source | Implementation and limitations |
|---|---|---|
| HrvAnalyzer.kt | ESC/NASPE Task Force, Heart rate variability: standards of measurement, physiological interpretation and clinical use (1996), PMID 8598068 | RMSSD/SDNN definitions; filtering, minimum coverage and sensor suitability are implementation choices. |
| HrvFreqDomain.kt | Task Force 1996; Lomb 1976 DOI 10.1007/BF00648343; Scargle 1982 DOI 10.1086/160554; Laguna, Moody & Mark 1998 DOI 10.1109/10.678605 | Frequency bands and irregular-sampling spectral estimation. Span gates are internal. Original Clifford/Tarassenko 2005 citation needs full bibliographic review. |
| FitnessAgeEngine.kt | Nes et al., Estimating VO2peak from a nonexercise prediction model: HUNT Study (2011), PMID 21502897; source also cites Kurtze 2008 and PMC7428991 | HUNT regression; inversion and reference defaults are ALKE policy. Original PA-index reconstruction requires audit. |
| FitnessAgeV2Research.kt | Cardiorespiratory fitness umbrella review (2024), DOI 10.1136/bjsports-2023-107849 | Research candidate, not individual mortality model; inspect production wiring. |
| FitnessAgeV4Evidence.kt | Existing references PMID 37738616, 37131603, 33437985; DOI 10.1002/jcsm.12383, 10.1136/bjsports-2020-102955, 10.1038/s41467-025-63475-2 | References retained verbatim from source; exact applicability and production wiring need review. Age conversion parameters are product policy. |
| AlkeWeightedFitnessAge.kt | Component engine references; no published validation of 60/25/15 weighted composite established | Internal wellness score, not a clinical age. |
| WorkoutPaceVo2Engine.kt | Existing ACSM running equation; Nes/Uth baseline | HR reserve extrapolation and correction cap are ALKE adaptations. Exact edition and Uth source need review. |
| HrZones.kt | Tanaka et al. (2001), Age-predicted maximal heart rate revisited, PMID 11153730 | Regression supports HRmax estimate, not personal threshold measurement or all adaptive zone rules. |
| StrainScorer.kt | Original source cites Karvonen 1957, Edwards 1993, Banister 1991; Tanaka 2001 PMID 11153730 | HR reserve and TRIMP; ALKE 0–100 transform, ceilings and sedentary adjustment not published composite. Complete primary citations for older methods pending. |
| TrainingLoadEngine.kt | Banister-style fitness-fatigue model cited in source | CTL/ATL time constants and seeding are ALKE choices. Primary-source mapping pending. |
| ReadinessEngine.kt | Plews et al. 2013 DOI 10.1007/s40279-013-0071-8; Buchheit 2014 DOI 10.3389/fphys.2014.00073; Foster 1998 PMID 9662690; Gabbett 2016 DOI 10.1136/bjsports-2015-095788 | HRV/training load monitoring; combined score, ACWR bands and individual risk thresholds not validated. Original Lamberts 2004 citation unresolved. |
| RecoveryScorer.kt / HRVReadiness.kt | Existing model and HRV literature; audit exact derivation separately | Do not ascribe internal weights or WHOOP fallback to peer-reviewed validation. |
| SleepStager.kt / SleepStagerV2.kt | Existing contributor/Strand methods; AAUWSS and Walch benchmark mentioned in source | Fixed physiology-inspired coefficients, not PSG-validated for ALKE wearable. Primary citations and benchmark reproducibility need further audit. |
| SleepHypopneaRiskEngine.kt | [Sleep abnormalities evidence](sleep-abnormalities-evidence-v708.md), including Hayano et al. PMC7652322 | Combined CVHR proxy; does not establish separate apnea/hypopnea diagnoses or AHI. |
| HeartRhythmEngine.kt / AfibScreen.kt | [Heart rhythm v709](heart-rhythm-evidence-v709.md); [AF-like reference gate v710](afib-reference-gate-v710.md); Dash 2009 DOI 10.1007/s10439-009-9740-z; Han 2020 DOI 10.3390/s20195683 | Experimental AF-like adaptation, no independently validated wearable classifier; benchmark must pass before packaging. |
| RhythmScreener.kt | Existing cross-platform descriptive Poincare regularity statistics, see source's original design spec | Synthetic-fixture parity only; separate from v710 candidate. |
| HeartRateRecovery.kt | Direct observed post-workout HR difference | Timing and eligibility gates are engineering policy; exact original source unresolved. |
| CircadianEngine.kt | Halberg cosinor and light phase-response principles cited in source | Phase estimation and scheduling are approximations; primary references not yet fully mapped. |
| CaffeineDecay.kt | First-order half-life model in source | 5.5-hour default is a heuristic population parameter; original source citation unresolved. |
| HydrationGoal.kt | Existing sex-based baseline and effort increment | Total water versus beverage distinction and baseline provenance require review; effort increment is internal. |

## Additional modules awaiting per-formula audit

Calories/energy expenditure, metabolic and lab scoring, stress and illness signals, respiratory/SpO2 estimation, sleep debt and naps, steps and motion, workout detection, breathing/resonance, cycle phase, oxygen, vitality, recovery forecasts, skin temperature, AI context and recommendation policies. The automatic inventory includes their existing citations if present. Absence of a citation must be reported as an unresolved provenance item, not silently filled with a plausible unrelated journal. Do not change the algorithm as part of documentation cleanup.

## Documentation convention

Each scientific engine should record: exact source (author, year, title, DOI/PMID when available), equation/section actually used, input modality and units, adaptations, thresholds and their origin, validation dataset and results, limitations and production version. Distinguish reproduced formula, adapted published method, background only, vendor specification, dataset, and internal heuristic. A journal's reported performance never becomes ALKE performance without corresponding validation. Add new references as part of the code change and refresh the inventory for each release.
