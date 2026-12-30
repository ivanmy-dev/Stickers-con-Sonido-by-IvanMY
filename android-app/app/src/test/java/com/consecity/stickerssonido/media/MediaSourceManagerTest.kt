package com.consecity.stickerssonido.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun googleAndDirectImageLinks_areRecognizedAndExtracted() {
        val imgres = "https://www.google.com/imgres?imgurl=https%3A%2F%2Fexample.com%2Ffoto%20meme.png&tbnid=abc123&imgrefurl=https%3A%2F%2Fexample.com"
        assertTrue(MediaSourceManager.isLikelyImageLink(imgres))
        assertEquals("https://example.com/foto meme.png", MediaSourceManager.extractGoogleImageCandidate(imgres))

        val gUrl = "https://www.google.com/url?sa=i&url=https%3A%2F%2Fcdn.site.org%2Fpic.webp"
        assertTrue(MediaSourceManager.isLikelyImageLink(gUrl))
        assertEquals("https://cdn.site.org/pic.webp", MediaSourceManager.extractGoogleImageCandidate(gUrl))

        assertTrue(MediaSourceManager.isLikelyImageLink("https://encrypted-tbn0.gstatic.com/images?q=tbn:ANd9GcTest"))
        assertTrue(MediaSourceManager.isLikelyImageLink("https://images.app.goo.gl/xyz123"))
        assertTrue(MediaSourceManager.isLikelyImageLink("https://example.com/image.jpg?width=800"))

        assertFalse(MediaSourceManager.isLikelyImageLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(MediaSourceManager.isLikelyImageLink("https://www.instagram.com/reel/DgzAuWiAG3g/"))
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
