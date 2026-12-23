package com.otidotid.alke.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.otidotid.alke.ai.AutomaticAiBudget
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class AiSummaryStorageTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val scope get() = SummaryScope(LocalDate.now().toString(), "test-strap")
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val focus get() = prefs("alke_synthesis_ai")
    private val insights get() = prefs("alke_insights_ai")
    private fun saveFocus(text: String, effort: Double) {
        val signature = AlkeSynthesisAi.signature(scope.strap, scope.day, 68.0, effort, 73.0)
        focus.edit().putString("alke_signature", "$signature|0").putString("alke_last_valid", text)
            .stampSummary(scope).apply()
    }
    private fun read(prefs: SharedPreferences, isFocus: Boolean) =
        AiSummarySnapshot.read(prefs.all, scope, isFocus, System.currentTimeMillis())

    @Test fun reenteringTodayDuringARealReservationUsesPreviousCompleteAnswer() {
        val module = AutomaticAiBudget.Module.FOCUS
        assertTrue(AutomaticAiBudget.reserve(context, module))
        saveFocus("Previous complete answer.", 2.3)
        val initial = read(focus,true)!!
        assertFalse(AutomaticAiBudget.reserve(context, module))
        assertTrue(AutomaticAiBudget.remaining(context, module) in 1790L..1800L)
        val changed = AlkeSynthesisAi.signature(scope.strap, scope.day, 68.0, 2.9, 73.0)
        assertNotEquals(changed + "|0", focus.getString("alke_signature", null))
        focus.edit().putLong("next_request_at_v677",System.currentTimeMillis()+60000).apply()
        assertEquals(initial,read(focus,true))
        assertNotNull(initial.localTime())
    }

    @Test fun insightsSurviveJournalUpdateAndProviderHoldWithoutChangingEvidenceKey() {
        val module = AutomaticAiBudget.Module.INSIGHTS
        val before = AlkeInsightsEvidence(scope.day,72.0,58.0,54,null,null)
        val after = before.copy(moodEvidence=listOf("Changed"))
        val originalKey = AlkeInsightsAi.key(before)
        assertTrue(AutomaticAiBudget.reserve(context,module))
        insights.edit().putString("evidence",originalKey).putString("summary","Keep this text.")
            .stampSummary(scope).apply()
        assertTrue(AutomaticAiBudget.remaining(context,module) in 3590L..3600L)
        assertNotEquals(originalKey,AlkeInsightsAi.key(after))
        AutomaticAiBudget.hold(context,module,7200L)
        assertFalse(AutomaticAiBudget.reserve(context,module))
        assertTrue(AutomaticAiBudget.remaining(context,module) in 7190L..7200L)
        val result = AlkeInsightsAi.display(after,read(insights,false),true)
        assertTrue(result.isCloudAi)
        assertTrue(result.text.contains("Keep this text."))
        assertEquals(originalKey,insights.getString("evidence",null))
    }

    @Test fun newSnapshotIsVisibleAsOneUnitToObserversAndClearDropsIt() {
        saveFocus("Earlier.", 11.0)
        val received = mutableListOf<AiSummarySnapshot?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
            received.add(read(prefs,true))
        }
        focus.registerOnSharedPreferenceChangeListener(listener)
        try {
            saveFocus("New summary.", 13.0)
            assertTrue(received.isNotEmpty())
            assertTrue(received.all { it?.text == "New summary." && it.generatedAt != null })
            focus.edit().clear().commit()
            assertNull(read(focus,true))
        } finally { focus.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}
