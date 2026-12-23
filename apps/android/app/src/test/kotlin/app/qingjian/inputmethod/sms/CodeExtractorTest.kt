package app.qingjian.inputmethod.sms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodeExtractorTest {
    @Test
    fun extractsCommonSmsVerificationFormats() {
        assertEquals("123456", CodeExtractor.extract("123456 为您的登录验证码")?.code)
        assertEquals("123456", CodeExtractor.extract("G-123456 是你的 Google 验证码")?.code)
        assertEquals("654321", CodeExtractor.extract("验证码：654321")?.code)
    }

    @Test
    fun ignoresNonVerificationNumbersAndUnsupportedPickupCode() {
        assertNull(CodeExtractor.extract("账户余额 123456 元"))
        assertNull(CodeExtractor.extract("会议室号 123456"))
        assertNull(CodeExtractor.extract("取件码 3-2-5566"))
        assertNull(CodeExtractor.extract("流量 123456 MB"))
    }
}
