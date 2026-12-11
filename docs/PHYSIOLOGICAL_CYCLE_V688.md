# Physiological cycle v688 — evidence and limits

- WHOOP Cycle API: https://developer.whoop.com/docs/developing/user-data/cycle/ — variable-length cycles with explicit start/end and open current cycle.
- WHOOP Sleep API: https://developer.whoop.com/docs/developing/user-data/sleep/ — naps belong to a cycle, rather than opening a new one.
- WHOOP Engineering: https://engineering.prod.whoop.com/fr/dev-platform-2/ — sleep onset boundaries, historical behavior for missing sleep, retroactive correction. Proprietary thresholds are not published.
- AASM actigraphy guideline (2018), doi:10.5664/jcsm.7230, https://pubmed.ncbi.nlm.nih.gov/29991437/ — longitudinal sleep/wake assessment. Not a validation of ALKE or of a universal duration cutoff.

ALKE honors explicit MAIN_SLEEP and NAP independently of clock time and minimum duration. Unknown episodes reuse the existing learned midsleep scorer, including its cold-start anchor, and conservative existing duration/overnight evidence. These are software heuristics, not clinical thresholds. No new physiological thresholds were introduced. The legacy 40h calendar fallback remains an operational recovery mechanism, not an observed sleep; a future boundary or one that overwrites the previous wake-day key is rejected. The existing detector, scoring formulas, sensor ownership, database and history retention remain unchanged. No claim of clinical equivalence to WHOOP. Further replay with labeled daytime and fragmented sleep and device smoke tests are required.
