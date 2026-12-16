# ALKE v716 Personal Coach preview

Base: v715, 8c7ae813d582e8e3238b6f0a87a3c4833f94f84d. This is a staging candidate, not a signed production release.

- Coach-only on-device direct ChatGPT plan usage, following official local-project SIWC dynamic-client instructions. Android loopback support must be verified on an actual device; the separately documented registered native HTTPS App Link flow may be required if loopback is rejected.
- User explicitly connects and selects ChatGPT. Existing Coach provider stays default and can be selected manually. No API key, ChatGPT cookie or access-token proxy to Groq. No silent fallback; optional quota-only Groq fallback is explicitly enabled in settings. Background usage is off by default; optional daily monitoring uses ChatGPT only, never silently switches providers. No app-initiated credit purchases.
- OAuth code + PKCE, nonce, state and RS256 ID token checks, encrypted local session, current account model discovery, completed Responses stream. Reconnect on authorization failures. Manage app usage and disable additional credits in ChatGPT settings.
- Explicitly saved encrypted training plan survives daily chat reset. Use the existing editable Coach Instructions for durable role/preferences. Manual review and separately authorized WorkManager daily review (one attempt per local day; weekly comparison every seven days) are available. Review is stored separately; no automatic plan overwrite.
- Existing Coach's structured food-log and lab write workflows remain with its existing provider; the ChatGPT route is read-only advice/chat. Other AI modules are not routed to ChatGPT.
- Release gate: compile and regression tests; on-device browser authorization/loopback, denied/wrong/replayed callback, scope denial, account change, token expiry/rotation, logout, quota/error, data-consent revoke, data-context accuracy, chat retention and plan save/reload. Before production, verify local background opt-in, monitoring, quota-specific opt-in fallback, real-device authentication and official app eligibility; review history currently retains the latest report only. Never treat this preview as a verified free integration.

Official references:
https://developers.openai.com/siwc/token-sharing-open-source/sign-in
https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference
https://developers.openai.com/siwc/native-mobile
https://openai.com/policies/sign-in-with-chatgpt-terms/

## AI Personal Coach — adaptive context

- Read-only Health and Train: current baseline + requested date/time evidence, 14-day daily health table and 30-day averages, 90-calendar-day weekly deduplicated workout summaries by original sport, up to 180 recent sessions across 30 days. Optional signals remain gated. Missing data stays unknown.
- Durable memory and current condition notes are encrypted and editable. Automatic learning is opt-in, proposes only verbatim latest-user excerpts using the existing response, and is not used in automatic reviews or Groq fallback. Condition notes do not automatically clear; a wearable score does not establish medical clearance.
- User-approved training block, plan and condition are available to interactive and automatic reviews. A context revision invalidates an older automatic review. Periodization, illness and return-to-training decisions are AI recommendations rather than automatic changes to workouts or the existing ALKE metrics.
- Verify the opt-in memory lifecycle, context consent, missing-data behavior, deduplication, and illness/periodization scenarios on a real device before release.

### v717 timeout hardening

- Stage-specific UI and errors; bounded local evidence reads; reduced prompt and recent-session details while retaining 90-day weekly summaries. Prefer documented eligible general model, no Pro escalation unless no alternative. Cancellable HTTP, 25-second discovery/refresh, 180-second inference, 270-second interactive deadline. No automatic retries or new billed path. Device latency/root cause must still be validated.

- Connection isolation: exact standalone greetings and `/test-connection` send only a minimal real ChatGPT request, no Health/Train, saved plan, memory, or previous turns. The test reports successful inference only on the expected reply and never uses Groq fallback. The UI distinguishes session, discovery, HTTP status and first text. Full coaching requests still use ALKE context.

## v718 snapshot-based coaching

- Read my data rebuilds the encrypted local matrix from locally readable merged Health and deduplicated Train. Historical monthly/weekly summaries are bounded, not raw/archive exports. Matrix refreshes on demand after invalidation, source/day change or a two-minute freshness limit; not yet proactively at sync completion. Local refresh may re-read historical aggregate rows. Normal turns include compact current baseline plus changed dates, deep questions add historical context. Historical corrections/deletions rebuild aggregates. Failed inference never acknowledges deltas; stale fallback is labelled. ChatGPT Coach uses its own concise natural-response instructions and keeps a bounded transcript across midnight. Existing algorithms and legacy providers are unchanged.

