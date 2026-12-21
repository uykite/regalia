package app.regalia.data

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.regalia.domain.json
import app.regalia.domain.webHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference

data class WebPlaybackResult(
    val url: String = "",
    val hls: Boolean = false,
    val visitorData: String = "",
    val poToken: String = "",
    val botCheck: Boolean = false,
    val ageRestricted: Boolean = false,
    val reason: String = ""
)

interface YoutubeWebResolver {
    suspend fun resolve(videoId: String): WebPlaybackResult?
}

object NoopYoutubeWebResolver : YoutubeWebResolver {
    override suspend fun resolve(videoId: String): WebPlaybackResult? = null
}

private const val MOBILE_WEB_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"

private fun stripRangeParams(url: String): String {
    val parsed = url.toHttpUrlOrNull() ?: return url
    val builder = parsed.newBuilder()
    builder.removeAllQueryParameters("range")
    builder.removeAllQueryParameters("rn")
    builder.removeAllQueryParameters("rbuf")
    return builder.build().toString()
}

private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

private val PROBE_JS = """
(function() {
  try {
    var v = document.querySelector('video');
    if (v) { v.muted = true; if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}); } }
    var btn = document.querySelector('.ytp-large-play-button, .player-control-play-pause-icon, button[aria-label*="Play"]');
    if (btn && (!v || v.paused)) { btn.click(); }
    var r = window.ytInitialPlayerResponse || null;
    var visitor = (window.ytcfg && window.ytcfg.get && window.ytcfg.get('VISITOR_DATA')) || '';
    var status = (r && r.playabilityStatus && r.playabilityStatus.status) || '';
    var reason = (r && r.playabilityStatus && r.playabilityStatus.reason) || '';
    var hls = (r && r.streamingData && r.streamingData.hlsManifestUrl) || '';
    var audio = '';
    var bestBr = -1;
    var formats = (r && r.streamingData && r.streamingData.adaptiveFormats) || [];
    for (var i = 0; i < formats.length; i++) {
      var f = formats[i];
      if (f && f.url && typeof f.mimeType === 'string' && f.mimeType.indexOf('audio/') === 0) {
        var br = f.averageBitrate || f.bitrate || 0;
        if (br > bestBr) { bestBr = br; audio = f.url; }
      }
    }
    return JSON.stringify({visitor: visitor, status: status, reason: reason, hls: hls, audio: audio});
  } catch (e) {
    return JSON.stringify({err: String(e)});
  }
})();
""".trimIndent()

