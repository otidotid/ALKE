# Heart Rhythm v709: evidence and limitations

- Dash et al. (2009), Automatic Real Time Detection of Atrial Fibrillation, https://pubmed.ncbi.nlm.nih.gov/19533358/ — interval variability, turning points and entropy.
- Fitbit Heart Study (2022), https://pubmed.ncbi.nlm.nih.gov/36148649/ — overlapping stationary five-minute pulse windows and repeated detections confirmed with ECG. ALKE does not implement Fitbit's trained/validated detector or its 11 consecutive tachogram rule.
- ESC AF guideline (2024), https://academic.oup.com/eurheartj/article/45/36/3314/7738779 — ECG documentation is required for AF diagnosis; non-ECG PPG cannot establish the diagnosis.

ALKE v709 is an exploratory resting pulse irregularity screen. Feature definitions, engineering thresholds, coverage and recurrence requirements are not clinically validated. It reads measured chronological beat intervals, stationary motion and recorded on-wrist state on one source at a time. HR/HRV averages never become synthetic beat sequences. The Helio historical driver has not established equivalent ordered intervals and motion; it is not eligible in this release. Source conflicts abstain and overlapping windows are not double counted.

The rolling 24h screen reports REGULAR SIGNAL only for eligible windows, IRREGULAR for recurring high variability, CANNOT DETERMINE for ambiguous or isolated signals, and INSUFFICIENT SIGNAL for insufficient eligible observations. Unobserved intervals remain unknown. AI receives the current window and up to 13 preceding non-overlapping daily windows only on user expansion and with consent. No AFib probability, diagnosis or burden is generated. The POSSIBLE AFIB category is not enabled. A future version needs ECG-labelled validation, device-specific operating thresholds, assessment of premature beats and sinus arrhythmia, artifact rejection and independent subject-level testing. Synthetic unit tests establish software behavior only, not clinical sensitivity or specificity.

Sync visual: idle uses the original cyan mark; actual sync uses an amber mark and stronger feathered glow, no rotating ring, respecting reduced motion.
