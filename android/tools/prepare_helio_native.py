#!/usr/bin/env python3
import pathlib, shutil, sys, subprocess, re
up=pathlib.Path(sys.argv[1])
assert subprocess.check_output(["git","-C",str(up),"rev-parse","HEAD"],text=True).strip()=="0d323c9bfb74f5374e49f90013888fb0e57fdc57"
dst=pathlib.Path("android/app/src/main/java/org/openstrap")
assert not dst.exists()
shutil.copytree(up/"protocol/src/main/kotlin/org/openstrap/protocol", dst/"protocol")
# Kotlin 1.x does not smart-cast nullable locals through the boolean alias.
channel=dst/"protocol/ChannelSession.kt"
source=channel.read_text()
old="val body = if (encrypt) c.encrypt(sid, payload) else payload"
assert source.count(old)==1
channel.write_text(source.replace(old,"val body = if (encrypt) requireNotNull(c).encrypt(sid, payload) else payload"))
ble=dst/"app/ble"
ble.mkdir(parents=True)
for name in ("GattClient.kt","GattStrapLink.kt","BleScanner.kt"):
    src=up/"app/src/main/kotlin/org/openstrap/app/ble"/name
    text=src.read_text()
    if name=="GattClient.kt":
        # ALKE compiles with SDK35; retain the upstream compatible pre-37 connection branch.
        text,n=re.subn(r'val g = if \(Build.VERSION.SDK_INT >= 37\) \{.*?\n            \} else \{\s*@Suppress\("DEPRECATION"\)\s*device.connectGatt\(context, false, callback, BluetoothDevice.TRANSPORT_LE\)\s*\}', 'val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)', text, flags=re.S)
        assert n==1
    (ble/name).write_text(text)

# Keep the Zepp account/device-list implementation from the same pinned reference.
# Only the app-facing model dependencies are extracted; no firmware updater is integrated.
app_src=up/"app/src/main/kotlin/org/openstrap/app"
for rel in ("zepp/ZeppCloud.kt","firmware/ZeppApp.kt"):
    target=dst/"app"/rel
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(app_src/rel, target)
# Retain the upstream account model without importing the entire SettingsStore.
settings_source=(app_src/"data/settings/SettingsStore.kt").read_text()
account=re.search(r"(?ms)^data class ZeppAccount\(.*?^\}", settings_source)
assert account is not None
account_target=dst/"app/data/settings/ZeppAccount.kt"
account_target.parent.mkdir(parents=True, exist_ok=True)
account_target.write_text("package org.openstrap.app.data.settings\n\n"+account.group(0)+"\n")
# ZeppCloud needs only the exact upstream device identity constants.
firmware_source=(app_src/"firmware/FirmwareCloud.kt").read_text()
identity=re.search(r"(?ms)^data class StrapIdentity\(.*?^\}", firmware_source)
assert identity is not None
constants=re.findall(r"(?m)^\s*const val (?:DEVICE_SOURCE_GLOBAL|DEVICE_SOURCE_CHINA|PRODUCT_ID) = \d+\s*$", identity.group(0))
assert len(constants)==3
(dst/"app/firmware/StrapIdentity.kt").write_text("package org.openstrap.app.firmware\n\nobject StrapIdentity {\n"+ "\n".join(x.strip() for x in constants)+"\n}\n")
# ALKE uses only Zepp's fixed regional endpoints; do not allow redirects of authenticated API calls.
cloud=dst/"app/zepp/ZeppCloud.kt"
cloud_source=cloud.read_text()
old="            conn.connectTimeout = 15_000"
assert cloud_source.count(old)==2
cloud.write_text(cloud_source.replace(old,"            conn.instanceFollowRedirects = false\n"+old))
assets=pathlib.Path("android/app/src/main/assets/helio-protocol-license")
assets.mkdir(parents=True,exist_ok=True)
for n in ("LICENSE-MIT","LICENSE-APACHE"): shutil.copyfile(up/n,assets/n)
(assets/"SOURCE.txt").write_text("ALKE Helio protocol adapter includes unstrap reference code by its contributors. https://github.com/sayed0am/unstrap commit 0d323c9bfb74f5374e49f90013888fb0e57fdc57. MIT or Apache-2.0. BleScanner and GattStrapLink copied unchanged; GattClient modified only for SDK35 compatibility; protocol has one Kotlin nullability compatibility adjustment. ZeppCloud and ZeppApp from pinned upstream; extracted account model and device constants; disabled API redirects. ALKE does not persist cloud session tokens.\n")
