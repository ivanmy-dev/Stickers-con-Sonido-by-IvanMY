package com.consecity.stickerssonido.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceManagerTest {

    @Test
    fun extractUrl_findsInstagramAndFacebookAndTikTokLinks() {
        val ig = "Mira este reel https://www.instagram.com/reel/DgzAuWiAG3g/?lqvp=ZHkzcjdzZjhsZzRt"
        val extractedIg = MediaSourceManager.extractUrl(ig)!!
        assertEquals("https://www.instagram.com/reel/DgzAuWiAG3g/?lqvp=ZHkzcjdzZjhsZzRt", extractedIg)
        assertTrue(MediaSourceManager.isInstagramUrl(extractedIg))

        assertTrue(MediaSourceManager.isFacebookUrl("https://www.facebook.com/share/v/1E5abc/"))
        assertTrue(MediaSourceManager.isTikTokUrl("https://vt.tiktok.com/ZSGuYctnN/"))
    }

    @Test
    fun instagramExtractor_parsesShortcodeAndEscapedMp4() {
        val url = "https://www.instagram.com/reel/DgzAuWiAG3g/?lqvp=ZHkzcjdzZjhsZzRt"
        assertEquals("DgzAuWiAG3g", InstagramExtractor.extractShortcode(url))

        val fakeEmbedHtml = """
            <script>
            {"video_url":"https:\/\/scontent.cdninstagram.com\/v\/t50.2886-16\/video.mp4?efg=1\u0026oh=abc"}
            </script>
        """.trimIndent()
        val parsed = InstagramExtractor.extractVideoUrlFromText(fakeEmbedHtml)
        assertEquals("https://scontent.cdninstagram.com/v/t50.2886-16/video.mp4?efg=1&oh=abc", parsed)
    }

    @Test
    fun mediaSniffer_extractsFacebookAndInstagramVideoUrls() {
        val fbJson = """{"browser_native_hd_url":"https:\/\/video.xx.fbcdn.net\/v\/reel.mp4?efg=1\u0026oh=xyz"}"""
        assertEquals("https://video.xx.fbcdn.net/v/reel.mp4?efg=1&oh=xyz", MediaSniffer.extractVideoUrl(fbJson))

        val igJson = """{"video_versions":[{"width":720,"url":"https:\/\/scontent.cdninstagram.com\/v\/clip.mp4?a=1\u0026b=2"}]}"""
        assertEquals("https://scontent.cdninstagram.com/v/clip.mp4?a=1&b=2", MediaSniffer.extractVideoUrl(igJson))
    }
}
