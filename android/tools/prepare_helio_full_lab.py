#!/usr/bin/env python3
"""Pin-preserving lab patch to the independently licensed unstrap 3.1.0 reference.
No proprietary ALKE production files are copied or modified.
"""
import pathlib, sys, shutil, re, subprocess
root = pathlib.Path(sys.argv[1]).resolve()
pin = "0d323c9bfb74f5374e49f90013888fb0e57fdc57"
assert subprocess.check_output(["git", "-C", str(root), "rev-parse", "HEAD"], text=True).strip() == pin
app = root / "app"
def replace(file, old, new):
    p = root / file
    s = p.read_text()
    assert s.count(old) == 1, f"Unexpected source contract: {file}: {old}"
    p.write_text(s.replace(old, new))
replace("app/build.gradle.kts", 'applicationId = "org.openstrap.app"', 'applicationId = "com.otidotid.alke.helio.full"')
replace("app/build.gradle.kts", 'manifestPlaceholders["appLabel"] = "@string/app_name"', 'manifestPlaceholders["appLabel"] = "ALKE - HELIO"')
for p in (app / "src/main/res").glob("values*/strings.xml"):
    s = p.read_text()
    p.write_text(re.sub(r'(<string name="app_name">).*?(</string>)', r'\g<1>ALKE - HELIO\g<2>', s))
replace("app/src/main/kotlin/org/openstrap/app/data/settings/SettingsStore.kt",
        "val updateAuto: Flow<Boolean> = read { it[updateAutoKey] ?: true }",
        "val updateAuto: Flow<Boolean> = read { false }")
replace("app/src/main/kotlin/org/openstrap/app/update/AppUpdater.kt",
        "val json = get(Releases.API, github = true)", 'val json = "[]"')
p = app / "src/main/AndroidManifest.xml"
s = p.read_text()
s = re.sub(r'\s*<uses-permission android:name="android\.permission\.health\.[A-Z_]+" />', '', s)
s = s.replace('<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />','')
p.write_text(s)
p = app / "src/main/res/xml/shortcuts.xml"
s = p.read_text()
p.write_text(s.replace('android:targetPackage="org.openstrap.app"', 'android:targetPackage="com.otidotid.alke.helio.full"'))
assets = app / "src/main/assets/helio-lab-licenses"
assets.mkdir(parents=True, exist_ok=True)
for f in ["LICENSE-MIT", "LICENSE-APACHE"]:
    shutil.copyfile(root / f, assets / f)
if (root / "licenses").is_dir():
    shutil.copytree(root / "licenses", assets / "upstream-licenses", dirs_exist_ok=True)
(assets / "SOURCE.txt").write_text("ALKE - HELIO independent integration lab\nBased on unstrap v3.1.0, by OpenStrap contributors.\nhttps://github.com/sayed0am/unstrap\nPinned commit: " + pin + "\nMIT / Apache-2.0; bundled fonts retain their original licenses.\nChanges: isolated application ID and label, disabled upstream updates, blocked Health Connect permissions, preserved upstream device protocol, and launcher shortcut targets.\nNot the production ALKE scoring engines or UI.\n")
print("Pinned lab package patched; no demo mode, no Health Connect permissions, no upstream automatic update.")
