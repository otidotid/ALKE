# ALKE v716 Personal Coach preview

Base: v715, 8c7ae813d582e8e3238b6f0a87a3c4833f94f84d. This is a staging candidate, not a signed production release.

- Coach-only on-device direct ChatGPT plan usage, following official local-project SIWC dynamic-client instructions. Android loopback support must be verified on an actual device; the separately documented registered native HTTPS App Link flow may be required if loopback is rejected.
- User explicitly connects and selects ChatGPT. Existing Coach provider stays default and can be selected manually. No API key, ChatGPT cookie or access-token proxy to Groq. No silent fallback, no background requests, no credit purchases.
- OAuth code + PKCE, nonce, state and RS256 ID token checks, encrypted local session, current account model discovery, completed Responses stream. Reconnect on authorization failures. Manage app usage and disable additional credits in ChatGPT settings.
- Explicitly saved encrypted training plan survives daily chat reset. Use the existing editable Coach Instructions for durable role/preferences. Review is currently user-triggered; no automatic plan overwrite or automatic monitoring yet.
- Existing Coach's structured food-log and lab write workflows remain with its existing provider; the ChatGPT route is read-only advice/chat. Other AI modules are not routed to ChatGPT.
- Release gate: compile and regression tests; on-device browser authorization/loopback, denied/wrong/replayed callback, scope denial, account change, token expiry/rotation, logout, quota/error, data-consent revoke, data-context accuracy, chat retention and plan save/reload. Before production, implement verified local background opt-in, monitoring, structured plan review history, provider usage UI, quota-specific opt-in fallback and validate official app eligibility. Never treat this preview as a verified free integration.

Official references:
https://developers.openai.com/siwc/token-sharing-open-source/sign-in
https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference
https://developers.openai.com/siwc/native-mobile
https://openai.com/policies/sign-in-with-chatgpt-terms/
