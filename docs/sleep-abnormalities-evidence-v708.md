# ALKE Sleep Abnormalities: evidence and validation boundary

## References checked (2026-12-13)
- Hayano et al., Quantitative detection of sleep apnea with wearable watch device (2020), https://pmc.ncbi.nlm.nih.gov/articles/PMC7652322/ — ACAT on pulse intervals, 41 patients; combined OSA screening, not subtype classification. ALKE implements a simplified CVHR detector, not the published ACAT.
- Lazazzera et al., Detection and Classification of Sleep Apnea and Hypopnea Using PPG and SpO2 Signals (2021), https://doi.org/10.1109/TBME.2020.3028041 — PPG amplitude fluctuations, desaturation detection and PRV features; 96 PSG nights; obstructive subtype classification accuracy 82.7% in the study, not transferable to ALKE.
- Goda et al., Analysis of differential photoplethysmography signal patterns in apnea and hypopnea (2026), https://doi.org/10.1088/1361-6579/ae3ef0 — 89 PPG features, severe OSA cohort, selected N2 events, 256 Hz finger PPG. Not a validated classifier of all-night normal versus apnea versus hypopnea on wrist devices.
- Papini et al., wearable monitoring of sleep-disordered breathing using wrist reflective PPG (2020), https://doi.org/10.1038/s41598-020-69935-7 — independent validation of trained wrist-specific combined AHI estimation and explicit limitations from sensor modality and quality.
- Hayano et al., night-to-night variability of sleep apnea (2021), https://pmc.ncbi.nlm.nih.gov/articles/PMC8916582/ — motivates multi-night observations, not treating unavailable nights as normal.
- DREAMT 2.2, https://physionet.org/content/dreamt/2.2.0/ — paired E4 wrist/PSG recordings, access requires DUA. Verify respiratory event label availability before using it for subtype training.

## Actual ALKE signals
WHOOP 4.0 has HR/beat intervals, motion, and uncalibrated optical/respiration channels; repository's v26 raw waveform is absent on 4.0/v18-only devices. Do not derive SpO2 percent from uncalibrated ADC values. Other WHOOP versions may bank v26 waveform frames (usually 24 samples per record), not equivalent to 256 Hz finger PPG. Helio vendor data contain HR, confirmed wear, sampled oxygen/respiration, and summary HRV, not proven continuous raw PPG or airflow. Use actual valid samples and separate source coverage.

## v708 release boundary
- A single combined screening card, with low signal, elevated/high signal of unresolved type, insufficient signal, or unfinished assessment.
- 7/14-day recorded sleep history, actual per-source detector coverage and oxygen/respiration observations are sent only to opted-in AI after card expansion.
- Preserve current CVHR thresholds and locked completed-night result. Coverage rules are engineering heuristics, not clinical validation.
- No normal/apnea/hypopnea/mixed classifier is shipped. No trained weights or clinical validation have been obtained. AI cannot assign event type or AHI.
- A missing clinical classification is distinct from missing sensor records.

## Release gates for a future subtype classifier
1. Obtain legally usable PSG-labeled normal/apnea/hypopnea windows, including wrist PPG paired with clinical labels. Verify sample rates, sensor placement, waveform reconstruction, timestamp alignment and licensing. Data split must be by subject, never overlapping windows across splits.
2. Extract signal-quality, pulse interval and amplitude features plus calibrated SpO2 desaturation features where present. Do not substitute aggregate nightly averages or raw ADC values for event-level continuous oxygen. Train separate modality-specific models or abstain for unsupported modalities.
3. Evaluate all sleep stages, non-events, motion, arrhythmias, low resting HR, fragmented/missing data, device shift and different severity cohorts. Report per-class sensitivity, specificity, precision, confusion matrix, calibration and abstention coverage on independent data; compare against PSG. Quantify false reassurance and uncertainty.
4. Only enable subtype labels after device-specific validation and reviewed operating thresholds. Publish limitations and model version. No diagnosis or clinical AHI from the current exploratory CVHR.
