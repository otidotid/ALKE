# Helio breathing evidence capture (experimental)

Source: pinned Unstrap commit 0d323c9bfb74f5374e49f90013888fb0e57fdc57, docs/protocol/02-history-sync.md §3.5 and §3.8, HistoryTypeSpec.kt and RecordParsers.kt.

Only advertised, feature-gated types are fetched: decimal 39 (0x27) and 43 (0x2b) OSA desaturation observations; 57 (0x39) opaque sleep respiratory events; 74 (0x4a) ODI result. Keep vendor fields in distinct timestamped Helio event records. The raw 57 record is encoded losslessly. Do not interpret padded slots, units, or ODI as hypopnea/AHI. No change to existing sleep/rhythm scoring or cloud requests. First capture is bounded to two days; existing normal sync remains unchanged, optional failures are reported separately. Actual Helio firmware support and payload interpretation require physical-device evidence. Type 44 device statistics is not requested because its relation to breathing is unknown.
