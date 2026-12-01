# ALKE v679 — Adaptive Physiological HR Zones

- Estimate: repeated sustained measured workout peaks on distinct days (rolling 90 days, up to 250 sessions); Tanaka is a conservative initial prior. Ordinary training cannot establish a lower true maximal HR; retain a previous supported maximum but lower confidence when not corroborated.
- Resting HR: median of at least five available valid complete-day RHR observations in the previous 14 calendar days. Weekly refresh; daily retry if not yet calibrated.
- HRR zone boundaries: ceil(RHR + p*(Max HR-RHR)), p=50/60/70/80/90%. With insufficient RHR use percent Max HR, marked fallback. Manual max and custom BPM boundaries remain supported.
- No forced adjustment from VO2, pace, recovery or HRV; these remain supporting fitness metrics, not direct validated LT1/VT1 measurements.
- Preserve original workout records, historical imported zone JSON, scoring algorithms, database schema and weekly Fitness Age publication. Measured zone summaries re-bin current HR; original imported splits are labelled separately.
- Cloud Coach sends optional exact Worker v679 R1 alke-hr-zones-v1 snapshot, with nonoverlapping complete local week windows, observed seconds and coverage. Unknown, stale or incomplete data does not become zero. Today/Insights remain isolated. No extra Groq request.
- Adaptive physiological max feeds existing HR-dependent scoring; Effort retains its original HRR scoring equation and its daily resting baseline. VO2 estimators retain the existing Nes/Uth/pace equations.
- All-time sport counts unchanged; the measured zone summaries use recent 90-day data and are capped at 250 sessions. No archived raw data rehydration is triggered.
- This is an estimated training-zone model, not a validated clinical maximal test or a direct measurement of lactate/ventilatory thresholds.
- Validate CI, original signing certificate, and actual wearable sync on device before publishing/installing.
