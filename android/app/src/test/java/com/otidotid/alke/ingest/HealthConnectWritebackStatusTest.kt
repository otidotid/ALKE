package com.otidotid.alke.ingest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthConnectWritebackStatusTest {
    @Test fun partialPermissionFailurePreservesSuccessfulCount() {
        val result = WritebackResult(17, listOf(WritebackFailure.PERMISSION_DENIED))
        assertEquals("PARTIAL", result.statusCode)
        assertEquals(17, result.written)
        assertFalse(result.ok)
    }

    @Test fun partialRemoteFailureIsNotReportedAsSuccessOrPaused() {
        assertEquals("PARTIAL", WritebackResult(2, listOf(WritebackFailure.REMOTE_ERROR)).statusCode)
    }

    @Test fun noRecordsWithPermissionFailureIsNotSuccess() {
        assertEquals("PERMISSION_DENIED", WritebackResult(0, listOf(WritebackFailure.PERMISSION_DENIED)).statusCode)
    }

    @Test fun noNewRecordsAndNoFailureIsSuccessful() {
        val result = WritebackResult(0, emptyList())
        assertEquals("OK", result.statusCode)
        assertTrue(result.ok)
    }

    @Test fun unavailableProviderIsNotSuccessful() {
        assertEquals("REMOTE_ERROR", WritebackResult.UNAVAILABLE.statusCode)
        assertFalse(WritebackResult.UNAVAILABLE.ok)
    }
}
