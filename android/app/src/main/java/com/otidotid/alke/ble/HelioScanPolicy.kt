package com.otidotid.alke.ble

/** Candidates are not authenticated identities. Never select an anonymous device automatically. */
internal object HelioScanPolicy {
    fun isCandidate(name: String, services: List<String>): Boolean {
        if (name.contains("whoop", ignoreCase = true) ||
            services.any { it.startsWith("6108", ignoreCase = true) && it.endsWith("1c8cb0f8dcc6", ignoreCase = true) }) return false
        val named = Regex("(?i)^(amazfit[ -]+)?helio[ -]+strap(?:[ -]+[a-z0-9]{4})?$").matches(name.trim())
        val hr = services.any { it.equals("0000180d-0000-1000-8000-00805f9b34fb", true) }
        val vendor = services.any { it.equals("0000fee0-0000-1000-8000-00805f9b34fb", true) || it.endsWith("-3512-2118-0009af100700", true) }
        return named || vendor || (name.isBlank() && hr)
    }
}
