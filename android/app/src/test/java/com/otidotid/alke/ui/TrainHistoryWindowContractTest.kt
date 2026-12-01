package com.otidotid.alke.ui

import com.otidotid.alke.data.HybridHistoryPolicy
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class TrainHistoryWindowContractTest {
    @Test fun sessionVisibilityMatchesSharedRetentionBoundaries() {
        val today = LocalDate.of(2026, 12, 1)
        assertEquals(HybridHistoryPolicy.Tier.FULL_LOCAL, HybridHistoryPolicy.tier(today, today))
        assertEquals(HybridHistoryPolicy.Tier.FULL_LOCAL, HybridHistoryPolicy.tier(today.minusDays(14), today))
        assertEquals(HybridHistoryPolicy.Tier.COMPACT_LOCAL, HybridHistoryPolicy.tier(today.minusDays(15), today))
        assertEquals(HybridHistoryPolicy.Tier.COMPACT_LOCAL, HybridHistoryPolicy.tier(today.minusDays(21), today))
        assertEquals(HybridHistoryPolicy.Tier.ENCRYPTED_CLOUD_ELIGIBLE, HybridHistoryPolicy.tier(today.minusDays(22), today))
        assertEquals(HybridHistoryPolicy.Tier.FUTURE, HybridHistoryPolicy.tier(today.plusDays(1), today))
    }
}
