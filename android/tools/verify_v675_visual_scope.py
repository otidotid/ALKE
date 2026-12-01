#!/usr/bin/env python3
"""Fail closed if the v675 presentation candidate edits a file outside the approved scope.
This is a scope check, not proof that mixed UI files preserve behavior; inspect their diff
and run the regression suite in addition.
"""
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
BASE = "dd531386965ad9c6d3a12accd71bff20330f6a2c"
UI = "android/app/src/main/java/com/otidotid/alke/ui/"
RES = "android/app/src/main/res/"
TEST = "android/app/src/test/java/com/otidotid/alke/ui/"
allowed = {
    ".github/workflows/alke-personal-quality-gate.yml",
    "android/app/build.gradle.kts",
    "android/tools/verify_v675_visual_scope.py",
    "android/app/src/main/assets/licenses/inter-OFL.txt",
    "docs/v675-visual-upscale.md",
    RES + "font/alke_inter_variable.ttf",
    TEST + "ProfileAvatarExifTest.kt",
    TEST + "VisualUpscaleRenderTest.kt",
}
allowed.update(UI + name for name in (
    "AlkeExperience.kt", "AppRoot.kt", "CaloriesIntakeUi.kt", "Charts.kt",
    "FitnessAgeAi.kt", "InsightsScreen.kt", "ProfileAvatar.kt", "Theme.kt",
    "AlkeIcons.kt",
))
allowed.update(RES + f"drawable-nodpi/scene{i}.{ext}"
               for i in range(1, 11) for ext in ("xml", "webp"))
def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)
changed = set(git("diff", "--name-only", "--no-renames", BASE, "HEAD").decode().splitlines())
outside = sorted(changed - allowed)
if outside:
    raise SystemExit("V675 non-presentation change blocked:\n" + "\n".join(outside))
# AI prompts, evidence builder and fitness age logic are a particularly sensitive mixed source.
# Their prefix up to the existing composable block must be byte-identical.
def prefix(path, marker):
    base = git("show", f"{BASE}:{path}")
    head = git("show", f"HEAD:{path}")
    if marker not in base or marker not in head:
        raise SystemExit(f"V675 protected boundary missing: {path}")
    if base.split(marker, 1)[0] != head.split(marker, 1)[0]:
        raise SystemExit(f"V675 protected prefix changed: {path}")
# Compare the AI engine/evidence definition before its first composable; imports are unchanged.
prefix(UI + "FitnessAgeAi.kt", b"@Composable")
# Entire worker, core engines, database, BLE, main Today and Train source are excluded by the allowlist.
print(f"V675 scope PASS: {len(changed)} approved presentation/build paths; no outside change")
