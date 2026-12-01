package com.example

import com.example.data.model.StreamCategory
import com.example.data.network.BrowserStreamClassifier
import com.example.data.network.HlsMediaDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageScannerTest {

    @Test
    fun `classifier separates ad networks and ad DOM players from main videos`() {
        val (adNetCat, _) = BrowserStreamClassifier.classify(
            url = "https://pubads.g.doubleclick.net/gampad/ads/preroll.mp4",
            isAdDom = false,
            domAdReason = null,
            isPreviewHint = false,
            durationSec = 15,
            width = 1280,
            sizeBytes = 2_000_000L,
            hasFeatureVideoOnPage = true,
        )
        assertEquals(StreamCategory.AD_VIDEO, adNetCat)

        val (domAdCat, domReason) = BrowserStreamClassifier.classify(
            url = "https://cdn.example.com/clip.mp4",
            isAdDom = true,
            domAdReason = "Ad player (ima-ad)",
            isPreviewHint = false,
            durationSec = 12,
            width = 640,
            sizeBytes = 1_200_000L,
            hasFeatureVideoOnPage = true,
        )
        assertEquals(StreamCategory.AD_VIDEO, domAdCat)
        assertEquals("Ad player (ima-ad)", domReason)

        val (mainCat, mainReason) = BrowserStreamClassifier.classify(
            url = "https://cdn.example.com/episodes/ep01_1080p.mp4",
            isAdDom = false,
            domAdReason = null,
            isPreviewHint = false,
            durationSec = 420,
            width = 1920,
            sizeBytes = 48_000_000L,
            hasFeatureVideoOnPage = true,
        )
        assertEquals(StreamCategory.MAIN_VIDEO, mainCat)
        assertEquals(null, mainReason)
    }

    @Test
    fun `classifier still blocks youtube hosts`() {
        assertTrue(BrowserStreamClassifier.isYouTubeOrBlockedHost("https://www.youtube.com/watch?v=abc"))
        assertTrue(BrowserStreamClassifier.isYouTubeOrBlockedHost("https://rr1---sn.googlevideo.com/videoplayback"))
        assertFalse(BrowserStreamClassifier.isYouTubeOrBlockedHost("https://video.twimg.com/ext_tw_video/123.mp4"))
    }

    @Test
    fun `hls master parser sorts resolutions high to low and resolves relative urls`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080
            high/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720
            https://cdn.example.com/mid/prog.m3u8
        """.trimIndent()

        val variants = HlsMediaDownloader.parseMasterVariants(
            content = master,
            baseUrl = "https://stream.example.com/hls/master.m3u8",
        )
        assertEquals(3, variants.size)
        assertEquals("1080p", variants[0].qualityTag)
        assertEquals("https://stream.example.com/hls/high/prog.m3u8", variants[0].url)
        assertEquals("720p", variants[1].qualityTag)
        assertEquals("360p", variants[2].qualityTag)
    }

    @Test
    fun `hls media parser flags cue-out and ad discontinuity segments while keeping main segments`() {
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:10
            #EXTINF:6.0,
            seg_10.ts
            #EXT-X-CUE-OUT:10.0
            #EXTINF:5.0,
            https://ads.example.com/preroll_1.ts
            #EXTINF:5.0,
            https://ads.example.com/preroll_2.ts
            #EXT-X-CUE-IN
            #EXTINF:6.0,
            seg_11.ts
        """.trimIndent()

        val parsed = HlsMediaDownloader.parseMediaPlaylist(
            content = playlist,
            baseUrl = "https://cdn.example.com/video/index.m3u8",
        )
        assertTrue(parsed.hasEmbeddedAds)
        assertEquals(4, parsed.segments.size)
        assertEquals(2, parsed.adSegmentCount)
        assertEquals(12, parsed.totalDurationSec)
        assertFalse(parsed.segments[0].isAdSegment)
        assertTrue(parsed.segments[1].isAdSegment)
        assertTrue(parsed.segments[2].isAdSegment)
        assertFalse(parsed.segments[3].isAdSegment)
    }
}
