package com.otidotid.alke.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.otidotid.alke.analytics.AdaptivePhysiologicalHr

@Composable
internal fun rememberPhysiologicalHrModel(): AdaptivePhysiologicalHr.Model {
    val context = LocalContext.current.applicationContext
    val profile = remember(context) { ProfileStore.from(context) }
    var model by remember(profile) { mutableStateOf(profile.physiologicalHrModel) }
    DisposableEffect(profile) {
        val prefs = context.getSharedPreferences(ProfileStore.PREFS, Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> model = profile.physiologicalHrModel }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        model = profile.physiologicalHrModel
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return model
}
