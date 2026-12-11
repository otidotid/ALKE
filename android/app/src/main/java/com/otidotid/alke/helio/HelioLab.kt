package com.otidotid.alke.helio

import android.content.Context
import com.otidotid.alke.BuildConfig
import com.otidotid.alke.data.SecurePrefs
import kotlinx.coroutines.flow.MutableStateFlow

object HelioLab {
    const val ID = "amazfit-helio-lab"
    val enabled: Boolean get() = BuildConfig.APPLICATION_ID == "com.otidotid.alke.helio.debug"
    val status = MutableStateFlow("Not connected")
    val linkFailure = MutableStateFlow("None")
    val attemptCount = MutableStateFlow(0)
    val addressStatus = MutableStateFlow("Not selected")
    val authStatus = MutableStateFlow("Not attempted")
    val hrStatus = MutableStateFlow("No samples")
    val batteryStatus = MutableStateFlow("Not read")
    val historyStatus = MutableStateFlow("Not synced")
    fun liveOnly(context: Context): Boolean = context.getSharedPreferences("alke_helio_mode", Context.MODE_PRIVATE).getBoolean("live_only", true)
    fun setLiveOnly(context: Context, value: Boolean) { context.getSharedPreferences("alke_helio_mode", Context.MODE_PRIVATE).edit().putBoolean("live_only", value).apply() }
    fun saveKey(context: Context, value: String): Boolean {
        val key = value.trim().lowercase().removePrefix("0x")
        if (!Regex("[0-9a-f]{32}").matches(key)) return false
        return SecurePrefs.of(context, "alke_helio_key").edit().putString("auth", key).commit()
    }
    fun key(context: Context): ByteArray? =
        SecurePrefs.of(context, "alke_helio_key").getString("auth", null)?.takeIf { Regex("[0-9a-f]{32}").matches(it) }
            ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
}
