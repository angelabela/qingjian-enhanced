package app.qingjian.inputmethod.service.input

import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishComposerTest {
    @Test
    fun uploadedEnglishComposerRegressionSelfTestPasses() {
        assertTrue(englishComposerSelfTest().joinToString("\n"), englishComposerSelfTest().isEmpty())
    }
}
