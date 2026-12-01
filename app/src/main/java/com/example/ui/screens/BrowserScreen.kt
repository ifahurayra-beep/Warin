package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.model.BrowserDetectedStream
import com.example.data.model.BrowserScanFilter
import com.example.data.model.BrowserScanUiState
import com.example.data.model.DownloadTaskState
import com.example.data.model.StreamCategory
import com.example.data.model.StreamFormat
import com.example.data.model.VideoQuality
import com.example.data.network.BrowserStreamClassifier
import com.example.ui.localization.FormatUtils
import com.example.ui.localization.LocalAppStrings
import com.example.ui.theme.AmberContainerLight
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.EmeraldContainerDark
import com.example.ui.theme.EmeraldContainerLight
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.MonoFontFamily
import org.json.JSONTokener
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

private const val FALLBACK_MOBILE_CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

private fun buildCleanMobileUa(context: Context): String {
    val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
    if (defaultUa.isBlank()) return FALLBACK_MOBILE_CHROME_UA
    return defaultUa
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .replace(Regex("""Version/\d+(\.\d+)*\s*"""), "")
        .trim()
}

private data class BrowserBookmark(
    val title: String,
    val subtitle: String,
    val url: String,
    val accentColor: Color,
)

private val DEFAULT_BOOKMARKS = listOf(
    BrowserBookmark("Facebook", "Reels & Watch", "https://m.facebook.com/", Color(0xFF1877F2)),
    BrowserBookmark("Instagram", "Reels & Posts", "https://www.instagram.com/", Color(0xFFE1306C)),
    BrowserBookmark("TikTok", "For You & Clips", "https://www.tiktok.com/", Color(0xFF111827)),
    BrowserBookmark("Pinterest", "Video Pins", "https://www.pinterest.com/", Color(0xFFE60023)),
    BrowserBookmark("X (Twitter)", "Videos & Media", "https://x.com/", Color(0xFF0F172A)),
    BrowserBookmark("Google", "Search any site", "https://www.google.com/", Color(0xFF0F766E)),
)

private val VIDEO_OBSERVER_JS = """
    (function() {
        try {
            if (!window.__clipVaultReport) {
                window.__clipVaultReport = function(url) {
                    if (!url || typeof url !== 'string') return;
                    if (!url.startsWith('http://') && !url.startsWith('https://')) return;
                    if (window.ClipVaultBridge && window.ClipVaultBridge.onVideoDetected) {
                        window.ClipVaultBridge.onVideoDetected(url, document.title || '');
                    }
                };
            }
            if (!window.__clipVaultScan) {
                window.__clipVaultScan = function() {
                    try {
                        var videos = document.querySelectorAll('video');
                        for (var i = 0; i < videos.length; i++) {
                            var v = videos[i];
                            if (v.currentSrc) window.__clipVaultReport(v.currentSrc);
                            if (v.src) window.__clipVaultReport(v.src);
                            var sources = v.querySelectorAll('source');
                            for (var j = 0; j < sources.length; j++) {
                                if (sources[j].src) window.__clipVaultReport(sources[j].src);
                            }
                        }
                        if (window.performance && window.performance.getEntriesByType) {
                            var entries = window.performance.getEntriesByType('resource');
                            for (var k = 0; k < entries.length; k++) {
                                var name = entries[k].name || '';
                                if ((name.indexOf('.mp4') !== -1 || name.indexOf('.m3u8') !== -1) &&
                                    name.indexOf('bytestart=') === -1 && name.indexOf('byteend=') === -1) {
                                    window.__clipVaultReport(name);
                                }
                            }
                        }
                    } catch (e) {}
                };
            }
            if (!window.__clipVaultHooked) {
                window.__clipVaultHooked = true;
                document.addEventListener('play', function(ev) {
                    var target = ev.target;
                    if (target && target.tagName === 'VIDEO') {
                        window.__clipVaultReport(target.currentSrc || target.src || '');
                    }
                    window.__clipVaultScan();
                }, true);
                var scanTimer = null;
                var obs = new MutationObserver(function() {
                    if (scanTimer) clearTimeout(scanTimer);
                    scanTimer = setTimeout(function() { window.__clipVaultScan(); }, 650);
                });
                if (document.body) {
                    obs.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
                }
            }
            window.__clipVaultScan();
        } catch (e) {}
    })();
""".trimIndent()