- Coach settings use existing ALKE cards and progressive disclosure. Account connection, consent and Read my data are visible; connection diagnostics and plan/monitoring editors are collapsed. Legacy provider settings are separate when ChatGPT is not selected; unrelated metabolic controls are removed from this screen (not the underlying feature). Sign-in selects ChatGPT when consent is already granted. No manual profile form is required.

## v719 explicit Training Block write action

- A direct interactive user save/update instruction targeting Training Block triggers a dedicated extraction of the agreed block from conversation and current saved block. Ambiguous or hypothetical requests do not write. Output is validated before encrypted local commit, with consent/account/version checks and read-back verification. Success text is generated by ALKE only after verified persistence. The separate training plan, profile and condition are not overwritten. Scheduled reviews and Groq fallback do not execute writes. Normal AI responses are instructed not to claim saved state. Device verification remains required.

- v719 daily training block reminder: explicit chat command creates a single local AlarmManager schedule, with time-zone/reboot rearm, exact alarm if permitted and inexact fallback otherwise. No background inference or raw block on lock screen. Android notifications must be allowed. Tap opens ALKE. Daily scheduling is the default and cancellation is available via chat. Device timing still needs smoke test.

- Removed the manual Coach Memory & Training Block editor from Coach Settings. Existing encrypted memory, condition notes and block remain intact. Chat-based block save and reminder commands remain. Compact opt-in personalization switch and explicit clear action live under Connection options; no automatic change to existing user consent. Separate saved plan and monitoring controls remain collapsed.

- General ALKE reminder replaces the unreleased single training-block scheduler. Explicit chat commands support independent one-time reminders, relative minutes/hours, daily, and one weekday per weekly reminder. Up to 100 local encrypted entries, list and cancel by title/ID, no background model calls. Explicit past dates are rejected; unspecified dates select next occurrence. One-time uses fixed instant; recurring follows local timezone. Android may defer notifications; exact permission and notification permission are disclosed. Device validation pending.

- v719 restores ChatGPT food logging using the existing Nutrition Review and Calories Intake save path. No automatic database write or Groq duplicate call. Casual Indonesian food-log commands tested. Today-only draft; other dates use existing Food Log. Chat display shows only Thinking, model/stage stays internal until error diagnosis.

- Removed duplicate Coach/provider header and stage text from Thinking indicator. Nutrition follow-up uses recent user food messages rather than latest turn alone. Voice: Android recognition service visibility, Indonesian speech locale, current draft preserved, terminal callbacks reset recording state, system speech fallback explicitly consented (may process audio online). Device speech service still required; physical validation pending.

## v720 stability audit work
- Typed local action routing and explicit user-reported condition recovery; fixed-id food save and captured consumption time, reminder re-arm and reschedule.
- Live HR monotonic arrival timestamp for WHOOP, external streams and Helio; expired values excluded from selection and repeated sample arrivals not fabricated by ticker.
- Sleep breathing verdict may be replaced after canonical bounds correction; same window still pinned. Clinical screening algorithms unchanged.
- Passphrase-encrypted Google Drive backup includes allowlisted private coach memory, plan and reminder entries; legacy/default plain backup does not export private coach preferences. Login/session credentials and automatic monitoring consent not restored. Private restore requires end-to-end verification.
- Full Personal unit suite requested, research and resource-backed visual gate separate. Device and upgrade verification pending. Storage retention unchanged.

- Incremental snapshot: detect exact changed/deleted daily aggregate rows, merge only affected days (plus today's time-sensitive row) when the sole observed change is dailyMetric. A source/registry/series/sleep/workout change, large import, uncertain state or cold start uses the complete canonical reader; workouts still re-resolve for cross-source dedup. Lightweight input fingerprints scan daily aggregate rows, not raw sensor history. Full per-workout/day invalidation remains a future refinement.

### Full-suite reconciliation against shipped v719
Baseline 1ecf480 and v720 dc1b0a8 both reproduced the same 17 failures after SDK 28/33 provisioning. Updated obsolete fixtures to support actual Helio vendor inputs, device registry and fourth daily source; retained strict ordering/bytecode budget and scoped optional projection exception handling in a separate helper. Updated UI contracts to actual shipped multi-wearable header, confirmed-off-wrist capture policy, non-diagnostic sleep labels and existing history link. The WorkoutsScreen, TodayScreen, HrEventVisuals and Worker blobs were compared to v719 and remain identical; design lock pins those shipped blobs. Fixed missing monotonic freshness argument in the actual Today HR preview. No failing test disabled. Await full regression evidence.
