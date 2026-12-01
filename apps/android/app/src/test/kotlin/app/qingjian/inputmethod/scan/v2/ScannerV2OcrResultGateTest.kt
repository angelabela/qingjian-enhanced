package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScannerV2OcrResultGateTest {
    @Test
    fun requiresTwoMatchingFrames() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("青简输入法", 100))
        assertEquals("青简输入法", gate.accept("青简输入法", 180))
    }

    @Test
    fun normalizesLineEndingsAndWhitespaceOnly() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("  第一行  \r\n第二   行 ", 100))
        assertEquals("第一行\n第二 行", gate.accept("第一行\n第二 行", 200))
    }

    @Test
    fun changedTextStartsANewConfirmationSequence() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("旧文本", 100))
        assertNull(gate.accept("新文本", 200))
        assertEquals("新文本", gate.accept("新文本", 300))
    }

    @Test
    fun expiredWindowStartsANewConfirmationSequence() {
        val gate = ScannerV2OcrResultGate(requiredHits = 2, windowMillis = 500)
        assertNull(gate.accept("稳定文本", 100))
        assertNull(gate.accept("稳定文本", 700))
        assertEquals("稳定文本", gate.accept("稳定文本", 800))
    }

    @Test
    fun emptyInputResetsPreviousCandidate() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("待确认", 100))
        assertNull(gate.accept("  \n ", 150))
        assertNull(gate.accept("待确认", 200))
        assertEquals("待确认", gate.accept("待确认", 250))
    }

    @Test
    fun oversizedTextIsRejectedWithoutTruncation() {
        val gate = ScannerV2OcrResultGate(maxCharacters = 4)
        assertNull(gate.accept("过长文本内容", 100))
        assertNull(gate.accept("过长文本内容", 200))
        assertNull(gate.accept("短文", 300))
        assertEquals("短文", gate.accept("短文", 400))
    }

    @Test
    fun resetBreaksConfirmationSequenceAfterInterruptedRecognition() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("连续帧文本", 100))
        gate.reset()
        assertNull(gate.accept("连续帧文本", 200))
        assertEquals("连续帧文本", gate.accept("连续帧文本", 300))
    }

    @Test
    fun sameTextCanBePresentedAgainAfterPresentationFailureResetsGate() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("相同识别内容", 100))
        assertEquals("相同识别内容", gate.accept("相同识别内容", 200))

        // If the overlay root/card could not be attached, the presentation
        // coordinator resets the gate so a later frame can retry the same text.
        gate.reset()
        assertNull(gate.accept("相同识别内容", 300))
        assertEquals("相同识别内容", gate.accept("相同识别内容", 400))
    }

    @Test
    fun emittedTextIsNotRepeatedUntilCandidateChanges() {
        val gate = ScannerV2OcrResultGate()
        assertNull(gate.accept("同一内容", 100))
        assertEquals("同一内容", gate.accept("同一内容", 200))
        assertNull(gate.accept("同一内容", 300))
        assertNull(gate.accept("另一个内容", 400))
        assertEquals("另一个内容", gate.accept("另一个内容", 500))
    }
}