private val DEEP_SCAN_JS = """
    (function() {
        var found = {};
        var results = [];
        var pageTitle = document.title || '';
        var ogImgEl = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
        var fallbackPoster = ogImgEl ? (ogImgEl.content || '') : '';

        function addCandidate(rawUrl, info) {
            if (!rawUrl || typeof rawUrl !== 'string') return;
            var u = rawUrl.trim().replace(/&amp;/g, '&').replace(/\\u002F/gi, '/').replace(/\\\//g, '/');
            if (!u.startsWith('http://') && !u.startsWith('https://')) return;
            if (u.indexOf('bytestart=') !== -1 || u.indexOf('byteend=') !== -1) return;
            if (!found[u]) {
                found[u] = {
                    url: u,
                    title: (info && info.title) || pageTitle,
                    poster: (info && info.poster) || fallbackPoster,
                    duration: (info && info.duration) || -1,
                    width: (info && info.width) || 0,
                    height: (info && info.height) || 0,
                    isAdDom: !!(info && info.isAdDom),
                    adReason: (info && info.adReason) || '',
                    isPreview: !!(info && info.isPreview)
                };
                results.push(found[u]);
            } else if (info) {
                if (info.duration > 0 && found[u].duration <= 0) found[u].duration = info.duration;
                if (info.width > 0 && found[u].width <= 0) found[u].width = info.width;
                if (info.height > 0 && found[u].height <= 0) found[u].height = info.height;
                if (info.poster && !found[u].poster) found[u].poster = info.poster;
                if (info.isAdDom) {
                    found[u].isAdDom = true;
                    found[u].adReason = info.adReason || found[u].adReason;
                }
            }
        }

        function detectAdDom(el) {
            var adRe = /(ima-ad|google-ima|ad-container|ad-player|ad-overlay|video-ad|preroll|pre-roll|midroll|mid-roll|postroll|sponsored|advertisement|doubleclick|googlesyndication|vast|vpaid|teads|taboola|outbrain|mgid|adsterra|exoclick|promo-video)/i;
            var cur = el;
            for (var depth = 0; cur && depth < 6; depth++) {
                var cls = (cur.className && typeof cur.className === 'string') ? cur.className : '';
                var id = cur.id || '';
                var aria = cur.getAttribute ? (cur.getAttribute('aria-label') || '') : '';
                var dataAd = cur.getAttribute ? ((cur.getAttribute('data-ad') || '') + ' ' + (cur.getAttribute('data-ad-status') || '')) : '';
                var combined = id + ' ' + cls + ' ' + aria + ' ' + dataAd;
                var m = adRe.exec(combined);
                if (m) {
                    return { isAdDom: true, adReason: 'Ad player (' + m[1] + ')' };
                }
                if (depth <= 2 && cur.innerText && cur.innerText.length < 180) {
                    if (/^\s*(sponsored|advertisement|skip ad|ad\s*\u00b7)/i.test(cur.innerText)) {
                        return { isAdDom: true, adReason: 'Sponsored / Ad label' };
                    }
                }
                cur = cur.parentElement;
            }
            return { isAdDom: false, adReason: '' };
        }

        function scanDoc(doc) {
            try {
                var videos = doc.querySelectorAll('video');
                for (var i = 0; i < videos.length; i++) {
                    var v = videos[i];
                    var adCtx = detectAdDom(v);
                    var dur = (v.duration && isFinite(v.duration)) ? v.duration : -1;
                    var w = v.videoWidth || v.clientWidth || 0;
                    var h = v.videoHeight || v.clientHeight || 0;
                    var isPreview = !!(v.muted && v.loop && w > 0 && w < 300 && dur > 0 && dur <= 8);
                    var vTitle = v.getAttribute('title') || v.getAttribute('aria-label') || pageTitle;
                    var vInfo = {
                        title: vTitle,
                        poster: v.poster || fallbackPoster,
                        duration: dur,
                        width: w,
                        height: h,
                        isAdDom: adCtx.isAdDom,
                        adReason: adCtx.adReason,
                        isPreview: isPreview
                    };
                    if (v.currentSrc) addCandidate(v.currentSrc, vInfo);
                    if (v.src) addCandidate(v.src, vInfo);
                    var sources = v.querySelectorAll('source');
                    for (var j = 0; j < sources.length; j++) {
                        if (sources[j].src) addCandidate(sources[j].src, vInfo);
                    }
                }
                var metas = doc.querySelectorAll('meta[property^="og:video"], meta[name="twitter:player:stream"]');
                for (var m = 0; m < metas.length; m++) {
                    if (metas[m].content) addCandidate(metas[m].content, { title: pageTitle, poster: fallbackPoster });
                }
                var ldScripts = doc.querySelectorAll('script[type="application/ld+json"]');
                for (var s = 0; s < ldScripts.length; s++) {
                    var txt = ldScripts[s].textContent || '';
                    var urlMatches = txt.match(/https?:\/\/[^\s"'<>]+?\.(mp4|m3u8)(\?[^\s"'<>]*)?/gi);
                    if (urlMatches) {
                        for (var u = 0; u < urlMatches.length; u++) addCandidate(urlMatches[u], null);
                    }
                }
                var htmlText = doc.documentElement ? doc.documentElement.innerHTML : '';
                if (htmlText && htmlText.length < 1500000) {
                    var rawMedia = htmlText.match(/https?:(?:\\\/|\/){2}[^\s"'<>\\]+?\.(mp4|m3u8)(\?[^\s"'<>\\]*)?/gi);
                    if (rawMedia) {
                        for (var r = 0; r < rawMedia.length && r < 25; r++) {
                            addCandidate(rawMedia[r], null);
                        }
                    }
                }
            } catch (e) {}
        }

        scanDoc(document);
        try {
            var iframes = document.querySelectorAll('iframe');
            for (var f = 0; f < iframes.length; f++) {
                try {
                    if (iframes[f].contentDocument) scanDoc(iframes[f].contentDocument);
                } catch (crossOriginErr) {}
            }
        } catch (e) {}

        try {
            if (window.performance && window.performance.getEntriesByType) {
                var entries = window.performance.getEntriesByType('resource');
                for (var k = 0; k < entries.length; k++) {
                    var name = (entries[k].name || '');
                    var lower = name.toLowerCase();
                    if (lower.indexOf('.mp4') !== -1 || lower.indexOf('.m3u8') !== -1 ||
                        lower.indexOf('.m4v') !== -1 || lower.indexOf('.webm') !== -1 ||
                        (lower.indexOf('fbcdn.net') !== -1 && (lower.indexOf('video') !== -1 || lower.indexOf('/v/t') !== -1)) ||
                        (lower.indexOf('cdninstagram.com') !== -1 && lower.indexOf('.mp4') !== -1) ||
                        lower.indexOf('twimg.com/ext_tw_video') !== -1 ||
                        lower.indexOf('tiktokcdn') !== -1) {
                        addCandidate(name, null);
                    }
                }
            }
        } catch (e) {}

        return JSON.stringify(results);
    })();
""".trimIndent()

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    initialUrl: String?,
    taskState: DownloadTaskState,
    scanState: BrowserScanUiState,
    selectedQuality: VideoQuality,
    saveDirectlyToGallery: Boolean,
    onUpdateBrowserUrl: (String?) -> Unit,
    onScanBrowserPage: (
        pageUrl: String,
        pageTitle: String,
        jsCandidatesJson: String?,
        networkUrls: List<String>,
        headers: Map<String, String>,
    ) -> Unit,
    onClearBrowserScan: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenPlayer: (Long) -> Unit,
    onDownloadDetectedStream: (
        stream: BrowserDetectedStream,
        headers: Map<String, String>,
        quality: VideoQuality,
        saveToGallery: Boolean,
        skipEmbeddedAds: Boolean,
    ) -> Unit,
    onShowYoutubeBlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val activeUserAgent = remember(context) { buildCleanMobileUa(context) }

    var currentPageUrl by remember { mutableStateOf(initialUrl) }
    var addressInput by remember { mutableStateOf(initialUrl.orEmpty()) }
    var pageTitle by remember { mutableStateOf("") }
    var pageProgress by remember { mutableIntStateOf(0) }
    var showBookmarks by remember { mutableStateOf(initialUrl.isNullOrBlank()) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    var popupTitle by remember { mutableStateOf("") }
    var customVideoView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    val detectedNetworkUrls = remember { mutableStateListOf<String>() }
    var showDownloadSheet by remember { mutableStateOf(false) }
    var sheetQuality by remember { mutableStateOf(selectedQuality) }
    var sheetSaveToGallery by remember { mutableStateOf(saveDirectlyToGallery) }
    var sheetSkipEmbeddedAds by remember { mutableStateOf(true) }
    var scanFilter by remember { mutableStateOf(BrowserScanFilter.ALL) }
    var lastPageHost by remember { mutableStateOf<String?>(null) }

    val closePopup: () -> Unit = {
        popupWebView?.apply {
            stopLoading()
            destroy()
        }
        popupWebView = null
        popupTitle = ""
        CookieManager.getInstance().flush()
    }

    val buildHeadersForUrl: (String, String) -> Map<String, String> = { targetUrl, pageUrl ->
        val cm = CookieManager.getInstance()
        val targetCookie = cm.getCookie(targetUrl).orEmpty()
        val pageCookie = cm.getCookie(pageUrl).orEmpty()
        val mergedCookie = when {
            targetCookie.isNotBlank() && pageCookie.isNotBlank() && targetCookie != pageCookie ->
                "$targetCookie; $pageCookie"
            targetCookie.isNotBlank() -> targetCookie
            else -> pageCookie
        }
        buildMap {
            put("User-Agent", activeUserAgent)
            if (pageUrl.startsWith("http")) {
                put("Referer", pageUrl)
            }
            if (mergedCookie.isNotBlank()) {
                put("Cookie", mergedCookie)
            }
        }
    }

    val triggerDeepScan: (String) -> Unit = { activePage ->
        val headers = buildHeadersForUrl(activePage, activePage)
        val wv = webViewRef
        if (wv != null) {
            wv.evaluateJavascript(VIDEO_OBSERVER_JS, null)
            wv.evaluateJavascript(DEEP_SCAN_JS) { rawJson ->
                val unquoted = runCatching {
                    val parsed = JSONTokener(rawJson).nextValue()
                    parsed as? String ?: rawJson
                }.getOrDefault(rawJson)
                onScanBrowserPage(
                    activePage,
                    pageTitle,
                    unquoted,
                    detectedNetworkUrls.toList(),
                    headers,
                )
            }
        } else {
            onScanBrowserPage(
                activePage,
                pageTitle,
                null,
                detectedNetworkUrls.toList(),
                headers,
            )
        }
    }

    val addDetectedUrl: (String) -> Unit = { rawUrl ->
        val cleanUrl = rawUrl.trim()
        if (isSniffableVideoUrl(cleanUrl) && !BrowserStreamClassifier.isYouTubeOrBlockedHost(cleanUrl)) {
            if (!detectedNetworkUrls.contains(cleanUrl)) {
                detectedNetworkUrls.add(0, cleanUrl)
                if (detectedNetworkUrls.size > 50) {
                    detectedNetworkUrls.removeAt(detectedNetworkUrls.lastIndex)
                }
            }
        }
    }

    val navigateToInput: (String) -> Unit = { raw ->
        val target = normalizeBrowserInput(raw)
        if (target.isNotEmpty()) {
            focusManager.clearFocus()
            keyboard?.hide()
            showBookmarks = false
            addressInput = target
            currentPageUrl = target
            onUpdateBrowserUrl(target)
            detectedNetworkUrls.clear()
            onClearBrowserScan()
            webViewRef?.loadUrl(target)
        }
    }

    BackHandler(enabled = popupWebView != null || customVideoView != null || (!showBookmarks && canGoBack) || (showBookmarks && !currentPageUrl.isNullOrBlank())) {
        when {
            popupWebView != null -> {
                if (popupWebView?.canGoBack() == true) {
                    popupWebView?.goBack()
                } else {
                    closePopup()
                }
            }
            customVideoView != null -> {
                customViewCallback?.onCustomViewHidden()
                customVideoView = null
                customViewCallback = null
            }
            showBookmarks && !currentPageUrl.isNullOrBlank() -> {
                showBookmarks = false
            }
            canGoBack -> {
                webViewRef?.goBack()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            closePopup()
            customViewCallback?.onCustomViewHidden()
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("ClipVaultBridge")
                destroy()
            }
            webViewRef = null
        }
    }

    if (customVideoView != null) {
        AndroidView(
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    addView(
                        customVideoView,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        return
    }

    Column(modifier = modifier.fillMaxSize().imePadding()) {
        // Browser Toolbar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(
                        onClick = { webViewRef?.goBack() },
                        enabled = !showBookmarks && canGoBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = strings.browserBackDesc,
                        )
                    }

                    IconButton(
                        onClick = { webViewRef?.goForward() },
                        enabled = !showBookmarks && canGoForward,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_forward_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = strings.browserForwardDesc,
                        )
                    }

                    // Address / Search Field
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Language,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (addressInput.isEmpty()) {
                                    Text(
                                        text = strings.browserUrlHint,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BasicTextField(
                                    value = addressInput,
                                    onValueChange = { addressInput = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontFamily = MonoFontFamily,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Go,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onGo = {
                                            keyboard?.hide()
                                            navigateToInput(addressInput)
                                        }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("browser_url_input"),
                                )
                            }
                            if (addressInput.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Outlined.Clear,
                                    contentDescription = strings.clearButton,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable { addressInput = "" },
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = {
                            if (showBookmarks && addressInput.isNotBlank()) {
                                navigateToInput(addressInput)
                            } else {
                                webViewRef?.reload()
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_refresh_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = strings.browserRefreshDesc,
                        )
                    }

                    IconButton(
                        onClick = { showBookmarks = !showBookmarks || currentPageUrl.isNullOrBlank() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_home_button"),
                    ) {
                        Icon(
                            imageVector = if (showBookmarks) Icons.Rounded.Bookmark else Icons.Rounded.Home,
                            contentDescription = strings.browserHomeDesc,
                            tint = if (showBookmarks) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                if (!showBookmarks && pageProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                    )
                }
            }
        }

        // Browser Viewport + Speed Dial + Floating Download Controls
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // Keep WebView mounted once a URL is visited so login & playback state survive bookmark toggles
            AndroidView(
                factory = { ctx ->
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    WebView(ctx).apply {
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setOnTouchListener { v, event ->
                            if (event.action == MotionEvent.ACTION_DOWN) {
                                focusManager.clearFocus()
                                if (!v.hasFocus()) {
                                    v.requestFocus()
                                }
                            }
                            false
                        }

                        configureLoginFriendlySettings(this, activeUserAgent)

                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onVideoDetected(url: String?, title: String?) {
                                    if (url.isNullOrBlank()) return
                                    mainHandler.post {
                                        addDetectedUrl(url)
                                    }
                                }
                            },
                            "ClipVaultBridge",
                        )

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                return handleWebNavigation(view, request)
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                if (!url.isNullOrBlank()) {
                                    val newHost = runCatching { URI(url).host }.getOrNull()
                                    if (url != currentPageUrl && newHost != lastPageHost) {
                                        detectedNetworkUrls.clear()
                                        onClearBrowserScan()
                                    }
                                    lastPageHost = newHost
                                    currentPageUrl = url
                                    addressInput = url
                                    onUpdateBrowserUrl(url)
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                            }

                            override fun onPageCommitVisible(view: WebView?, url: String?) {
                                super.onPageCommitVisible(view, url)
                                CookieManager.getInstance().flush()
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                if (!url.isNullOrBlank()) {
                                    currentPageUrl = url
                                    addressInput = url
                                    onUpdateBrowserUrl(url)
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                                CookieManager.getInstance().flush()
                                view?.evaluateJavascript(VIDEO_OBSERVER_JS, null)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                                CookieManager.getInstance().flush()
                                view?.evaluateJavascript(VIDEO_OBSERVER_JS, null)
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString().orEmpty()
                                if (isSniffableVideoUrl(reqUrl) && !BrowserStreamClassifier.isYouTubeOrBlockedHost(reqUrl)) {
                                    mainHandler.post {
                                        addDetectedUrl(reqUrl)
                                    }
                                }
                                return null
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                pageProgress = newProgress
                            }

                            override fun onReceivedTitle(view: WebView?, title: String?) {
                                if (!title.isNullOrBlank()) {
                                    pageTitle = title
                                }
                            }

                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?,
                            ): Boolean {
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                val popup = WebView(ctx).apply {
                                    val cm = CookieManager.getInstance()
                                    cm.setAcceptCookie(true)
                                    cm.setAcceptThirdPartyCookies(this, true)
                                    isFocusable = true
                                    isFocusableInTouchMode = true
                                    configureLoginFriendlySettings(this, activeUserAgent)
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            v: WebView?,
                                            req: WebResourceRequest?,
                                        ): Boolean = handleWebNavigation(v, req)

                                        override fun onPageFinished(v: WebView?, url: String?) {
                                            super.onPageFinished(v, url)
                                            CookieManager.getInstance().flush()
                                        }
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onReceivedTitle(v: WebView?, title: String?) {
                                            if (!title.isNullOrBlank()) popupTitle = title
                                        }

                                        override fun onCloseWindow(window: WebView?) {
                                            mainHandler.post { closePopup() }
                                        }
                                    }
                                }
                                popupTitle = ""
                                popupWebView = popup
                                transport.webView = popup
                                resultMsg.sendToTarget()
                                return true
                            }

                            override fun onCloseWindow(window: WebView?) {
                                mainHandler.post { closePopup() }
                            }

                            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                                customVideoView = view
                                customViewCallback = callback
                            }

                            override fun onHideCustomView() {
                                customVideoView = null
                                customViewCallback = null
                            }
                        }

                        webViewRef = this
                        if (!initialUrl.isNullOrBlank()) {
                            loadUrl(initialUrl)
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Speed-dial Bookmarks overlay when home/no page active
            if (showBookmarks || currentPageUrl.isNullOrBlank()) {
                BrowserBookmarksOverlay(
                    onOpenSite = { url -> navigateToInput(url) },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Floating Download Status Pill (bottom-start) while browsing
            val showInlineProgress = taskState is DownloadTaskState.Downloading ||
                taskState is DownloadTaskState.Paused ||
                taskState is DownloadTaskState.ExtractingAudio ||
                taskState is DownloadTaskState.SavingToGallery ||
                taskState is DownloadTaskState.Completed

            androidx.compose.animation.AnimatedVisibility(
                visible = showInlineProgress,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, end = 14.dp, bottom = if (!showBookmarks && !currentPageUrl.isNullOrBlank()) 82.dp else 16.dp),
            ) {
                BrowserInlineTaskBanner(
                    taskState = taskState,
                    onPause = onPauseDownload,
                    onResume = onResumeDownload,
                    onCancel = onCancelDownload,
                    onPlay = { videoId -> onOpenPlayer(videoId) },
                )
            }

            // Floating Video Scan Button on the corner whenever browsing a webpage
            if (!showBookmarks && !currentPageUrl.isNullOrBlank()) {
                val activePage = currentPageUrl.orEmpty()
                val scannedForThisPage = scanState.scannedPageUrl == activePage && scanState.hasScannedOnce
                val badgeCount = if (scannedForThisPage) scanState.streams.size else detectedNetworkUrls.size
                val hasDetected = badgeCount > 0

                ExtendedFloatingActionButton(
                    onClick = {
                        if (BrowserStreamClassifier.isYouTubeOrBlockedHost(activePage)) {
                            onShowYoutubeBlocked()
                        } else {
                            sheetQuality = selectedQuality
                            sheetSaveToGallery = saveDirectlyToGallery
                            scanFilter = BrowserScanFilter.ALL
                            showDownloadSheet = true
                            triggerDeepScan(activePage)
                        }
                    },
                    containerColor = if (hasDetected) EmeraldSuccess else MaterialTheme.colorScheme.primary,
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .testTag("browser_download_fab"),
                    icon = {
                        BadgedBox(
                            badge = {
                                if (hasDetected) {
                                    Badge(
                                        containerColor = Color.White,
                                        contentColor = EmeraldSuccess,
                                    ) {
                                        Text("$badgeCount")
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                            )
                        }
                    },
                    text = {
                        Text(
                            text = if (hasDetected) {
                                strings.browserScanFoundCount.format(badgeCount)
                            } else {
                                strings.browserScanFab
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                )
            }
        }
    }

    if (showDownloadSheet) {
        val activePageUrl = currentPageUrl.orEmpty()
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isDark = isSystemInDarkTheme()

        val allStreams = scanState.streams
        val mainStreamsCount = allStreams.count { it.category != StreamCategory.AD_VIDEO }
        val adStreamsCount = allStreams.count { it.category == StreamCategory.AD_VIDEO }
        val visibleStreams = when (scanFilter) {
            BrowserScanFilter.ALL -> allStreams
            BrowserScanFilter.MAIN_ONLY -> allStreams.filter { it.category != StreamCategory.AD_VIDEO }
            BrowserScanFilter.ADS_ONLY -> allStreams.filter { it.category == StreamCategory.AD_VIDEO }
        }
        val hasAnyHlsOrEmbeddedAds = allStreams.any {
            it.format == StreamFormat.HLS_M3U8 || it.hasEmbeddedAds
        }

        ModalBottomSheet(
            onDismissRequest = { showDownloadSheet = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header + Re-Scan button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.browserSheetTitle,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (pageTitle.isNotBlank()) {
                            Text(
                                text = pageTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = { triggerDeepScan(activePageUrl) },
                        enabled = !scanState.isScanning && activePageUrl.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_rescan_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(strings.browserRescanBtn)
                    }
                }

                if (scanState.isScanning) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                        Text(
                            text = strings.browserScanningTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // Filter Chips: All / Main Video (No Ads) / Ad Videos
                if (allStreams.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = scanFilter == BrowserScanFilter.ALL,
                            onClick = { scanFilter = BrowserScanFilter.ALL },
                            label = { Text(strings.browserFilterAll.format(allStreams.size)) },
                        )
                        FilterChip(
                            selected = scanFilter == BrowserScanFilter.MAIN_ONLY,
                            onClick = { scanFilter = BrowserScanFilter.MAIN_ONLY },
                            label = { Text(strings.browserFilterMain.format(mainStreamsCount)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                        FilterChip(
                            selected = scanFilter == BrowserScanFilter.ADS_ONLY,
                            onClick = { scanFilter = BrowserScanFilter.ADS_ONLY },
                            label = { Text(strings.browserFilterAds.format(adStreamsCount)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Campaign,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                }

                // Format selector: Video (MP4) vs Audio Only (M4A)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = sheetQuality != VideoQuality.AUDIO,
                        onClick = { sheetQuality = VideoQuality.HD },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) {
                        Text(strings.browserVideoMp4Option, maxLines = 1)
                    }
                    SegmentedButton(
                        selected = sheetQuality == VideoQuality.AUDIO,
                        onClick = { sheetQuality = VideoQuality.AUDIO },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) {
                        Text(strings.browserAudioM4aOption, maxLines = 1)
                    }
                }

                // Save directly to Gallery/Music toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { sheetSaveToGallery = !sheetSaveToGallery },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (sheetQuality == VideoQuality.AUDIO) {
                                Icons.Rounded.MusicNote
                            } else {
                                Icons.Outlined.Collections
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                        Text(
                            text = if (sheetQuality == VideoQuality.AUDIO) {
                                strings.saveAudioDirectly
                            } else {
                                strings.saveDirectlyToGallery
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Switch(
                        checked = sheetSaveToGallery,
                        onCheckedChange = { sheetSaveToGallery = it },
                    )
                }

                // Ad-segment stripping toggle for HLS streams with SSAI ads
                if (hasAnyHlsOrEmbeddedAds) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { sheetSkipEmbeddedAds = !sheetSkipEmbeddedAds },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = strings.browserSkipEmbeddedAdsLabel,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = strings.browserSkipEmbeddedAdsDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = sheetSkipEmbeddedAds,
                            onCheckedChange = { sheetSkipEmbeddedAds = it },
                        )
                    }
                }

                if (visibleStreams.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (visibleStreams.size > 2) 280.dp else 180.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(visibleStreams) { idx, stream ->
                            val isAd = stream.category == StreamCategory.AD_VIDEO
                            val badgeContainer = when (stream.category) {
                                StreamCategory.MAIN_VIDEO -> if (isDark) EmeraldContainerDark else EmeraldContainerLight
                                StreamCategory.AD_VIDEO -> AmberContainerLight
                                StreamCategory.PREVIEW_OR_CLIP -> MaterialTheme.colorScheme.secondaryContainer
                            }
                            val badgeContent = when (stream.category) {
                                StreamCategory.MAIN_VIDEO -> EmeraldSuccess
                                StreamCategory.AD_VIDEO -> AmberWarning
                                StreamCategory.PREVIEW_OR_CLIP -> MaterialTheme.colorScheme.onSecondaryContainer
                            }
                            val categoryText = when (stream.category) {
                                StreamCategory.MAIN_VIDEO -> strings.browserBadgeMainVideo
                                StreamCategory.AD_VIDEO -> strings.browserBadgeAdVideo
                                StreamCategory.PREVIEW_OR_CLIP -> strings.browserBadgePreview
                            }

                            val metaParts = buildList {
                                add(stream.label)
                                stream.resolution?.let { add(it) }
                                stream.durationSec?.takeIf { it > 0 }?.let { sec ->
                                    add(FormatUtils.formatDuration(sec * 1000L))
                                }
                                stream.sizeBytes?.takeIf { it > 0L }?.let { bytes ->
                                    add(FormatUtils.formatFileSize(bytes))
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isAd) AmberWarning.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    // Thumbnail or category icon box
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = badgeContainer,
                                        modifier = Modifier.size(54.dp),
                                    ) {
                                        if (!stream.thumbnailUrl.isNullOrBlank()) {
                                            AsyncImage(
                                                model = stream.thumbnailUrl,
                                                contentDescription = stream.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = when {
                                                        isAd -> Icons.Rounded.Campaign
                                                        sheetQuality == VideoQuality.AUDIO -> Icons.Rounded.MusicNote
                                                        else -> Icons.Rounded.Movie
                                                    },
                                                    contentDescription = null,
                                                    tint = badgeContent,
                                                )
                                            }
                                        }
                                    }

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = badgeContainer,
                                            ) {
                                                Text(
                                                    text = categoryText,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = badgeContent,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                            if (!isAd && stream.format == StreamFormat.HLS_M3U8 && sheetSkipEmbeddedAds) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = MaterialTheme.colorScheme.primaryContainer,
                                                ) {
                                                    Text(
                                                        text = strings.browserBadgeAdFreeHls,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }

                                        Text(
                                            text = stream.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = metaParts.joinToString(" • ") + (stream.adReason?.let { " • $it" } ?: ""),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    Button(
                                        onClick = {
                                            val headers = buildHeadersForUrl(stream.url, activePageUrl)
                                            val effectiveSkipAds = if (isAd) false else sheetSkipEmbeddedAds
                                            showDownloadSheet = false
                                            onDownloadDetectedStream(
                                                stream,
                                                headers,
                                                sheetQuality,
                                                sheetSaveToGallery,
                                                effectiveSkipAds,
                                            )
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("browser_stream_download_$idx"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (!scanState.isScanning) {
                    Text(
                        text = strings.browserNoScanResults,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    val activePopup = popupWebView
    if (activePopup != null) {
        Dialog(
            onDismissRequest = closePopup,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
                    .imePadding(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = popupTitle.ifBlank { strings.navBrowser },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = closePopup,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = strings.cancelDownloadButton,
                            )
                        }
                    }
                    AndroidView(
                        factory = { activePopup },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserBookmarksOverlay(
    onOpenSite: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val cols = if (maxWidth >= 600.dp) 3 else 2
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = strings.browserBookmarksTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = strings.browserBookmarksSubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(DEFAULT_BOOKMARKS) { site ->
                        Card(
                            onClick = { onOpenSite(site.url) },
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                            modifier = Modifier.testTag("bookmark_${site.title.lowercase()}"),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = site.accentColor.copy(alpha = 0.14f),
                                    modifier = Modifier.size(42.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Public,
                                            contentDescription = null,
                                            tint = site.accentColor,
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = site.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = site.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserInlineTaskBanner(
    taskState: DownloadTaskState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onPlay: (Long) -> Unit,
) {
    val strings = LocalAppStrings.current
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        when (taskState) {
            is DownloadTaskState.Downloading -> {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "${strings.downloadingLabel} ${if (taskState.progress >= 0f) "${(taskState.progress * 100).toInt()}%" else FormatUtils.formatFileSize(taskState.downloadedBytes)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (taskState.progress >= 0f) {
                            LinearProgressIndicator(
                                progress = { taskState.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                            )
                        }
                    }
                    IconButton(onClick = onPause, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Rounded.Pause, contentDescription = strings.pauseDownloadButton)
                    }
                    IconButton(onClick = onCancel, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Rounded.Close, contentDescription = strings.cancelDownloadButton)
                    }
                }
            }
            is DownloadTaskState.Paused -> {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.downloadPausedLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                        Text(
                            text = taskState.info.title,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onResume, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = strings.resumeDownloadButton)
                    }
                    IconButton(onClick = onCancel, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Rounded.Close, contentDescription = strings.cancelDownloadButton)
                    }
                }
            }
            is DownloadTaskState.ExtractingAudio -> {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(strings.extractingAudioLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
            is DownloadTaskState.SavingToGallery -> {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(strings.savingToGalleryLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
            is DownloadTaskState.Completed -> {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = EmeraldSuccess)
                    Text(
                        text = taskState.title,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { onPlay(taskState.videoId) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(if (taskState.isAudioOnly) strings.playAudioButton else strings.playNowButton)
                    }
                }
            }
            else -> Unit
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun configureLoginFriendlySettings(webView: WebView, userAgent: String) {
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        javaScriptCanOpenWindowsAutomatically = true
        setSupportMultipleWindows(true)
        mediaPlaybackRequiresUserGesture = false
        builtInZoomControls = true
        displayZoomControls = false
        useWideViewPort = true
        loadWithOverviewMode = true
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        userAgentString = userAgent
    }
}

private fun handleWebNavigation(view: WebView?, request: WebResourceRequest?): Boolean {
    val targetUrl = request?.url?.toString().orEmpty()
    if (targetUrl.isBlank()) return false
    return when {
        targetUrl.startsWith("https://", ignoreCase = true) ||
            targetUrl.startsWith("about:", ignoreCase = true) ||
            targetUrl.startsWith("javascript:", ignoreCase = true) ||
            targetUrl.startsWith("blob:", ignoreCase = true) ||
            targetUrl.startsWith("data:", ignoreCase = true) -> false
        targetUrl.startsWith("http://", ignoreCase = true) -> {
            if (request?.isForMainFrame == true && request.method.equals("GET", ignoreCase = true)) {
                view?.loadUrl(targetUrl.replaceFirst("http://", "https://", ignoreCase = true))
                true
            } else {
                false
            }
        }
        targetUrl.startsWith("intent://", ignoreCase = true) -> {
            val fallbackMatch = Regex("""S\.browser_fallback_url=([^;]+)""").find(targetUrl)
            val fallbackUrl = fallbackMatch?.groupValues?.getOrNull(1)?.let { encoded ->
                runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
            }
            if (!fallbackUrl.isNullOrBlank() &&
                (fallbackUrl.startsWith("https://", ignoreCase = true) ||
                    fallbackUrl.startsWith("http://", ignoreCase = true))
            ) {
                view?.loadUrl(
                    if (fallbackUrl.startsWith("http://", ignoreCase = true)) {
                        fallbackUrl.replaceFirst("http://", "https://", ignoreCase = true)
                    } else {
                        fallbackUrl
                    }
                )
            }
            true
        }
        else -> true
    }
}

private fun normalizeBrowserInput(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        trimmed.startsWith("http://", ignoreCase = true) ->
            trimmed.replaceFirst("http://", "https://", ignoreCase = true)
        trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
        else -> "https://www.google.com/search?q=${URLEncoder.encode(trimmed, "UTF-8")}"
    }
}

private fun isSniffableVideoUrl(rawUrl: String): Boolean {
    if (!rawUrl.startsWith("https://") && !rawUrl.startsWith("http://")) return false
    val lower = rawUrl.lowercase()
    if (lower.contains("bytestart=") || lower.contains("byteend=")) return false
    if (lower.endsWith(".mpd")) return false
    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
        lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".css") ||
        lower.endsWith(".js") || lower.endsWith(".svg") || lower.endsWith(".woff2")
    ) {
        return false
    }
    val path = runCatching { URI(lower).path }.getOrDefault(lower)
    if (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") ||
        path.endsWith(".webm") || path.endsWith(".m3u8")
    ) {
        return true
    }
    return lower.contains(".mp4?") ||
        lower.contains(".m3u8?") ||
        lower.contains("format=m3u8") ||
        lower.contains("format=mp4") ||
        (lower.contains("fbcdn.net") && (lower.contains("video") || lower.contains("/v/t"))) ||
        (lower.contains("cdninstagram.com") && lower.contains(".mp4")) ||
        (lower.contains("twimg.com") && (lower.contains("ext_tw_video") || lower.contains("amplify_video"))) ||
        (lower.contains("pinimg.com") && lower.contains("/videos/")) ||
        (lower.contains("tiktokcdn") && (lower.contains("video") || lower.contains("mime_type=video"))) ||
        (lower.contains("video") && lower.contains("mime_type=video_mp4"))
}
