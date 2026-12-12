package com.otidotid.alke.helio

import android.content.Context
import com.otidotid.alke.BuildConfig
import com.otidotid.alke.data.SecurePrefs
import kotlinx.coroutines.flow.MutableStateFlow

object HelioLab {
    const val ID = "amazfit-trex-ultra2-lab"
    const val MODEL = "Amazfit T-Rex Ultra 2"
    val enabled: Boolean get() = BuildConfig.TIER == "personal"
    // Independent presentation state: a Helio teardown must never clear WHOOP telemetry.
    val liveState = MutableStateFlow(com.otidotid.alke.ble.LiveState())
    val status = MutableStateFlow("Not connected")
    val linkFailure = MutableStateFlow("None")
    val attemptCount = MutableStateFlow(0)
    val addressStatus = MutableStateFlow("Not selected")
    val authStatus = MutableStateFlow("Not attempted")
    val hrStatus = MutableStateFlow("No samples")
    val batteryStatus = MutableStateFlow("Not read")
    val historyStatus = MutableStateFlow("Not synced")
    // A registry entry or GATT link alone is not evidence of communication.
    val lastContactAt = MutableStateFlow(0L)
    fun loadContact(context: Context, address: String) {
        lastContactAt.value = context.getSharedPreferences("trex_contact", Context.MODE_PRIVATE)
            .getLong(address.uppercase(java.util.Locale.ROOT), 0L)
    }
    @Synchronized fun markContact(context: Context, address: String) {
        val now = System.currentTimeMillis() / 1000L
        val before = lastContactAt.value
        lastContactAt.value = now
        // Throttle disk writes; the in-memory time is always current.
        if (now / 30L != before / 30L) {
            context.getSharedPreferences("trex_contact", Context.MODE_PRIVATE).edit()
                .putLong(address.uppercase(java.util.Locale.ROOT), now).apply()
        }
    }
    fun liveOnly(context: Context): Boolean = context.getSharedPreferences("alke_helio_mode", Context.MODE_PRIVATE).getBoolean("live_only", true)
    fun setLiveOnly(context: Context, value: Boolean) { context.getSharedPreferences("alke_helio_mode", Context.MODE_PRIVATE).edit().putBoolean("live_only", value).apply() }
    private val keyRevisionCounter = java.util.concurrent.atomic.AtomicLong(0)
    val keyRevision: Long get() = keyRevisionCounter.get()
    fun saveKey(context: Context, value: String, address: String? = null): Boolean {
        val key = value.trim().lowercase().removePrefix("0x")
        if (!Regex("[0-9a-f]{32}").matches(key)) return false
        val prefs = SecurePrefs.of(context, "alke_helio_key")
        val saved = prefs.edit().putString("auth", key).putString("address", address?.uppercase()).commit()
        if (saved) keyRevisionCounter.incrementAndGet()
        return saved
    }
    fun hasAddressBoundKey(context: Context, address: String): Boolean = runCatching {
        val prefs = SecurePrefs.of(context, "alke_helio_key")
        val saved = prefs.getString("address", null)
        saved != null && saved.equals(address, ignoreCase = true) &&
            prefs.getString("auth", null)?.let { Regex("[0-9a-f]{32}").matches(it) } == true
    }.getOrDefault(false)
    fun key(context: Context, address: String? = null): ByteArray? {
        val prefs = SecurePrefs.of(context, "alke_helio_key")
        val savedAddress = prefs.getString("address", null)
        if (savedAddress != null && address != null && !savedAddress.equals(address, ignoreCase = true)) return null
        return prefs.getString("auth", null)?.takeIf { Regex("[0-9a-f]{32}").matches(it) }
            ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
    }
}
