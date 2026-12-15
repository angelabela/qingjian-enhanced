package app.qingjian.inputmethod.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MusicShareLinkParserTest {
    @Test fun normalizesNeteaseSongAndHashLinks() {
        val result = MusicShareLinkParser.parse("https://music.163.com/#/song?id=123456")
        assertNotNull(result)
        assertEquals("网易云音乐", result!!.platform)
        assertEquals("https://music.163.com/song?id=123456", result.canonicalUrl)
    }
    @Test fun recognizesQqMusicTrack() {
        val result = MusicShareLinkParser.parse("https://y.qq.com/n/ryqq/songDetail/003ABCDEF")
        assertNotNull(result)
        assertEquals("QQ音乐", result!!.platform)
        assertEquals("003ABCDEF", result.trackId)
    }
    @Test fun recognizesKugouHash() {
        val result = MusicShareLinkParser.parse("https://www.kugou.com/song/#hash=0123456789ABCDEF0123456789ABCDEF")
        assertNotNull(result)
        assertEquals("酷狗音乐", result!!.platform)
    }
    @Test fun recognizesKuwoTrack() {
        val result = MusicShareLinkParser.parse("https://www.kuwo.cn/play_detail/123456")
        assertNotNull(result)
        assertEquals("酷我音乐", result!!.platform)
    }
    @Test fun extractsMusicUrlFromAppShareText() {
        val text = "朋友分享：先看说明 https://example.com/info 再听 https://music.163.com/#/song?id=123456"
        val extracted = MusicShareLinkParser.extractUrl(text)
        assertEquals("网易云音乐", MusicShareLinkParser.parse(extracted)?.platform)
        assertEquals("https://music.163.com/song?id=123456", MusicShareLinkParser.parse(extracted)?.canonicalUrl)
    }

    @Test fun leavesGenericAudioProviderUrlUsable() {
        val result = MusicShareLinkParser.parse("https://soundcloud.com/artist/track")
        assertNotNull(result)
        assertEquals("https://soundcloud.com/artist/track", result!!.canonicalUrl)
    }
}
