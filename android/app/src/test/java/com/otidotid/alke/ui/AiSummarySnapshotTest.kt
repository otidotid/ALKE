package com.otidotid.alke.ui

import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class AiSummarySnapshotTest {
    private val zone = ZoneId.of("Asia/Jakarta")
    private val scope = SummaryScope("2026-12-23", "strap-a")
    private val made = LocalDate.parse(scope.day).atTime(6, 5).atZone(zone).toInstant().toEpochMilli()
    private val focus = mapOf(
        "alke_signature" to "today-focus-v726|strap-a|2026-12-23|82|28.6|79|0",
        "alke_last_valid" to "First complete focus.",
        AiSummarySnapshot.CREATED to made, AiSummarySnapshot.OWNER to scope.strap,
        AiSummarySnapshot.SHARING to false,
    )
    private val evidence = AlkeInsightsEvidence(scope.day, 82.0, 56.0, 50, null, null)
    private val insights = mapOf(
        "evidence" to AlkeInsightsAi.key(evidence), "summary" to "First detailed interpretation.",
        AiSummarySnapshot.CREATED to made, AiSummarySnapshot.OWNER to scope.strap,
        AiSummarySnapshot.SHARING to false,
    )
    private fun saved(record: Map<String,*>, owner: SummaryScope = scope, now: Long = made + 5_000,
                      isFocus: Boolean = true, legacy: String? = null) =
        AiSummarySnapshot.read(record, owner, isFocus, now, zone, legacy)

    @Test fun changedEffortDoesNotResetFocusOrChangeItsTime() {
        val key = AlkeSynthesisAi.signature(scope.strap, scope.day, 82.0, 30.0, 79.0) + "|0"
        assertNotEquals(key,focus["alke_signature"])
        for (seconds in listOf(1L, 1799L, 1800L, 1820L)) {
            val held = saved(focus.toMap(), now = made + seconds * 1000)!!
            assertEquals("First complete focus.", held.text)
            assertEquals("06:05", held.localTime(zone))
        }
    }

    @Test fun journalChangesDoNotRevertToLocalDuringHydrationOrWait() {
        val changed = evidence.copy(journalEntries = listOf("Gym today"), calorieEvidence = listOf("New breakfast"))
        assertNotEquals(AlkeInsightsAi.key(changed), insights["evidence"])
        val snapshot = saved(insights.toMap(), now = made + 3599000, isFocus = false)
        for (input in listOf(evidence, evidence.copy(recovery = null), changed)) {
            val result = AlkeInsightsAi.display(input, snapshot, true)
            assertTrue(result.isCloudAi)
            assertTrue(result.text.contains("First detailed interpretation."))
            assertFalse(result.canRetryCloud)
        }
        val new = insights + mapOf("summary" to "New AI after breakfast.", AiSummarySnapshot.CREATED to made+3600000L)
        val next = saved(new, now = made + 3600000, isFocus = false)
        assertEquals("07:05", next!!.localTime(zone))
        val updated = AlkeInsightsAi.display(changed, next, true)
        assertTrue(updated.text.contains("New AI after breakfast."))
        assertFalse(updated.text.contains("First detailed interpretation."))
    }

    @Test fun consentAndInitialEmptyStateRemainLocal() {
        val denied = AlkeInsightsAi.display(evidence, saved(insights, isFocus = false), false)
        assertFalse(denied.isCloudAi)
        assertFalse(denied.canRetryCloud)
        assertFalse(denied.text.contains("First detailed interpretation."))
        val empty = AlkeInsightsAi.display(evidence, null, true)
        assertFalse(empty.isCloudAi)
        assertTrue(empty.canRetryCloud)
    }

    @Test fun dayChangeDeviceSwitchClockReversalAndMalformedRecordFailClosed() {
        for ((record, isFocus) in listOf(focus to true, insights to false)) {
            val midnight = LocalDate.parse(scope.day).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            assertNull(saved(record, scope, midnight, isFocus))
            assertNull(saved(record, scope.copy(day = "2026-12-24"), midnight, isFocus))
            assertNull(saved(record, scope.copy(strap = "strap-b"), isFocus = isFocus))
            assertNull(saved(record, now = made - 500, isFocus = isFocus))
            assertNull(saved(record - AiSummarySnapshot.OWNER, isFocus = isFocus))
            assertNull(saved(record + (AiSummarySnapshot.CREATED to "bad"), isFocus = isFocus))
        }
        assertNull(saved(focus + ("alke_last_valid" to " ")))
        assertNull(saved(insights + ("summary" to ""), isFocus = false))
    }

    @Test fun runnaOptOutImmediatelyHidesPlanBasedFocus() {
        val withPlan = focus + mapOf(AiSummarySnapshot.SHARING to true,
            "alke_signature" to "today-focus-v726|strap-a|2026-12-23|82|28.6|79|843")
        assertNotNull(saved(withPlan, scope.copy(planSharing = true)))
        assertNull(saved(withPlan))
    }

    @Test fun legacyEntriesCheckScopeAndNeverInventTimestamp() {
        val fields = setOf(AiSummarySnapshot.CREATED, AiSummarySnapshot.OWNER, AiSummarySnapshot.SHARING)
        val previous = focus - fields
        assertNull(saved(previous)!!.localTime(zone))
        assertNull(saved(previous, scope.copy(strap = "strap-b")))
        assertNull(saved(previous + ("alke_signature" to "today-focus-v726|strap-a|2026-12-22|82|28.6|79|0")))
        val old = insights - fields
        assertNull(saved(old, isFocus = false))
        assertNull(saved(old, isFocus = false, legacy = "different evidence"))
        assertNotNull(saved(old, isFocus = false, legacy = AlkeInsightsAi.key(evidence)))
    }

    @Test fun cooldownWaitsOnceAndNeverReplacesLastGoodOnFailure() = runBlocking {
        for (period in listOf(1_800_000L, 3_600_000L)) {
            val waits = mutableListOf<Long>()
            var visible = "Last good"
            var calls = 0
            observeSummaryInputs(flowOf("new"), { "new" }, 650L, { period }, refresh = {
                calls++
                assertEquals(listOf(650L, period), waits)
                val response = runCatching<String> { throw IOException("offline") }.getOrThrow()
                visible = response
            }, wait = { waits += it; assertEquals("Last good",visible) })
            assertEquals("Last good",visible)
            assertEquals(1,calls)
        }
    }

    @Test fun newerEvidenceDuringHoldUsesLatestAndDoesNotCancelInFlightRequest() = runBlocking {
        val pending = MutableStateFlow("A")
        val begin = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        val finish = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<String>()
        var held = true
        val worker = launch {
            observeSummaryInputs(pending, {pending.value}, 1L, {if (held) 100L else 0L}, refresh = {
                val value = pending.value
                sent.add(value)
                entered.complete(Unit)
                finish.await()
                saved.complete(value)
            }, wait = { ms -> if (ms == 100L) { begin.complete(Unit); pending.firstNew(); held = false } })
        }
        try {
            withTimeout(3000) {
                begin.await()
                pending.value = "B"
                entered.await()
                assertEquals(listOf("B"),sent)
                pending.value = "C"
                yield()
                finish.complete(Unit)
                assertEquals("B",saved.await())
            }
        } finally { worker.cancelAndJoin() }
    }
    private suspend fun MutableStateFlow<String>.firstNew() {
        while (value == "A") yield()
    }

    @Test fun cancellationAlwaysPropagates() = runBlocking {
        var cancelled = false
        try {
            observeSummaryInputs(flowOf(1), {1}, 0L, {0L}, refresh = { throw CancellationException("left") })
        } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }
}
