package com.otidotid.alke.websync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSyncContractTest {
    @Test fun automaticScanCooldownDoesNotBlockManualOrFirstSync() {
        val last = 1000000L
        assertTrue(WebSync.skipRecentAutomatic(false, last, last + 1000L))
        assertTrue(!WebSync.skipRecentAutomatic(true, last, last + 1000L))
        assertTrue(!WebSync.skipRecentAutomatic(false, 0L, last))
        assertTrue(!WebSync.skipRecentAutomatic(false, last, last - 1L))
        assertTrue(!WebSync.skipRecentAutomatic(false, last, last + WebSync.AUTO_MIN_INTERVAL_MS))
    }

    @Test fun archiveAbsenceIsNotDeletion() {
        val row = WebSync.DismissalKey("sleep", "owner-a", 100L, 200L)
        assertTrue(!WebSync.shouldPropagateDismissal(row, emptySet(), false))
        assertTrue(!WebSync.shouldPropagateDismissal(row, setOf(row), true))
        assertTrue(WebSync.shouldPropagateDismissal(row, setOf(row), false))
    }

    @Test fun dismissalsRequireExactCategoryOwnerAndSpan() {
        val row = WebSync.DismissalKey("workout", "owner-a", 100L, 200L)
        for (marker in listOf(row.copy(ownerHash = "owner-b"), row.copy(start = 101L),
            row.copy(end = 201L), row.copy(category = "sleep"))) {
            assertTrue(!WebSync.shouldPropagateDismissal(row, setOf(marker), false))
        }
        assertTrue(WebSync.shouldPropagateDismissal(row, setOf(row), false))
        val lab = row.copy(category = "lab_marker")
        assertTrue(!WebSync.shouldPropagateDismissal(lab, setOf(lab), false))
    }

    @Test fun revisionsIncreaseEvenIfClockMovesBackwards() {
        assertEquals(100L, WebSync.revision(0L, 100L))
        assertEquals(101L, WebSync.revision(100L, 95L))
        assertEquals(101L, WebSync.revision(100L, 100L))
        assertEquals(150L, WebSync.revision(100L, 150L))
    }

    @Test fun httpsWorkerOriginOnly() {
        assertEquals("https://example-sync.example-account.workers.dev",
            WebSync.endpoint("https://example-sync.example-account.workers.dev/"))
        for (invalid in listOf(
            "http://example-sync.example-account.workers.dev",
            "https://example-sync.example-account.workers.dev.evil.example",
            "https://example-sync.example-account.workers.dev:444",
            "https://example-sync.example-account.workers.dev/path",
            "https://user@example-sync.example-account.workers.dev",
            "https://example-sync.example-account.workers.dev?token=x",
            "https://example-sync.example-account.workers.dev#fragment"
        )) {
            assertTrue(invalid, runCatching { WebSync.endpoint(invalid) }.isFailure)
        }
    }
}
