package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerV2SessionEpochTest {
    @Test fun newSessionReceivesUniqueEpoch() {
        val gate = ScannerV2SessionEpoch()
        val first = gate.beginSession()
        assertTrue(gate.endSession(first))
        val second = gate.beginSession()
        assertNotEquals(first, second)
        assertTrue(gate.isCurrent(second))
    }

    @Test fun callbacksFromClosedSessionAreRejectedAfterReopen() {
        val gate = ScannerV2SessionEpoch()
        val oldEpoch = gate.beginSession()
        assertEquals(oldEpoch, gate.invalidateCurrent())
        val newEpoch = gate.beginSession()
        assertFalse(gate.isCurrent(oldEpoch))
        assertTrue(gate.isCurrent(newEpoch))
        assertFalse(gate.endSession(oldEpoch))
        assertTrue(gate.isCurrent(newEpoch))
    }

    @Test fun endingSessionIsIdempotentAndDoesNotEndAnotherSession() {
        val gate = ScannerV2SessionEpoch()
        val epoch = gate.beginSession()
        assertTrue(gate.endSession(epoch))
        assertFalse(gate.endSession(epoch))
        assertNull(gate.invalidateCurrent())
    }

    @Test fun cannotBeginSecondSessionUntilCurrentOneEnds() {
        val gate = ScannerV2SessionEpoch()
        gate.beginSession()
        val error = runCatching { gate.beginSession() }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test fun invalidationIsSafeWhenNoSessionExists() {
        val gate = ScannerV2SessionEpoch()
        assertNull(gate.invalidateCurrent())
        assertFalse(gate.isCurrent(1L))
    }
}
