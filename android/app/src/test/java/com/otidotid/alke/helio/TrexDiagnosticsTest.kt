package com.otidotid.alke.helio

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TrexDiagnosticsTest {
    @Test fun socketErrorsRetainReasonButRedactIdentifiers() {
        val actual = TrexDiagnostics.socketError(IOException("read failed, socket might closed or timeout, read ret: -1, AA:BB:CC:DD:EE:FF"))
        assertTrue(actual.contains("read ret: -1"))
        assertTrue(actual.contains("[address]"))
        assertFalse(actual.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(TrexDiagnostics.sanitize("0123456789abcdef0123456789abcdef").contains("0123456789abcdef"))
    }

    @Test fun diagnosticsBoundedAndSingleLine() {
        val clean = TrexDiagnostics.sanitize("one\ntwo\rthree\t" + "x".repeat(400))
        assertTrue(clean.length <= 300)
        assertFalse(clean.contains('\n'))
        assertFalse(clean.contains('\r'))
        assertFalse(clean.contains('\t'))
    }
}
