package com.otidotid.alke.helio
import org.junit.Assert.*
import org.junit.Test

class TrexSyncScheduleTest {
    @Test fun interruptedSyncDoesNotRestartOnImmediateReconnect() {
        val state=TrexSyncSchedule()
        assertTrue(state.due(1000))
        state.begin(1000)
        state.finish(3000,false)
        state.manual(5000)
        assertFalse(state.due(5000))
        assertFalse(state.due(182999))
        assertTrue(state.due(183000))
    }
    @Test fun healthyPassKeepsCadenceAcrossReconnect() {
        val state=TrexSyncSchedule()
        state.begin(1000)
        state.finish(5000,true)
        assertFalse(state.due(6000))
        assertEquals(299000L,state.remaining(6000))
        assertTrue(state.due(305000))
    }
    @Test fun manualRequestCannotCreateConcurrentOrImmediatePass() {
        val state=TrexSyncSchedule()
        state.begin(1000)
        state.manual(2000)
        assertFalse(state.due(12000))
        state.finish(3000,true)
        state.manual(5000)
        assertFalse(state.due(14999))
        assertTrue(state.due(15000))
    }
}
