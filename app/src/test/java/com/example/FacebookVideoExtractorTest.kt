package com.example

import com.example.data.network.FacebookVideoExtractor
import com.example.ui.localization.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FacebookVideoExtractorTest {

    private val extractor = FacebookVideoExtractor()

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
    fun formatUtils_formatsDurationAndSize() {
        assertEquals("1:05", FormatUtils.formatDuration(65_000L))
        assertEquals("1:02:03", FormatUtils.formatDuration(3_723_000L))
        assertEquals("12.5 MB", FormatUtils.formatFileSize(12L * 1024L * 1024L + 512L * 1024L))
    }
}
