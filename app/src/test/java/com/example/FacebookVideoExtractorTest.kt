package com.example

import com.example.data.model.MediaPlatform
import com.example.data.network.FacebookVideoExtractor
import com.example.data.network.SocialMediaExtractor
import com.example.ui.localization.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FacebookVideoExtractorTest {

    private val extractor = FacebookVideoExtractor()
    private val socialExtractor = SocialMediaExtractor(extractor)

    @Test
    fun extractFirstUrl_handlesShareTextAndPlainLinks() {
        val shareText = "Check out this reel! https://www.facebook.com/reel/1234567890?s=yWDuG2"
        assertEquals(
            "https://www.facebook.com/reel/1234567890?s=yWDuG2",
            extractor.extractFirstUrl(shareText),
        )
    }

    @Test
    fun isValidFacebookUrl_acceptsFacebookDomainsAndRejectsOthers() {
        assertTrue(extractor.isValidFacebookUrl("https://www.facebook.com/watch/?v=12345"))
        assertTrue(extractor.isValidFacebookUrl("https://fb.watch/abcDEF12/"))
        assertTrue(extractor.isValidFacebookUrl("https://m.facebook.com/story.php?story_fbid=1"))
        assertFalse(extractor.isValidFacebookUrl("https://example.com/video.mp4"))
        assertFalse(extractor.isValidFacebookUrl("javascript:alert(1)"))
    }

    @Test
    fun socialExtractor_detectsSupportedPlatformsAndYouTube() {
        assertEquals(
            MediaPlatform.FACEBOOK,
            socialExtractor.detectPlatform("https://fb.watch/abc123/"),
        )
        assertEquals(
            MediaPlatform.INSTAGRAM,
            socialExtractor.detectPlatform("https://www.instagram.com/reel/CxYZ123/"),
        )
        assertEquals(
            MediaPlatform.PINTEREST,
            socialExtractor.detectPlatform("https://pin.it/4abcDEF"),
        )
        assertEquals(
            MediaPlatform.PINTEREST,
            socialExtractor.detectPlatform("https://in.pinterest.com/pin/123456789/"),
        )
        assertEquals(
            MediaPlatform.TIKTOK,
            socialExtractor.detectPlatform("https://vm.tiktok.com/ZM6abc123/"),
        )
        assertNull(socialExtractor.detectPlatform("https://example.com/video"))
        assertTrue(socialExtractor.isYouTubeUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(socialExtractor.isYouTubeUrl("https://youtu.be/dQw4w9WgXcQ"))
    }

    @Test
    fun socialExtractor_parsesPinterestAndTikWmAndInstagramPayloads() {
        val pinHtml = """
            <html><head>
            <meta property="og:title" content="Sunset Pin | Pinterest">
            <meta property="og:image" content="https://i.pinimg.com/736x/ab/cd.jpg">
            </head><body>
            <script>{"video_list":{"V_720P":{"url":"https:\/\/v1.pinimg.com\/videos\/mc\/720p\/test.mp4"}}}</script>
            </body></html>
        """.trimIndent()
        val pinInfo = socialExtractor.parsePinterestHtml("https://pin.it/1", "https://www.pinterest.com/pin/1/", pinHtml)
        assertEquals("https://v1.pinimg.com/videos/mc/720p/test.mp4", pinInfo.hdUrl)
        assertEquals("Sunset Pin", pinInfo.title)

        val tikWmJson = """
            {"code":0,"data":{"title":"Cool Clip","duration":15,"hdplay":"https://cdn.tikwm.com/hd.mp4","play":"https://cdn.tikwm.com/sd.mp4","hd_size":2048,"size":1024,"cover":"https://cdn.tikwm.com/cover.jpg","author":{"nickname":"Tester"}}}
        """.trimIndent()
        val tikInfo = socialExtractor.parseTikWmJson("https://vm.tiktok.com/1", "https://www.tiktok.com/@a/video/1", tikWmJson)
        assertNotNull(tikInfo)
        assertEquals("https://cdn.tikwm.com/hd.mp4", tikInfo?.hdUrl)
        assertEquals("https://cdn.tikwm.com/sd.mp4", tikInfo?.sdUrl)
        assertEquals(15_000L, tikInfo?.durationMs)

        val igHtml = """
            <html><head><meta property="og:title" content="Fun Reel on Instagram"></head>
            <body>{"video_url":"https:\/\/scontent.cdninstagram.com\/v\/reel.mp4","username":"ig_user"}</body></html>
        """.trimIndent()
        val igInfo = socialExtractor.parseInstagramHtml("https://www.instagram.com/reel/abc/", "https://www.instagram.com/reel/abc/", igHtml)
        assertEquals("https://scontent.cdninstagram.com/v/reel.mp4", igInfo.hdUrl)
        assertEquals("ig_user", igInfo.author)
    }

    @Test
    fun formatUtils_formatsDurationAndSize() {
        assertEquals("1:05", FormatUtils.formatDuration(65_000L))
        assertEquals("1:02:03", FormatUtils.formatDuration(3_723_000L))
        assertEquals("12.5 MB", FormatUtils.formatFileSize(12L * 1024L * 1024L + 512L * 1024L))
    }
}
