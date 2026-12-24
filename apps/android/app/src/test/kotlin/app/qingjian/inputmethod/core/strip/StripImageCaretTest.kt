package app.qingjian.inputmethod.core.strip

import org.junit.Assert.assertEquals
import org.junit.Test

class StripImageCaretTest {
    @Test
    fun emptyPreeditDoesNotHitStaleCaretEdges() {
        val image = StripImage(
            frameId = 1L,
            width = 240,
            height = 48,
            candidatesTop = 20,
            background = 0,
            candidateIndices = listOf(0),
            candidateTexts = listOf("remembered"),
            preedit = "",
            hits = emptyList(),
            wordRects = emptyMap(),
            emoji = emptySet(),
            // 模拟旧布局几何未清除，但当前候选帧已没有拼音。
            preeditEdges = listOf(8f, 28f, 48f),
            preeditTop = 0f,
            preeditBottom = 18f,
        )

        assertEquals(-1, image.caretAt(8f, 8f))
        assertEquals(-1, image.caretNear(8f))
    }

    @Test
    fun nonEmptyPreeditKeepsCaretHitTesting() {
        val image = StripImage(
            frameId = 2L,
            width = 240,
            height = 48,
            candidatesTop = 20,
            background = 0,
            candidateIndices = emptyList(),
            candidateTexts = emptyList(),
            preedit = "abc",
            hits = emptyList(),
            wordRects = emptyMap(),
            emoji = emptySet(),
            preeditEdges = listOf(8f, 28f, 48f, 68f),
            preeditTop = 0f,
            preeditBottom = 18f,
        )

        assertEquals(1, image.caretNear(29f))
    }
}