class AndroidYoutubeWebResolver(private val context: Context) : YoutubeWebResolver {
    private val mutex = Mutex()

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun resolve(videoId: String): WebPlaybackResult? = mutex.withLock {
        if (videoId.isBlank()) return@withLock null
        withTimeoutOrNull(11_000L) {
            withContext(Dispatchers.Main) {
                val result = CompletableDeferred<WebPlaybackResult?>()
                val seenVisitor = AtomicReference("")
                val seenPot = AtomicReference("")
                val webView = runCatching { WebView(context) }.getOrElse {
                    Log.w("RegaliaYT", "WebView init failed: ${it.javaClass.simpleName}")
                    return@withContext null
                }
                try {
                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        userAgentString = MOBILE_WEB_UA
                    }
                    runCatching {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(webView, true)
                    }
                    webView.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val req = request ?: return null
                            val reqUrl = req.url?.toString().orEmpty()
                            req.requestHeaders["X-Goog-Visitor-Id"]?.takeIf { it.isNotBlank() }?.let {
                                seenVisitor.compareAndSet("", it)
                            }
                            if ("pot=" in reqUrl) {
                                runCatching { req.url.getQueryParameter("pot") }.getOrNull()
                                    ?.takeIf { it.isNotBlank() }?.let { seenPot.set(it) }
                            }
                            if (reqUrl.startsWith("https://") && webHost(reqUrl, "googlevideo.com")) {
                                if (!req.method.equals("GET", true)) {
                                    return super.shouldInterceptRequest(view, request)
                                }
                                if ("ump=1" in reqUrl || "sabr=1" in reqUrl) {
                                    return super.shouldInterceptRequest(view, request)
                                }
                                if ("/videoplayback" in reqUrl && ("mime=audio" in reqUrl || "mime%3Daudio" in reqUrl)) {
                                    val cleaned = stripRangeParams(reqUrl)
                                    Log.w("RegaliaYT", "WebView intercepted audio video=$videoId pot=${seenPot.get().isNotEmpty()}")
                                    result.complete(
                                        WebPlaybackResult(
                                            url = cleaned,
                                            hls = false,
                                            visitorData = seenVisitor.get(),
                                            poToken = seenPot.get()
                                        )
                                    )
                                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))
                                }
                                if (".m3u8" in reqUrl || "hls_variant" in reqUrl) {
                                    Log.w("RegaliaYT", "WebView intercepted hls video=$videoId")
                                    result.complete(
                                        WebPlaybackResult(
                                            url = reqUrl,
                                            hls = true,
                                            visitorData = seenVisitor.get(),
                                            poToken = seenPot.get()
                                        )
                                    )
                                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))
                                }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }
                    }
                    Log.w("RegaliaYT", "WebView loading m.youtube.com video=$videoId")
                    webView.loadUrl("https://m.youtube.com/watch?v=$videoId")
                    coroutineScope {
                        val fallbackResult = AtomicReference<WebPlaybackResult?>(null)
                        val poller = launch {
                            delay(900)
                            for (attempt in 0 until 16) {
                                if (result.isCompleted) return@launch
                                if (attempt >= 8) {
                                    fallbackResult.get()?.let {
                                        Log.w("RegaliaYT", "WebView using fallback initialPlayerResponse video=$videoId hls=${it.hls}")
                                        result.complete(it)
                                        return@launch
                                    }
                                }
                                webView.evaluateJavascript(PROBE_JS) { raw ->
                                    if (result.isCompleted || raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
                                    runCatching {
                                        val unquoted = json.decodeFromString<String>(raw)
                                        val obj = json.parseToJsonElement(unquoted) as? JsonObject ?: return@evaluateJavascript
                                        val visitor = obj.str("visitor")
                                        if (visitor.isNotBlank()) seenVisitor.set(visitor)
                                        val status = obj.str("status")
                                        val reason = obj.str("reason")
                                        val audio = obj.str("audio")
                                        val hls = obj.str("hls")
                                        if (status.isNotBlank()) {
                                            Log.w("RegaliaYT", "WebView JS status=$status audio=${audio.isNotEmpty()} hls=${hls.isNotEmpty()}")
                                        }
                                        if (status.equals("LOGIN_REQUIRED", true)) {
                                            val lower = reason.lowercase()
                                            if ("bot" in lower) {
                                                result.complete(WebPlaybackResult(botCheck = true, reason = reason, visitorData = seenVisitor.get(), poToken = seenPot.get()))
                                                return@evaluateJavascript
                                            }
                                            if ("age" in lower || "inappropriate" in lower) {
                                                result.complete(WebPlaybackResult(ageRestricted = true, reason = reason, visitorData = seenVisitor.get(), poToken = seenPot.get()))
                                                return@evaluateJavascript
                                            }
                                        }
                                        if (audio.startsWith("https://")) {
                                            fallbackResult.set(WebPlaybackResult(url = audio, hls = false, visitorData = seenVisitor.get(), poToken = seenPot.get()))
                                        } else if (hls.startsWith("https://")) {
                                            fallbackResult.set(WebPlaybackResult(url = hls, hls = true, visitorData = seenVisitor.get(), poToken = seenPot.get()))
                                        }
                                    }
                                }
                                delay(450)
                            }
                            if (!result.isCompleted) {
                                val fallback = fallbackResult.get()
                                if (fallback != null) {
                                    Log.w("RegaliaYT", "WebView poll ended with fallback video=$videoId hls=${fallback.hls}")
                                    result.complete(fallback)
                                } else {
                                    Log.w("RegaliaYT", "WebView poll exhausted video=$videoId")
                                    result.complete(null)
                                }
                            }
                        }
                        try {
                            result.await()
                        } finally {
                            poller.cancel()
                        }
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) {
                        runCatching {
                            webView.stopLoading()
                            webView.loadUrl("about:blank")
                            webView.destroy()
                        }
                    }
                }
            }
        }
    }
}
