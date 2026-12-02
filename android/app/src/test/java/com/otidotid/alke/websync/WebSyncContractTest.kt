package com.otidotid.alke.websync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSyncContractTest {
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
