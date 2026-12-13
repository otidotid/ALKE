# v710 review: more usable wearable evidence, no APK

User requested more tolerant signal coverage for non-medical indication estimates. This patch deliberately does not relax disease thresholds or claim missing sensor data are normal. Source review and tests only; APK packaging stays removed from workflow.

## Sleep Abnormalities
- Previous coverage policy required 60% RR or 80% supported HR plus 2 hours observed, regardless of whether a long night contained useful complete sections.
- Preserve these primary gates. If neither passes, allow continuous recorded runs of >=10 minutes totaling >=2 hours. Compute CVHR per actually used time. Separate recurrence groups across gaps in partial mode; no interpolation. Prefer full-coverage eligible sources before partial, then real RR before HR. Record partial provenance in cache and AI evidence.
- This is an ALKE engineering coverage relaxation, not a published diagnostic threshold. Hayano 2011 PMID 21075771 and Hayano wearable study PMID 33166293 support combined CVHR proxy, not separate apnea/hypopnea/mixed discrimination. Joint SpO2/PPG research PMID 37948138 uses richer time-resolved data than available summaries. Low signal does not prove normal breathing.
- AI style and agreed category mapping retained. Independent subtype classifier remains unresolved.

## Heart Rhythm
- Admit 240 measured seconds within each 300-second bucket rather than requiring both edges within 5–6 seconds. Count actual observed seconds, require no gap over 3 seconds for recurrent duration, proportionally retain 80% motion sampling and consecutive-motion requirements. No missing motion is inferred as stillness.
- Recognize actual standard BLE supported/detected sensor contact alongside wrist events; explicit off-body and clock/reset events invalidate wear until new positive evidence. Conflicting simultaneous evidence abstains. No Bluetooth connection inference.
- Descriptive measured HR from both devices remains separate from ordered beat evidence and does not become an AF or rhythm classifier. Existing sparse WHOOP motion and Helio ordered intervals remain potential device-data limitations.
- Dash 2009 PMID 19533358 and Fitbit Heart Study PMID 36148649 inform research; exact four-minute tolerance and contact policy are engineering adaptations, not validated medical criteria.
- AF reference run 49082056722 failed; candidate inactive in user-facing classification. Independent benchmark not relaxed. Unit test confirms disabled candidate cannot trigger AF-like subtype. No claim of successful validation.

## Review gate
Tests for actual observed time, partial nights, source selection, sparse motion, missing/conflicting wear evidence and absent rhythm classification with recorded pulse added. Await CI results and user's review before packaging. Real-device data coverage not established by synthetic or ECG benchmark.
