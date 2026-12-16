package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
class CoachSnapshotDirtyDaysTest {
    @Test fun exactChangesAndDeletes() {
        val old=mapOf("2026-12-13" to "a","2026-12-14" to "b","2026-12-15" to "c")
        val new=mapOf("2026-12-14" to "edited","2026-12-15" to "c")
        assertEquals(setOf("2026-12-13","2026-12-14","2026-12-16"),CoachSnapshotMatrix.dirtyDays(old,new,"2026-12-16"))
    }
}
