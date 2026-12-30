package com.slukhayka.audiobooks.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import androidx.core.net.toUri
import android.net.http.SslError
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.data.privacy.WebViewSessionPrivacy
import com.slukhayka.audiobooks.data.privacy.BrowserDnsProxy
import com.slukhayka.audiobooks.data.privacy.BrowserIdentity
import com.slukhayka.audiobooks.data.privacy.WebViewRouteApplyOutcome
import com.slukhayka.audiobooks.data.privacy.awaitWebViewRouteApplied
import com.slukhayka.audiobooks.data.source.BrowserRecoveryProfiles
import com.slukhayka.audiobooks.data.source.SourceBrowserPolicy
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.theme.*

/**
 * A failed top-level document always gets the app's recovery UI. WebView's
 * error-code mapping varies by provider (notably for proxy failures), so a
 * code allowlist would leak Chromium's raw ERR_* page for valid failures.
 */
@Suppress("UNUSED_PARAMETER")
internal fun shouldReplaceWebViewErrorPage(
    isForMainFrame: Boolean,
    errorCode: Int
): Boolean = isForMainFrame

/** What the listener may see while a browser-backed playback recovery runs. */
internal enum class BrowserRecoverySurface {
    HIDDEN,
    CLOUDFLARE_ONLY,
    FULL_BROWSER
}

/**
 * Automatic recovery stays behind the player. The browser surface is exposed
 * only for a Cloudflare step that cannot be completed without the listener.
 * Explicit “open on site” actions keep the ordinary browser.
 */
internal fun browserRecoverySurface(
    automaticRecovery: Boolean,
    cloudflareChallenge: Boolean
): BrowserRecoverySurface = when {
    !automaticRecovery -> BrowserRecoverySurface.FULL_BROWSER
    cloudflareChallenge -> BrowserRecoverySurface.CLOUDFLARE_ONLY
    else -> BrowserRecoverySurface.HIDDEN
}

internal fun browserHandlesBack(surface: BrowserRecoverySurface, hasHistory: Boolean, playerOpen: Boolean): Boolean =
    surface == BrowserRecoverySurface.FULL_BROWSER && hasHistory && !playerOpen

/** Conservative Cloudflare challenge recognition from WebView-owned signals. */
internal fun isCloudflareChallenge(
    url: String?,
    title: String?,
    hasDomMarker: Boolean
): Boolean {
    if (hasDomMarker) return true
    if (url.orEmpty().contains("/cdn-cgi/challenge", ignoreCase = true)) return true
    val normalizedTitle = title.orEmpty().trim().lowercase()
    return normalizedTitle == "just a moment..." ||
        normalizedTitle == "just a moment" ||
        normalizedTitle.contains("security verification")
}

