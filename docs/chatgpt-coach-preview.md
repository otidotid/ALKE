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
