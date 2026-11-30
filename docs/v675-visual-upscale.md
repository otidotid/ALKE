# ALKE v675 — Visual Upscale, candidate

Baseline: v674 main commit `dd531386965ad9c6d3a12accd71bff20330f6a2c`.

## Boundaries
No changes to scoring, analytics, data/schema, Worker, BLE, sync or health AI prompts.
TodayScreen and WorkoutsScreen remain byte-identical. Their shared font and card
rendering are upgraded through the existing theme. Navigation route identities,
callbacks, source data and gesture logic remain in place.

## Implemented
- Inter variable TTF vendored unchanged from rsms/inter, Git blob
  `4ab79e0102bbe0ffa1ed879b13e52ac8c6487833`, SIL OFL license bundled.
- Global typography, readable body/footnote line height, shared card surface,
  layout tokens and selected high-risk tiny labels.
- Custom scalable vector icons for dock, key metrics, nutrition and AI surfaces.
- Ten scalable scene illustrations; existing resource names, day-cycle mapping and
  original visual theme retained. Redrawn art is not recovered original HD artwork.
- Chart label typography respects sp/density; chart data/scale/selection logic retained.
- Avatar capture quality up to 512 px for future photo selections; existing image files,
  backups, EXIF handling and backup limits unchanged.
- Shared Material shape/typography and two AI detail sheets, nutrition progress honors
  quiet motion. Existing battery/power-saving policies remain.
- CI scope allowlist and native Robolectric resource render/size checks.

## Validation still required
Review actual generated preview images. Full-screen device screenshots at normal and
large font settings, interaction/scrolling, sheets, dialogs, chart selection, and
battery/GPU behavior remain distinct from the resource-render test.
Do not claim every submodule visually validated or release until these checks pass.
V676 is the final regression/signing/release stage, not an intermediate APK release.

## V676 release candidate
V675 automated Quality Gate passed at commit `2213b6d645c9ec9c31c73030c678978a05e15fed` (run 46367560403). Owner explicitly waived emulator testing; real-device visual inspection remains a post-install smoke test, not a completed validation. V676 changes only version metadata, CI branch/signing-verifier configuration and this release record. No new runtime UI or computation code.