/**
 * Spec-13 T3 — the browser surface for a WebView-pattern source (sluhay.com
 * first; sluhayknigi joins later). A fullscreen pushed destination (#73
 * decisions: NOT a tab, NOT a bottom sheet). The user passes the Cloudflare
 * challenge in-session, browses and searches with the site's own UI; the
 * «Додати до медіатеки» action captures the current page's DOM and imports
 * it through the adapter (metadata + inline playlist, per-source Referer).
 *
 * Security contract (SEC-003 / SEC-011): NO `addJavascriptInterface` — page
 * data crosses through `evaluateJavascript` with an origin check against the
 * source's own domain; only http(s) navigation is allowed; mixed content,
 * file/content access and third-party cookies stay disabled.
 *
 * Spec-38 T3 (#255) — sessions live under the same privacy route as the
 * transport ([WebViewSessionPrivacy]): navigation goes through the official
 * webkit proxy controller when a route is installed (a route WebView cannot
 * carry refuses honestly instead of silently going direct); third-party
 * cookies are rejected; geolocation is hard-off with prompt-deny; the
 * sensor/geolocation JS-API surface is removed by a document-start lockdown
 * script; WebView's persistent first-party jar is left intact across source
 * entries and app restarts. CookieManager applies host/origin isolation, so
 * this screen never copies a Source cookie to another source or serializes it
 * into app preferences. No configured route = exactly the pre-spec behaviour
 * («прямо», system defaults).
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebSourceBrowserScreen(
    viewModel: MainViewModel,
    sourceId: String,
    homeUrl: String,
    displayName: String,
    recoveryBookId: String? = null,
    recoveryChapterIndex: Int? = null,
    recoveryPositionMs: Long = 0L,
    automaticRecovery: Boolean = false,
    cloudflareChallenge: Boolean = false,
    onCloudflareChallengeChanged: (Boolean) -> Unit = {},
    onAutomaticRecoveryFailed: () -> Unit = {},
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val sessionPrefs = remember {
        context.getSharedPreferences("source_browser_session", Context.MODE_PRIVATE)
    }
    val recoveryProfile = remember(sourceId) { BrowserRecoveryProfiles.forSource(sourceId) }
    val entryNotice = recoveryProfile.entryNotice
    var showMethodNotice by remember(sourceId) {
        mutableStateOf(
            entryNotice != null &&
                !sessionPrefs.getBoolean("method_notice_seen_$sourceId", false)
        )
    }
    LaunchedEffect(sourceId) {
        if (entryNotice != null) {
            sessionPrefs.edit().putBoolean("method_notice_seen_$sourceId", true).apply()
        }
    }
    var urlInput by remember { mutableStateOf(homeUrl) }
    var currentWebUrl by remember { mutableStateOf(homeUrl) }
    var isLoading by remember { mutableStateOf(false) }
    var hasWebError by remember { mutableStateOf(false) }
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var importResult by remember { mutableStateOf("") }
    // #1774 — the status tone is explicit state, not a locale-dependent
    // `startsWith` probe on Ukrainian text.
    var importResultIsError by remember { mutableStateOf(false) }
    // #528 — the listener-opened category: the path of the category being
    // browsed and the honest result of the last «add to Огляд» action.
    var categoryPath by remember(sourceId) { mutableStateOf<String?>(null) }
    var categoryResult by remember(sourceId) { mutableStateOf("") }
    var categoryResultIsError by remember(sourceId) { mutableStateOf(false) }
    val nextCategoryCursor by viewModel.categoryNextCursor.collectAsState()
    var structureMismatch by remember { mutableStateOf<com.slukhayka.audiobooks.data.imports.BrowserRecoveryCoordinator.Outcome.StructureMismatch?>(null) }
    var repairHtml by remember { mutableStateOf("") }
    var repairUrl by remember { mutableStateOf("") }
    var repairAudioUrls by remember { mutableStateOf(emptyList<String>()) }
    var showRepairConfirmation by remember { mutableStateOf(false) }
    var showClearSessionConfirmation by remember(sourceId) { mutableStateOf(false) }
    // #478 — first-signal auto-import: attempted once per page (reset in
    // onPageStarted). The manual «Додати до медіатеки» button stays as the
    // fallback; an honest failure keeps the browser open.
    var autoAttemptedPageUrl by remember { mutableStateOf<String?>(null) }
    var pagePlaylistRefUrl by remember { mutableStateOf<String?>(null) }
    val actionLabels = webSourceBrowserActionLabels(
        context = context,
        sourceName = displayName,
        currentAddress = currentWebUrl,
        enteredAddress = urlInput
    )
    // #1774 — status texts are resolved here, once, so the callbacks below
    // (WebViewClient, capture lambdas) can assign a localized message without
    // reaching for composition-only APIs.
    val notSourceCategoryMessage =
        stringResource(R.string.browser_not_source_category, displayName)
    val notSourceImportMessage =
        stringResource(R.string.browser_not_source_import, displayName)
    val blockedNavigationMessage =
        stringResource(R.string.browser_navigation_blocked, displayName)
    val categoryAddingMessage = stringResource(R.string.browser_category_adding)
    val categoryNextPageMessage = stringResource(R.string.browser_category_next_page)
    val pageUnreadableMessage = stringResource(R.string.browser_page_unreadable)
    val importUpdatedMessage = stringResource(R.string.browser_import_updated)
    val importAddedMessage = stringResource(R.string.browser_import_added)
    val audioNotFoundMessage = stringResource(R.string.browser_import_audio_not_found)
    val repairSuccessMessage = stringResource(R.string.browser_repair_success)
    val repairErrorMessage = stringResource(R.string.browser_repair_error)

    // Spec-38 T3 (#255): the WebView session rides the SAME resolved route as
    // the transport (WebViewSessionPrivacy reads TransportPrivacy). Resolved
    // once per screen entry; a routed session on a WebView without proxy
    // override support (or under the relay route) refuses below instead of
    // silently navigating direct.
    val proxyOverrideSupported = runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
    }.getOrDefault(false)
    val sessionRoute = remember(proxyOverrideSupported) {
        WebViewSessionPrivacy.resolve(proxyOverrideSupported = proxyOverrideSupported)
    }
    val externalBrowserAllowed =
        (sessionRoute as? WebViewSessionPrivacy.RouteResolution.Ok)?.route ==
            WebViewSessionPrivacy.SessionRoute.SystemDefault
    val lockdownScript = remember { WebViewSessionPrivacy.lockdownScript() }
    var routeInstallAttempt by remember(sessionRoute) { mutableIntStateOf(0) }
    var routeApplyOutcome by remember(sessionRoute) {
        mutableStateOf<WebViewRouteApplyOutcome?>(null)
    }
    var browserDnsProxy by remember { mutableStateOf<BrowserDnsProxy?>(null) }

    // Install / clear the webkit proxy override to match the transport's exit.
    // No addDirect() fallback rule exists in the config: a chosen proxy that
    // cannot connect fails navigation honestly, like the shared fetcher.
    LaunchedEffect(sessionRoute, routeInstallAttempt) {
        val resolution = sessionRoute as? WebViewSessionPrivacy.RouteResolution.Ok
            ?: return@LaunchedEffect
        if (!proxyOverrideSupported) {
            // Without a proxy override WebView cannot use the app resolver.
            routeApplyOutcome = WebViewRouteApplyOutcome.Failed()
            return@LaunchedEffect
        }
        routeApplyOutcome = null
        routeApplyOutcome = try {
            val controller = ProxyController.getInstance()
            val executor = java.util.concurrent.Executor { it.run() }
            browserDnsProxy?.close()
            browserDnsProxy = null
            val effectiveRoute = if (resolution.route == WebViewSessionPrivacy.SessionRoute.SystemDefault) {
                val proxy = BrowserDnsProxy()
                browserDnsProxy = proxy
                WebViewSessionPrivacy.SessionRoute.Routed(proxy.proxyRule)
            } else resolution.route
            awaitWebViewRouteApplied(
                route = effectiveRoute,
                timeoutMs = 5_000,
                clearOverride = { onComplete ->
                    controller.clearProxyOverride(executor, onComplete)
                },
                setOverride = { proxyRule, onComplete ->
                    controller.setProxyOverride(
                        ProxyConfig.Builder().addProxyRule(proxyRule).build(),
                        executor,
                        onComplete
                    )
                }
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w("WebSource", "WebView privacy-route override failed", failure)
            WebViewRouteApplyOutcome.Failed(failure)
        }
    }

    // Spec-13 T3: intercepted audio URLs of the session, in order. The adapter
    // reads chapters from the inline playlist in the page HTML, so this is a
    // secondary signal (#478: together with the DOM playlist probe it auto-
    // starts the import once per page — the manual button stays as fallback)
    // — the request-log parser collapses Range repeats.
    var lastCapturedAudioCount by remember { mutableStateOf(0) }
    val capturedAudioUrls = remember {
        java.util.Collections.synchronizedList(mutableListOf<String>())
    }
    val recoverySurface = browserRecoverySurface(automaticRecovery, cloudflareChallenge)
    val playerOpen by viewModel.showFullPlayer.collectAsState()
    androidx.activity.compose.BackHandler(
        enabled = browserHandlesBack(recoverySurface, canGoBack && webViewInstance != null, playerOpen)
    ) {
        val browser = webViewInstance
        if (browser != null && browser.canGoBack()) browser.goBack() else onClose()
    }

    // Cloudflare widgets can appear after the top-level page has finished.
    // Keep observing while automatic recovery owns the WebView so the only
    // human-required step is revealed promptly and then hidden again.
    LaunchedEffect(automaticRecovery, webViewInstance) {
        if (!automaticRecovery) return@LaunchedEffect
        while (true) {
            val instance = webViewInstance
            instance?.evaluateJavascript(CLOUDFLARE_CHALLENGE_PROBE_JS) { raw ->
                val hasDomMarker = raw?.trim()?.trim('"') == "1"
                onCloudflareChallengeChanged(
                    isCloudflareChallenge(
                        url = instance.url,
                        title = instance.title,
                        hasDomMarker = hasDomMarker
                    )
                )
            }
            kotlinx.coroutines.delay(CLOUDFLARE_OBSERVE_INTERVAL_MS)
        }
    }

    // Hidden recovery is a bounded attempt. A challenge suspends this clock;
    // after the listener passes it, the app gets one fresh bounded window.
    LaunchedEffect(recoverySurface) {
        if (recoverySurface != BrowserRecoverySurface.HIDDEN) return@LaunchedEffect
        kotlinx.coroutines.delay(HIDDEN_RECOVERY_TIMEOUT_MS)
        onAutomaticRecoveryFailed()
    }

    // A selected Tor/proxy route is never bypassed. If WebView cannot carry
    // it, automatic recovery returns to honest Player actions immediately.
    LaunchedEffect(automaticRecovery, sessionRoute, routeApplyOutcome) {
        if (!automaticRecovery) return@LaunchedEffect
        if (sessionRoute is WebViewSessionPrivacy.RouteResolution.Refused ||
            routeApplyOutcome is WebViewRouteApplyOutcome.Failed
        ) {
            onAutomaticRecoveryFailed()
        }
    }

    // Spec-42 #427 — source-scoped boundary: the user cannot leave the
    // source's allowlist, whether via link, address field or programmatic
    // loadUrl. This message surfaces a blocked external navigation.
    var blockedNavMessage by remember { mutableStateOf("") }

    /**
     * Spec-42 #427 — central allowlist gate used for every navigation entry
     * point: in-page links (`shouldOverrideUrlLoading`), the address field's
     * Go action and programmatic `loadUrl`. Only `http`/`https` with a host in
     * [SourceBrowserPolicy] for [sourceId] is allowed; everything else is
     * blocked and honestly surfaced — the browser never silently leaves the
     * source.
     */
    fun isNavigationAllowed(url: String): Boolean {
        if (!SourceBrowserPolicy.isUrlAllowed(url, sourceId)) {
            Log.w("WebSource", "Blocked navigation outside allowlist for $sourceId: $url")
            return false
        }
        return true
    }

    /**
     * #528 — the listener opened a category page: offer it to «Огляд» as a
     * collective block. ONE action fetches exactly this page (the adapter
     * validates the path, so a foreign or promo page costs no request); when
     * the SAME category is already being browsed, the action continues with
     * the cursor the previous page returned. Another install then shows the
     * block without repeating the category request.
     */
    fun addCurrentCategoryToFeed() {
        val home = com.slukhayka.audiobooks.data.source.SourceRegistry
            .facts(sourceId)?.homeUrl.orEmpty().trimEnd('/')
        val pageUrl = currentWebUrl
        if (home.isEmpty() || !pageUrl.startsWith(home)) {
            categoryResult = notSourceCategoryMessage
            categoryResultIsError = true
            return
        }
        val path = pageUrl.removePrefix(home)
        val continuation = categoryPath?.takeIf { it == path }?.let { nextCategoryCursor }
        categoryPath = path
        categoryResultIsError = false
        categoryResult = if (continuation != null) {
            categoryNextPageMessage
        } else {
            categoryAddingMessage
        }
        viewModel.openSourceCategory(sourceId, path, continuation)
    }

    /**
     * Captures the current page's DOM via evaluateJavascript (no JS bridge —
     * SEC-003) and imports it. The origin check keeps the import scoped to the
     * source's own domain: a cross-origin page inside the WebView (a redirect
     * to a third-party login, an embedded player host) must never become a
     * library card of this source. #430 — the whole flow is one operation:
     * capture → parse → identity guard → Track update → Player verdict → UI
     * outcome. `http(s)` prefix alone is never success.
     */
    fun importCurrentPage() {
        val instance = webViewInstance ?: return
        val pageUrl = currentWebUrl
        // Import remains scoped to the source's own allowlist (same gate as
        // navigation): an off-source page can never become a card of this
        // source.
        if (!SourceBrowserPolicy.isUrlAllowed(pageUrl, sourceId)) {
            importResult = notSourceImportMessage
            importResultIsError = true
            return
        }
        // Snapshot the ordered audio candidates observed so far (deduplicated).
        val audioCandidates = synchronized(capturedAudioUrls) { capturedAudioUrls.toList() }
        isImporting = true
        importResult = ""
        importResultIsError = false
        structureMismatch = null
        blockedNavMessage = ""
        // ADR-0036 (spec-48 T1) — the capture JS is assembled from the source
        // profile: the manifest hunt and the obfuscation transform run only
        // when the profile declares [BrowserRecoveryProfile.manifestProbe].
        // For 4read the assembled script is identical to the previous literal.
        val manifestSignal = recoveryProfile.manifestSignal
        val manifestPlaceholder = recoveryProfile.manifestPlaceholder
        val manifestReplacement = recoveryProfile.manifestPlaceholderReplacement.orEmpty()
        val captureJs = if (recoveryProfile.manifestProbe) {
            """(function(){
                const html = document.documentElement.outerHTML;
                const urls = [...html.matchAll(/file\s*:\s*["']([^"']*(?:$manifestSignal)(?:\?[^"']*)?)["']/gi)].map(m => m[1]);
                const manifests = [...new Set(urls)].map(url => {
                    try {
                        const targetUrl = url.replace(/$manifestPlaceholder/g, '$manifestReplacement');
                        const fullUrl = targetUrl.startsWith('http') ? targetUrl : (targetUrl.startsWith('/') ? window.location.origin + targetUrl : window.location.origin + '/' + targetUrl);
                        const request = new XMLHttpRequest();
                        request.open('GET', fullUrl, false);
                        request.withCredentials = true;
                        request.send(null);
                        if (request.status !== 200) return '';
                        const body = request.responseText;
                        return '<i data-slukhayka-playlist="' + btoa(unescape(encodeURIComponent(body))) + '"></i>';
                    } catch (_) { return ''; }
                });
                const inlineJsons = [...html.matchAll(/file\s*:\s*["'](\[\s*\{.*?\}\s*\])["']/gis)].map(m => {
                    try {
                        return '<i data-slukhayka-playlist="' + btoa(unescape(encodeURIComponent(m[1]))) + '"></i>';
                    } catch (_) { return ''; }
                });
                return html + manifests.join('') + inlineJsons.join('');
            })()"""
        } else {
            """(function(){
                const html = document.documentElement.outerHTML;
                const inlineJsons = [...html.matchAll(/file\s*:\s*["'](\[\s*\{.*?\}\s*\])["']/gis)].map(m => {
                    try {
                        return '<i data-slukhayka-playlist="' + btoa(unescape(encodeURIComponent(m[1]))) + '"></i>';
                    } catch (_) { return ''; }
                });
                return html + inlineJsons.join('');
            })()"""
        }
        instance.evaluateJavascript(captureJs) { raw ->
            val decoded = raw?.trim()?.let { r ->
                val inner = if (r.startsWith("\"") && r.endsWith("\"")) {
                    r.substring(1, r.length - 1)
                } else {
                    r
                }
                unescapeCapturedHtml(inner)
            } ?: ""
            if (decoded.isBlank() || decoded.length < 200) {
                importResult = pageUnreadableMessage
                importResultIsError = true
                isImporting = false
                if (automaticRecovery) onAutomaticRecoveryFailed()
                return@evaluateJavascript
            }
            if (recoveryBookId != null && recoveryChapterIndex != null) {
                // #430 — recovery: the coordinator verifies the real media-open
                // verdict; failure keeps the browser open with an honest message.
                viewModel.recoverWebSourcePage(
                    bookId = recoveryBookId,
                    sourceId = sourceId,
                    url = pageUrl,
                    html = decoded,
                    capturedAudioUrls = synchronized(capturedAudioUrls) { capturedAudioUrls.toList() },
                    chapterIndex = recoveryChapterIndex,
                    positionMs = recoveryPositionMs,
                    onComplete = { success ->
                    if (success) {
                        importResult = importUpdatedMessage
                        importResultIsError = false
                        // Success closes the browser and resumes the same
                        // Chapter/position.
                        onClose()
                    } else {
                        importResult = audioNotFoundMessage
                        importResultIsError = true
                        if (automaticRecovery) onAutomaticRecoveryFailed()
                    }
                    isImporting = false
                    },
                    onStructureMismatch = { mismatch ->
                        if (automaticRecovery) {
                            onAutomaticRecoveryFailed()
                        } else {
                            importResult = context.getString(
                                R.string.browser_repair_needed,
                                mismatch.storedChapterCount,
                                mismatch.capturedChapterCount
                            )
                            importResultIsError = true
                            structureMismatch = mismatch
                            repairHtml = decoded
                            repairUrl = pageUrl
                            repairAudioUrls = audioCandidates
                        }
                        isImporting = false
                    }
                )
            } else {
                viewModel.importWebSourcePage(
                    sourceId,
                    pageUrl,
                    decoded,
                    capturedAudioUrls = synchronized(capturedAudioUrls) { capturedAudioUrls.toList() }
                ) { success ->
                    if (success) {
                        importResult = importAddedMessage
                        importResultIsError = false
                        onClose()
                    } else {
                        importResult = audioNotFoundMessage
                        importResultIsError = true
                    }
                    isImporting = false
                }
            }
        }
    }

    
    // #478 — the first valid signal starts the import without the button:
    // intercepted audio (the listener pressed the site's play) or a playlist
    // reference probed in the finished DOM. Once per page.
    val autoCaptureEnabled = true
    LaunchedEffect(lastCapturedAudioCount, pagePlaylistRefUrl, currentWebUrl, isImporting) {
        if (isImporting) return@LaunchedEffect
        if (shouldAutoImportPage(
                autoAttemptedUrl = autoAttemptedPageUrl,
                pageUrl = currentWebUrl,
                audioCount = lastCapturedAudioCount,
                hasPlaylistRef = pagePlaylistRefUrl == currentWebUrl,
                autoCaptureEnabled = autoCaptureEnabled
            )
        ) {
            autoAttemptedPageUrl = currentWebUrl
            Log.w("WebSource", "Auto-importing $currentWebUrl on first signal")
            importCurrentPage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .horizonBackground(PaperInkPalette.CatalogGlow)
            .alpha(if (recoverySurface == BrowserRecoverySurface.HIDDEN) 0f else 1f)
            .testTag(
                if (recoverySurface == BrowserRecoverySurface.CLOUDFLARE_ONLY) {
                    "cloudflare_verification"
                } else {
                    "web_source_browser"
                }
            )
    ) {
        if (recoverySurface == BrowserRecoverySurface.FULL_BROWSER) {
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
            shape = RoundedCornerShape(bottomStart = PaperInkDimens.RadiusLarge, bottomEnd = PaperInkDimens.RadiusLarge),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .size(AppDimens.TouchTarget)
                                .semantics { contentDescription = actionLabels.closeSource }
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.Close,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = { webViewInstance?.goBack() },
                            enabled = canGoBack,
                            modifier = Modifier
                                .size(AppDimens.TouchTarget)
                                .semantics { contentDescription = actionLabels.back }
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.ChevronLeft,
                                contentDescription = null,
                                tint = if (canGoBack) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                        }
                        IconButton(
                            onClick = { webViewInstance?.goForward() },
                            enabled = canGoForward,
                            modifier = Modifier
                                .size(AppDimens.TouchTarget)
                                .semantics { contentDescription = actionLabels.forward }
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.ChevronRight,
                                contentDescription = null,
                                tint = if (canGoForward) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                        }
                        IconButton(
                            onClick = { webViewInstance?.reload() },
                            modifier = Modifier
                                .size(AppDimens.TouchTarget)
                                .semantics { contentDescription = actionLabels.reload }
                        ) {
                            Icon(
                                imageVector = PaperInkIcons.Refresh,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = {
                                if (!SourceBrowserPolicy.isUrlAllowed(homeUrl, sourceId)) {
                                    blockedNavMessage = blockedNavigationMessage
                                } else {
                                    blockedNavMessage = ""
                                    webViewInstance?.loadUrl(homeUrl)
                                }
                            },
                            modifier = Modifier
                                .size(AppDimens.TouchTarget)
                                .semantics { contentDescription = actionLabels.home }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Home,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    // «Додати до медіатеки» — the primary import action
                    // (manual; auto-capture happens when the user pressed the
                    // site's «Слухати» first — the captured tracks show below).
                    Button(
                        onClick = {
                            importCurrentPage()
                        },
                        enabled = !isImporting,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(AppDimens.RadiusPill),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = PaperInkIcons.Plus,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(PaperInkIconSizes.CompactDisclosure)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isImporting) {
                                stringResource(R.string.browser_importing)
                            } else {
                                stringResource(R.string.browser_import_action)
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }

                // #528 — the category door on its OWN row: one action = one
                // category page on «Огляд», the next page behind its own tap.
                Row(modifier = Modifier.fillMaxWidth()) {
                    val addCategoryDescription =
                        stringResource(R.string.browser_add_category_action)
                    TextButton(
                        onClick = { addCurrentCategoryToFeed() },
                        modifier = Modifier.semantics {
                            contentDescription = addCategoryDescription
                        }
                    ) {
                        // F21: no «→» character and no hardcoded Ukrainian —
                        // the two labels are resources and the direction is the
                        // family's own chevron, as in the prototype.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.browser_category_label),
                                style = MaterialTheme.typography.labelMedium
                            )
                            PaperInkIcon(
                                imageVector = PaperInkIcons.ChevronRight,
                                contentDescription = null,
                                size = PaperInkIconSizes.CompactDisclosure,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            Text(
                                text = stringResource(R.string.nav_explore),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                if (importResult.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = importResult,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (importResultIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                    if (structureMismatch != null) {
                        TextButton(onClick = { showRepairConfirmation = true }) { Text(stringResource(R.string.browser_fix_structure)) }
                    }
                }
                if (categoryResult.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = categoryResult,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (categoryResultIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.testTag("browser_category_result")
                    )
                }
                if (blockedNavMessage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = blockedNavMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (lastCapturedAudioCount > 0) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.browser_captured_audio_hint,
                            lastCapturedAudioCount
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                // The session remains available for future cards from this
                // Source. Clearing it is explicit and only expires cookies
                // belonging to this Source's allowlisted hosts.
                TextButton(
                    onClick = { showClearSessionConfirmation = true },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(stringResource(R.string.browser_clear_session, displayName))
                }

                if (showClearSessionConfirmation) {
                    AlertDialog(
                        onDismissRequest = { showClearSessionConfirmation = false },
                        title = { Text(stringResource(R.string.browser_clear_session_question, displayName)) },
                        text = {
                            Text(stringResource(R.string.browser_clear_session_consequence))
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                SourceWebViewSession.clear(sourceId)
                                showClearSessionConfirmation = false
                                webViewInstance?.clearHistory()
                                webViewInstance?.loadUrl(homeUrl)
                            }) { Text(stringResource(R.string.profile_source_session_clear_confirm)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showClearSessionConfirmation = false }) { Text(stringResource(R.string.action_cancel)) }
                        }
                    )
                }

                if (showRepairConfirmation && structureMismatch != null) {
                    val mismatch = requireNotNull(structureMismatch)
                    AlertDialog(
                        onDismissRequest = { showRepairConfirmation = false },
                        title = { Text(stringResource(R.string.browser_fix_structure_question)) },
                        text = {
                            Text(
                                stringResource(
                                    R.string.browser_repair_consequence,
                                    mismatch.storedChapterCount,
                                    mismatch.capturedChapterCount
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showRepairConfirmation = false
                                isImporting = true
                                viewModel.repairConfirmedWebSourceStructure(
                                    bookId = requireNotNull(recoveryBookId),
                                    sourceId = sourceId,
                                    url = repairUrl,
                                    html = repairHtml,
                                    capturedAudioUrls = repairAudioUrls
                                ) { repaired ->
                                    importResult = if (repaired) {
                                        structureMismatch = null
                                        repairSuccessMessage
                                    } else {
                                        repairErrorMessage
                                    }
                                    importResultIsError = !repaired
                                    isImporting = false
                                }
                            }) { Text(stringResource(R.string.browser_fix)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showRepairConfirmation = false }) { Text(stringResource(R.string.action_cancel)) }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text(stringResource(R.string.browser_address_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = PaperInkIcons.Link,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    trailingIcon = {
                        Row {
                            // An external browser does not inherit the app's
                            // explicit proxy/Tor route. Never offer this exit
                            // while a routed session is selected.
                            if (externalBrowserAllowed) {
                                IconButton(
                                    onClick = {
                                        try {
                                            val intent = Intent(Intent.ACTION_VIEW, currentWebUrl.toUri())
                                            context.startActivity(intent)
                                        } catch (_: Exception) {}
                                    },
                                    modifier = Modifier
                                        .size(AppDimens.TouchTarget)
                                        .semantics { contentDescription = actionLabels.openExternal }
                                ) {
                                    Icon(imageVector = Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                }
                            }
                            if (urlInput.isNotBlank()) {
                                IconButton(
                                    onClick = {
                                        val input = urlInput.trim()
                                        val target = if (input.startsWith("http")) input else "https://$input"
                                        // Spec-42 #427 — address field cannot bypass allowlist:
                                        // same gate as shouldOverrideUrlLoading.
                                        if (!SourceBrowserPolicy.isUrlAllowed(target, sourceId)) {
                                            blockedNavMessage = blockedNavigationMessage
                                            Log.w("WebSource", "Blocked address-bar navigation outside allowlist for $sourceId: $target")
                                        } else {
                                            blockedNavMessage = ""
                                            currentWebUrl = target
                                            webViewInstance?.loadUrl(target)
                                        }
                                    },
                                    modifier = Modifier
                                        .size(AppDimens.TouchTarget)
                                        .semantics { contentDescription = actionLabels.goToAddress }
                                ) {
                                    Icon(imageVector = PaperInkIcons.Link, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(AppDimens.RadiusCardLg),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        }

        if (showMethodNotice && recoverySurface == BrowserRecoverySurface.FULL_BROWSER) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        // ADR-0036 — the announcement text is the source
                        // profile's [entryNotice]; 4read stays its only bearer.
                        text = entryNotice.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        showMethodNotice = false
                        sessionPrefs.edit().putBoolean("method_notice_seen_$sourceId", true).apply()
                    }) {
                        Text(stringResource(R.string.browser_got_it))
                    }
                }
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
        }

        Box(modifier = Modifier.weight(1f)) {
            when (sessionRoute) {
                // Spec-38 T3: honest refusal — the chosen route cannot ride
                // this device's WebView (or is the relay route), so the
                // session does not happen at all rather than leaking direct.
                is WebViewSessionPrivacy.RouteResolution.Refused -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                        shape = RoundedCornerShape(AppDimens.RadiusCard),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                            .align(Alignment.TopCenter)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = PaperInkIcons.Alert,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(PaperInkIconSizes.Inline)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.browser_route_refused_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = onClose,
                                    modifier = Modifier
                                        .size(AppDimens.TouchTarget)
                                        .semantics { contentDescription = actionLabels.closeRouteMessage }
                                ) {
                                    Icon(imageVector = PaperInkIcons.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(
                                text = stringResource(
                                    when (sessionRoute.reason) {
                                        WebViewSessionPrivacy.RefusalReason.PROXY_UNSUPPORTED ->
                                            R.string.browser_route_refusal_proxy_unsupported
                                        WebViewSessionPrivacy.RefusalReason.RELAY ->
                                            R.string.browser_route_refusal_relay
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> when (routeApplyOutcome) {
                    null -> WebViewRouteGateCard(
                        failed = false,
                        onRetry = {},
                        onClose = onClose,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                    is WebViewRouteApplyOutcome.Failed -> WebViewRouteGateCard(
                        failed = true,
                        onRetry = { routeInstallAttempt++ },
                        onClose = onClose,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                    WebViewRouteApplyOutcome.Ready -> Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        // CookieManager owns the durable first-party session.
                        // Do not purge the jar or copy its header into
                        // preferences: both force another challenge and can
                        // leak session material outside the browser store.
                        val cookieManager = android.webkit.CookieManager.getInstance()
                        cookieManager.setAcceptThirdPartyCookies(this@apply, false)
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = false
                            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            mediaPlaybackRequiresUserGesture = true
                            useWideViewPort = false
                            loadWithOverviewMode = false
                            // 4read rejects the Android WebView markers even
                            // though Chrome on the same device is accepted.
                            // Keep the real Chrome/device version and remove
                            // only `Version/4.0` and `; wv` for this page.
                            userAgentString = BrowserIdentity.embeddedBrowserUserAgent(
                                userAgentString.orEmpty().ifBlank { BrowserIdentity.currentUserAgent() }
                            )
                            allowFileAccess = false
                            allowContentAccess = false
                            // Spec-38 T3: geolocation JS-API hard-off; the
                            // prompt below denies as a second layer.
                            // (setter only — no getter to synthesize from)
                            @Suppress("DEPRECATION")
                            setGeolocationEnabled(false)
                            // The shared transport keeps the genuine system UA;
                            // this interactive page removes only Android
                            // WebView markers that 4read blocks.
                        }
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onGeolocationPermissionsShowPrompt(
                                origin: String?,
                                callback: android.webkit.GeolocationPermissions.Callback?
                            ) {
                                // Deny always — belt and braces over
                                // geolocationEnabled=false above.
                                callback?.invoke(origin, false, false)
                            }
                        }
                        // Spec-38 T3: remove the sensor/geolocation JS-API
                        // surface before any page script runs. Document-start
                        // injection where supported; otherwise a best-effort
                        // page-start fallback (timing races page scripts — an
                        // honest degradation, not a guarantee).
                        val documentStartSupported = runCatching {
                            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                        }.getOrDefault(false)
                        var injectLockdownOnPageStart = false
                        if (documentStartSupported) {
                            runCatching {
                                WebViewCompat.addDocumentStartJavaScript(
                                    this@apply, lockdownScript, setOf("*")
                                )
                            }.onFailure { injectLockdownOnPageStart = true }
                        } else {
                            injectLockdownOnPageStart = true
                        }
                        webViewClient = object : WebViewClient() {
                            private var replacingTechnicalErrorPage = false

                            private fun updateHistoryState(view: WebView?) {
                                canGoBack = view?.canGoBack() ?: false
                                canGoForward = view?.canGoForward() ?: false
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                updateHistoryState(view)
                            }

                            private fun showFriendlyMainFrameFailure(
                                view: WebView?,
                                isForMainFrame: Boolean,
                                errorCode: Int
                            ) {
                                if (!shouldReplaceWebViewErrorPage(isForMainFrame, errorCode)) return
                                if (automaticRecovery) {
                                    onAutomaticRecoveryFailed()
                                    return
                                }
                                isLoading = false
                                hasWebError = true
                                // Chromium otherwise paints chrome-error:// with a
                                // localized ERR_* token underneath our Compose UI.
                                // Hide it immediately and replace it with a neutral
                                // blank document; retry makes the WebView visible
                                // again only for the listener's requested URL.
                                replacingTechnicalErrorPage = true
                                view?.visibility = android.view.View.INVISIBLE
                                view?.stopLoading()
                                view?.loadUrl("about:blank")
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                                val url = request?.url?.toString() ?: return false
                                val scheme = request?.url?.scheme?.lowercase() ?: ""
                                // SEC-011 + spec-42 #427: only http(s) and the
                                // selected source's allowlisted page hosts.
                                // Audio CDN hosts are observed as subresources,
                                // never as top-level navigation.
                                if (scheme != "http" && scheme != "https") {
                                    Log.w("WebSource", "Blocked non-http navigation: $url")
                                    return true
                                }
                                // Spec-42 #427 — top navigation (and every programmatic
                                // loadUrl path) accepts only the current source's
                                // allowlisted http(s) hosts. The address field
                                // uses the SAME gate — no bypass.
                                if (!SourceBrowserPolicy.isUrlAllowed(url, sourceId)) {
                                    Log.w("WebSource", "Blocked navigation outside allowlist for $sourceId: $url")
                                    blockedNavMessage = blockedNavigationMessage
                                    return true
                                }
                                blockedNavMessage = ""
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                if (replacingTechnicalErrorPage && url == "about:blank") {
                                    isLoading = false
                                    return
                                }
                                replacingTechnicalErrorPage = false
                                view?.visibility = android.view.View.VISIBLE
                                // Spec-38 T3 lockdown fallback for WebViews
                                // without document-start injection.
                                if (injectLockdownOnPageStart) {
                                    view?.evaluateJavascript(lockdownScript, null)
                                }
                                isLoading = true
                                hasWebError = false
                                // #430 — new top-level page → fresh candidate set.
                                synchronized(capturedAudioUrls) { capturedAudioUrls.clear() }
                                // #478 — a new page restarts the first-signal
                                // gate: the stale audio count must not
                                // auto-fire the import on the next page.
                                lastCapturedAudioCount = 0
                                pagePlaylistRefUrl = null
                                url?.let {
                                    SourceWebViewSession.rememberVisitedUrl(sourceId, it)
                                    currentWebUrl = it
                                    urlInput = it
                                }
                                updateHistoryState(view)
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?
                            ): android.webkit.WebResourceResponse? {
                                val url = request?.url?.toString() ?: return null
                                // Ad/tracker block for a quieter session (same
                                // list as the #71 prototype).
                                val host = runCatching { request.url?.host?.lowercase() }.getOrNull().orEmpty()
                                if (AD_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }) {
                                    return emptyWebResponse()
                                }
                                // Spec-13 T3: observe audio requests for the
                                // auto-capture hint. No state is shared with the
                                // page (SEC-003: no JS bridge). The log line is
                                // the session-side evidence for the S04 device
                                // checkpoint: the player's TransferListener
                                // then logs the response code + Referer.
                                val pageHost = runCatching {
                                    homeUrl.toUri().host?.lowercase()?.removePrefix("www.")
                                }.getOrNull()
                                if (looksLikeAudio(url) && SourceBrowserPolicy.allowsAudioHost(sourceId, host, pageHost)) {
                                    val isNew = synchronized(capturedAudioUrls) { capturedAudioUrls.add(url) }
                                    if (isNew) lastCapturedAudioCount = capturedAudioUrls.size
                                    Log.w("WebSource", "Audio request in session: $url")
                                }
                                return null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (replacingTechnicalErrorPage && url == "about:blank") {
                                    isLoading = false
                                    return
                                }
                                isLoading = false
                                url?.let {
                                    currentWebUrl = it
                                    urlInput = it
                                }
                                updateHistoryState(view)
                                view?.evaluateJavascript(
                                    sourceBrowserAdCleanupScript(), null
                                )
                                if (automaticRecovery) {
                                    view?.evaluateJavascript(CLOUDFLARE_CHALLENGE_PROBE_JS) { raw ->
                                        val hasDomMarker = raw?.trim()?.trim('"') == "1"
                                        onCloudflareChallengeChanged(
                                            isCloudflareChallenge(
                                                url = url,
                                                title = view.title,
                                                hasDomMarker = hasDomMarker
                                            )
                                        )
                                    }
                                }
                                // #478 — DOM-side half of the first signal: a
                                // cheap reference probe (no manifest fetch —
                                // the import does that). The audio-intercept
                                // half arrives via lastCapturedAudioCount.
                                val finishedUrl = url
                                if (autoCaptureEnabled && finishedUrl != null &&
                                    pagePlaylistRefUrl != finishedUrl &&
                                    autoAttemptedPageUrl != finishedUrl
                                ) {
                                    view?.evaluateJavascript(AUTO_IMPORT_PROBE_JS) { raw ->
                                        val hit = raw?.trim()?.trim('"') == "1"
                                        if (hit) pagePlaylistRefUrl = finishedUrl
                                    }
                                }
                            }

                            override fun onReceivedSslError(
                                view: WebView?,
                                handler: android.webkit.SslErrorHandler?,
                                error: android.net.http.SslError?
                            ) {
                                Log.w("WebSource", "SSL error: ${error?.toString()}")
                                handler?.cancel()
                                showFriendlyMainFrameFailure(
                                    view = view,
                                    isForMainFrame = true,
                                    errorCode = error?.primaryError ?: WebViewClient.ERROR_UNKNOWN
                                )
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?,
                                error: android.webkit.WebResourceError?
                            ) {
                                showFriendlyMainFrameFailure(
                                    view = view,
                                    isForMainFrame = request?.isForMainFrame == true,
                                    errorCode = error?.errorCode ?: WebViewClient.ERROR_UNKNOWN
                                )
                            }

                            @Suppress("DEPRECATION")
                            override fun onReceivedError(
                                view: WebView?,
                                errorCode: Int,
                                description: String?,
                                failingUrl: String?
                            ) {
                                // API < 23 has no WebResourceRequest and invokes
                                // this callback only for the loaded document in
                                // the WebViews supported by the app.
                                showFriendlyMainFrameFailure(
                                    view = view,
                                    isForMainFrame = true,
                                    errorCode = errorCode
                                )
                            }
                        }
                        // Spec-42 #427 — programmatic open also through the same allowlist.
                        if (SourceBrowserPolicy.isUrlAllowed(homeUrl, sourceId)) {
                            loadUrl(homeUrl)
                        } else {
                            Log.w("WebSource", "Blocked initial load outside allowlist for $sourceId: $homeUrl")
                        }
                        webViewInstance = this
                    }
                },
                update = { webView ->
                    webViewInstance = webView
                },
                modifier = Modifier.fillMaxSize()
            )

            if (hasWebError) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                    shape = RoundedCornerShape(AppDimens.RadiusCard),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .align(Alignment.TopCenter)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = PaperInkIcons.Alert,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(PaperInkIconSizes.Inline)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.browser_page_load_failed),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { hasWebError = false },
                                modifier = Modifier
                                    .size(AppDimens.TouchTarget)
                                    .semantics { contentDescription = actionLabels.closeNetworkError }
                            ) {
                                Icon(imageVector = PaperInkIcons.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Text(
                            text = stringResource(R.string.browser_page_load_failed_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    // Spec-42 #427 — retry also through allowlist.
                                    if (!SourceBrowserPolicy.isUrlAllowed(currentWebUrl, sourceId)) {
                                        blockedNavMessage = blockedNavigationMessage
                                        return@OutlinedButton
                                    }
                                    hasWebError = false
                                    isLoading = true
                                    webViewInstance?.visibility = android.view.View.VISIBLE
                                    webViewInstance?.loadUrl(currentWebUrl)
                                },
                                shape = RoundedCornerShape(AppDimens.RadiusInner)
                            ) {
                                Text(stringResource(R.string.browser_refresh), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
                }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewInstance?.let { wv ->
                try {
                    wv.stopLoading()
                    wv.destroy()
                } catch (_: Exception) {}
            }
            webViewInstance = null
            browserDnsProxy?.close()
            browserDnsProxy = null
            // Persist WebView's own first-party jar. Cookie values never
            // leave CookieManager for preferences, Room, diagnostics, logs,
            // shared metadata, backup or sync payloads.
            runCatching {
                val cookieManager = android.webkit.CookieManager.getInstance()
                cookieManager.flush()
                sessionPrefs.edit().putBoolean("method_notice_seen_$sourceId", true).apply()
            }
        }
    }
}

@Composable
private fun WebViewRouteGateCard(
    failed: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val closeDescription = stringResource(R.string.a11y_browser_close)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
        shape = RoundedCornerShape(AppDimens.RadiusCard),
        modifier = modifier.fillMaxWidth().padding(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (failed) {
                    Icon(
                        imageVector = PaperInkIcons.Alert,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(PaperInkIconSizes.Inline)
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (failed) {
                        stringResource(R.string.browser_route_prepare_failed)
                    } else {
                        stringResource(R.string.browser_route_preparing)
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.semantics {
                        contentDescription = closeDescription
                    }
                ) {
                    Icon(PaperInkIcons.Close, contentDescription = null)
                }
            }
            if (failed) {
                Text(
                    text = stringResource(R.string.browser_route_failure_reassurance),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(onClick = onRetry) {
                    Text(stringResource(R.string.browser_retry))
                }
            }
        }
    }
}

internal data class WebSourceBrowserActionLabels(
    val closeSource: String,
    val back: String,
    val forward: String,
    val reload: String,
    val home: String,
    val openExternal: String,
    val goToAddress: String,
    val closeRouteMessage: String,
    val closeNetworkError: String
)

internal fun webSourceBrowserActionLabels(
    context: Context,
    sourceName: String,
    currentAddress: String,
    enteredAddress: String
): WebSourceBrowserActionLabels = WebSourceBrowserActionLabels(
    closeSource = context.getString(R.string.a11y_browser_close_source, sourceName),
    back = context.getString(R.string.a11y_browser_back, sourceName),
    forward = context.getString(R.string.a11y_browser_forward, sourceName),
    reload = context.getString(R.string.a11y_browser_reload, sourceName),
    home = context.getString(R.string.a11y_browser_home, sourceName),
    openExternal = context.getString(R.string.a11y_browser_open_external, currentAddress),
    goToAddress = context.getString(R.string.a11y_browser_go_to_address, enteredAddress),
    closeRouteMessage = context.getString(R.string.a11y_browser_close_route_message),
    closeNetworkError = context.getString(R.string.a11y_browser_close_network_error)
)

/** Ad/tracker host suffixes blocked during browsing (from the #71 prototype). */
private val AD_HOST_SUFFIXES = listOf(
    "adskeeper.com",
    "adnxs.com",
    "adform.net",
    "adfox.ru",
    "adservice.google.com",
    "googleadservices.com",
    "googlesyndication.com",
    "adtrafficquality.google",
    "google-analytics.com",
    "googletagmanager.com",
    "doubleclick.net",
    "mc.yandex.com",
    "outbrain.com",
    "taboola.com"
)

/**
 * Removes advertising placeholders already injected into a source page and
 * keeps removing late async inserts. Network blocking alone is insufficient:
 * an ad slot can be supplied by a script cached before this WebView session.
 */
internal fun sourceBrowserAdCleanupScript(): String = """
    (function () {
      var selectors = '.sect-rek, .rek, #rek, .reklama, .banner, .adsbygoogle, ins.adsbygoogle, [id^="yandex_rtb_"], [id*="adskeeper" i], [class*="adskeeper" i], [data-adskeeper], [id*="reklam" i], [class*="reklam" i], iframe[src*="adskeeper"], iframe[src*="doubleclick"], iframe[src*="googlesyndication"], iframe[src*="adfox"]';
      var removeAds = function () {
        document.querySelectorAll(selectors).forEach(function (node) { node.remove(); });
      };
      if (window.__slukhaykaAdCleanupInstalled) {
        removeAds();
        return;
      }
      window.__slukhaykaAdCleanupInstalled = true;
      var style = document.createElement('style');
      style.textContent = selectors + ' { display: none !important; height: 0 !important; min-height: 0 !important; }';
      document.head.appendChild(style);
      removeAds();
      new MutationObserver(removeAds).observe(document.documentElement, { childList: true, subtree: true });
    })();
""".trimIndent()

/**
 * #476 — session-side audio hint for the «Додати до медіатеки» flow.
 * Matches direct tracks AND 4read playlist manifests: the live book page
 * serves its chapter topology as `/m33u2/<slug>.m3u` (previously
 * `/m3u/<id>.txt`), fetched by the player after «Слухати». The old
 * `.m3u8`/`.pl.txt` suffixes never occur in those manifest URLs, so
 * playlist fetches passed unseen and the «Захоплено N» hint (plus the
 * `capturedAudioUrls` candidates) stayed empty. The `.txt` match is scoped
 * to the manifest path — a bare `.txt` anywhere (robots, changelogs) is not
 * audio. Host allowlisting stays in [SourceBrowserPolicy.allowsAudioHost] —
 * this is only the extension part.
 */
internal fun looksLikeAudio(url: String): Boolean {
    val lower = url.lowercase()
    if (lower.contains(".mp3") || lower.contains(".m4a") || lower.contains(".m4b") ||
        lower.contains(".aac") || lower.contains(".ogg") || lower.contains(".opus") ||
        lower.contains(".m3u") || lower.contains(".m3u8")
    ) {
        return true
    }
    return lower.contains("/m3u/") && lower.contains(".txt")
}

/** Mirrors [pageHasPlaylistRef] inside the WebView — keep the two in sync. */
private const val AUTO_IMPORT_PROBE_JS =
    """(function(){try{var h=document.documentElement.outerHTML;return (/file\s*:\s*["'][^"']*(?:\{v1\}|\.(?:m3u|txt|json))[^"']*["']/i.test(h)||/file\s*:\s*["']\[\s*\{/i.test(h))?'1':'0';}catch(_){return '0';}})()"""

/**
 * #478 — DOM-side half of the first-signal rule: the same playlist
 * references the import capture resolves (a manifest `file:` with `{v1}` or
 * a playlist extension, or an inline JSON playlist). The tail is deliberately
 * wider than the capture regex (a mid-URL `{v1}` still counts as a signal —
 * the capture decides what it can fetch, honestly failing at most once).
 */
internal fun pageHasPlaylistRef(html: String): Boolean {
    if (html.isBlank()) return false
    return PLAYLIST_REF_REGEX.containsMatchIn(html) || INLINE_JSON_REF_REGEX.containsMatchIn(html)
}

private val PLAYLIST_REF_REGEX =
    Regex("""file\s*:\s*["'][^"']*(?:\{v1\}|\.(?:m3u|txt|json))[^"']*["']""", RegexOption.IGNORE_CASE)
private val INLINE_JSON_REF_REGEX =
    Regex("""file\s*:\s*["']\[\s*\{""", RegexOption.IGNORE_CASE)

private const val CLOUDFLARE_CHALLENGE_PROBE_JS =
    """(function(){return document.querySelector('#challenge-form,.cf-turnstile,[name=\"cf-turnstile-response\"],[class*=\"cf-chl\"]')?'1':'0';})()"""
private const val CLOUDFLARE_OBSERVE_INTERVAL_MS = 500L
private const val HIDDEN_RECOVERY_TIMEOUT_MS = 20_000L

/**
 * #478 — first-signal auto-import gate, pure for JVM tests. Fires at most
 * once per page: a fresh page (`autoAttemptedUrl != pageUrl`) with either
 * intercepted audio or a playlist reference in the DOM. Capture-only modes
 * (top-100 / series) never auto-import.
 */
internal fun shouldAutoImportPage(
    autoAttemptedUrl: String?,
    pageUrl: String,
    audioCount: Int,
    hasPlaylistRef: Boolean,
    autoCaptureEnabled: Boolean = true
): Boolean {
    if (!autoCaptureEnabled) return false
    if (pageUrl.isBlank() || autoAttemptedUrl == pageUrl) return false
    return audioCount > 0 || hasPlaylistRef
}

/** Empty 200 response for blocked hosts. */
private fun emptyWebResponse(): android.webkit.WebResourceResponse =
    android.webkit.WebResourceResponse(
        "text/plain", "utf-8", 200, "OK",
        emptyMap(), java.io.ByteArrayInputStream(byteArrayOf())
    )

/**
 * Unescapes the JSON string literal that `evaluateJavascript` returns for the
 * captured DOM. The WebView JSON-encodes the JS string, escaping `<` as
 * `\u003C`, `>` as `\u003E`, quotes as `\"` and backslashes as `\\`; a naive
 * `replace("\\\\", "\\")` pass leaves `\u003C` literal so the HTML parser's
 * `<meta …>` / `<li …>` patterns never match (found on-device during #88:
 * sluhay title/author stayed empty while cover/playlist parsed fine).
 */
internal fun unescapeCapturedHtml(raw: String): String {
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c != '\\' || i + 1 >= raw.length) {
            out.append(c)
            i++
            continue
        }
        val next = raw[i + 1]
        when (next) {
            'u' -> {
                val hex = if (i + 5 < raw.length) raw.substring(i + 2, i + 6) else ""
                if (hex.length == 4 && hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                    out.append(hex.toInt(16).toChar())
                    i += 6
                } else {
                    out.append(c)
                    i++
                }
            }
            '\\' -> { out.append('\\'); i += 2 }
            '"' -> { out.append('"'); i += 2 }
            'n' -> { out.append('\n'); i += 2 }
            't' -> { out.append('\t'); i += 2 }
            'r' -> { out.append('\r'); i += 2 }
            else -> { out.append(next); i += 2 }
        }
    }
    return out.toString()
}
