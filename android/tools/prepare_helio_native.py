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
assets=pathlib.Path("android/app/src/main/assets/helio-protocol-license")
assets.mkdir(parents=True,exist_ok=True)
for n in ("LICENSE-MIT","LICENSE-APACHE"): shutil.copyfile(up/n,assets/n)
(assets/"SOURCE.txt").write_text("ALKE Helio protocol adapter includes unstrap reference code by its contributors. https://github.com/sayed0am/unstrap commit 0d323c9bfb74f5374e49f90013888fb0e57fdc57. MIT or Apache-2.0. BleScanner and GattStrapLink copied unchanged; GattClient modified only for SDK35 compatibility; protocol has one Kotlin nullability compatibility adjustment.\n")
