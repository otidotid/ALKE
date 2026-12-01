package com.otidotid.alke.helio.lab;

/** Bluetooth SIG Heart Rate Measurement (0x2A37). No synthetic readings. */
public final class HeartRatePacket {
    private HeartRatePacket() {}
    public static int bpm(byte[] value) {
        if (value == null || value.length < 2) return -1;
        int flags = value[0] & 255;
        if ((flags & 6) == 4) return -1; // sensor contact supported but not detected
        if ((flags & 1) != 0 && value.length < 3) return -1;
        int hr = (value[1] & 255) | (((flags & 1) != 0) ? (value[2] & 255) << 8 : 0);
        return hr >= 30 && hr <= 220 ? hr : -1;
    }
}
