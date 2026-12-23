package app.qingjian.inputmethod.service.input

import org.junit.Assert.assertTrue
import org.junit.Test

class PairEngineTest {
    @Test
    fun migratedPairRulesMatchTheirBuiltInCases() {
        val failures = PairEngine().selfTest()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
