package app.regalia.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal const val SPOTIFY_DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"

internal const val SPOTIFY_MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"

internal fun logSpotify(msg: String) {
    runCatching { android.util.Log.w("RegaliaSP", msg) }
}

data class SpotifyWebSession(
    val accessToken: String,
    val clientToken: String = "",
    val appPlatform: String = "",
    val expiresAtMs: Long = 0L,
    val cookies: String = ""
)

interface SpotifyAuth {
    val signedIn: Boolean
    val accessToken: String
    val clientToken: String
    val appPlatform: String
    val expiresAtMs: Long
    val displayName: String
    val userId: String
    val cookies: String
    fun saveSession(session: SpotifyWebSession)
    fun saveProfile(displayName: String, userId: String)
    fun clear()
}

object NoopSpotifyAuth : SpotifyAuth {
    override val signedIn: Boolean = false
    override val accessToken: String = ""
    override val clientToken: String = ""
    override val appPlatform: String = ""
    override val expiresAtMs: Long = 0L
    override val displayName: String = ""
    override val userId: String = ""
    override val cookies: String = ""
    override fun saveSession(session: SpotifyWebSession) = Unit
    override fun saveProfile(displayName: String, userId: String) = Unit
    override fun clear() = Unit
}

private fun parseSpotifyCookie(cookieHeader: String, name: String): String? {
    for (part in cookieHeader.split(';')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        if (part.substring(0, eq).trim() == name) {
            return part.substring(eq + 1).trim().takeIf { it.isNotEmpty() }
        }
    }
    return null
}

internal fun hasSpotifyAuthCookies(cookieHeader: String): Boolean =
    parseSpotifyCookie(cookieHeader, "sp_dc") != null

internal fun clearDomainCookies(domains: List<String>) {
    runCatching {
        val cm = CookieManager.getInstance()
        for (domain in domains) {
            val clean = domain.trim().removePrefix(".")
            if (clean.isEmpty()) continue
            val header = cm.getCookie("https://$clean").orEmpty()
            if (header.isBlank()) continue
            for (part in header.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                if (name.isEmpty()) continue
                cm.setCookie("https://$clean", "$name=; Max-Age=0; Path=/")
                cm.setCookie("https://$clean", "$name=; Max-Age=0; Path=/; Domain=$domain")
            }
        }
        cm.flush()
    }
}

class PrefsSpotifyAuth(context: Context) : SpotifyAuth {
    private val prefs by lazy { context.getSharedPreferences("spotify_auth", Context.MODE_PRIVATE) }

    override val accessToken: String
        get() = prefs.getString("access_token", "").orEmpty()

    override val clientToken: String
        get() = prefs.getString("client_token", "").orEmpty()

    override val appPlatform: String
        get() = prefs.getString("app_platform", "").orEmpty()

    override val expiresAtMs: Long
        get() = prefs.getLong("expires_at", 0L)

    override val displayName: String
        get() = prefs.getString("display_name", "").orEmpty()

    override val userId: String
        get() = prefs.getString("user_id", "").orEmpty()

    override val cookies: String
        get() = prefs.getString("cookies", "").orEmpty()

    override val signedIn: Boolean
        get() = hasSpotifyAuthCookies(cookies) ||
            (accessToken.isNotBlank() && (expiresAtMs == 0L || System.currentTimeMillis() < expiresAtMs))

    override fun saveSession(session: SpotifyWebSession) {
        val editor = prefs.edit()
        if (session.accessToken.isNotBlank()) {
            editor.putString("access_token", session.accessToken.trim())
            editor.putLong("expires_at", session.expiresAtMs)
        }
        if (session.clientToken.isNotBlank()) {
            editor.putString("client_token", session.clientToken.trim())
        }
        if (session.appPlatform.isNotBlank()) {
            editor.putString("app_platform", session.appPlatform.trim())
        }
        if (session.cookies.isNotBlank()) {
            editor.putString("cookies", session.cookies.trim())
        }
        editor.apply()
    }

    override fun saveProfile(displayName: String, userId: String) {
        prefs.edit()
            .putString("display_name", displayName.trim())
            .putString("user_id", userId.trim())
            .apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
        clearDomainCookies(listOf("open.spotify.com", "accounts.spotify.com", "spotify.com", ".spotify.com"))
    }
}

interface SpotifyTokenRefresher {
    suspend fun refresh(anonymous: Boolean = false): SpotifyWebSession?
}

object NoopSpotifyTokenRefresher : SpotifyTokenRefresher {
    override suspend fun refresh(anonymous: Boolean): SpotifyWebSession? = null
}

internal fun isSpotifyApiHost(host: String): Boolean {
    val lower = host.lowercase(Locale.ROOT)
    return lower == "api.spotify.com" ||
        lower == "api-partner.spotify.com" ||
        lower == "spclient.wg.spotify.com" ||
        lower.endsWith(".api.spotify.com") ||
        lower.endsWith(".wg.spotify.com")
}

internal fun extractSpotifySessionFromHeaders(
    headers: Map<String, String>,
    cookies: String,
    previousClientToken: String = "",
    previousAppPlatform: String = "",
    fallbackExpiresAtMs: Long = System.currentTimeMillis() + 50 * 60_000L
): SpotifyWebSession? {
    var authHeader = ""
    var clientToken = previousClientToken
    var appPlatform = previousAppPlatform
    for ((k, v) in headers) {
        when (k.lowercase(Locale.ROOT)) {
            "authorization" -> authHeader = v.trim()
            "client-token" -> if (v.isNotBlank()) clientToken = v.trim()
            "app-platform" -> if (v.isNotBlank()) appPlatform = v.trim()
        }
    }
    if (!authHeader.startsWith("Bearer ", ignoreCase = true)) return null
    val token = authHeader.substring(7).trim()
    if (token.length < 20) return null
    return SpotifyWebSession(
        accessToken = token,
        clientToken = clientToken,
        appPlatform = appPlatform,
        expiresAtMs = fallbackExpiresAtMs,
        cookies = cookies
    )
}

internal fun spotifyAuthHookJs(allowAnonymous: Boolean): String = """
(function() {
  try {
    if (window.__regaliaHooked) return;
    window.__regaliaHooked = true;
    var allowAnon = ${if (allowAnonymous) "true" else "false"};
    var state = { tok: '', ctok: '', plat: '', exp: 0 };
    function report() {
      try {
        if (state.tok && state.tok.length >= 20 && window.RegaliaSpotifyBridge && window.RegaliaSpotifyBridge.onAuth) {
          window.RegaliaSpotifyBridge.onAuth(state.tok, state.ctok || '', state.plat || '', Number(state.exp || 0));
        }
      } catch (e) {}
    }
    function inspectHeader(k, v) {
      if (!k || !v) return;
      var lk = String(k).toLowerCase();
      var sv = String(v).trim();
      if (lk === 'authorization' && sv.toLowerCase().indexOf('bearer ') === 0) {
        var t = sv.slice(7).trim();
        if (t.length >= 20) state.tok = t;
      } else if (lk === 'client-token' && sv) {
        state.ctok = sv;
      } else if (lk === 'app-platform' && sv) {
        state.plat = sv;
      }
    }
    function scanHeaders(h) {
      if (!h) return;
      try {
        if (typeof h.forEach === 'function') {
          h.forEach(function(v, k) { inspectHeader(k, v); });
        } else if (Array.isArray(h)) {
          for (var i = 0; i < h.length; i++) {
            if (h[i] && h[i].length >= 2) inspectHeader(h[i][0], h[i][1]);
          }
        } else if (typeof h === 'object') {
          var keys = Object.keys(h);
          for (var j = 0; j < keys.length; j++) inspectHeader(keys[j], h[keys[j]]);
        }
      } catch (e) {}
    }
    if (window.XMLHttpRequest && XMLHttpRequest.prototype) {
      var origSet = XMLHttpRequest.prototype.setRequestHeader;
      XMLHttpRequest.prototype.setRequestHeader = function(k, v) {
        try {
          inspectHeader(k, v);
          if (state.tok) report();
        } catch (e) {}
        return origSet.apply(this, arguments);
      };
    }
    if (typeof window.fetch === 'function') {
      var origFetch = window.fetch;
      window.fetch = function(input, init) {
        var reqUrl = '';
        try {
          reqUrl = typeof input === 'string' ? input : (input && input.url ? String(input.url) : '');
          var isSp = !reqUrl || reqUrl.charAt(0) === '/' || reqUrl.indexOf('spotify.com') >= 0;
          if (isSp) {
            if (input && input.headers) scanHeaders(input.headers);
            if (init && init.headers) scanHeaders(init.headers);
            if (state.tok) report();
          }
        } catch (e) {}
        var p = origFetch.apply(this, arguments);
        try {
          if (reqUrl && (reqUrl.indexOf('/api/token') >= 0 || reqUrl.indexOf('get_access_token') >= 0)) {
            p.then(function(res) {
              try {
                if (res && res.ok && res.clone) {
                  res.clone().json().then(function(data) {
                    try {
                      if (!data) return;
                      var tok = data.accessToken || '';
                      var exp = data.accessTokenExpirationTimestampMs || 0;
                      var isAnon = !!data.isAnonymous;
                      if (tok && tok.length >= 20 && (allowAnon || !isAnon)) {
                        state.tok = tok;
                        state.exp = exp;
                        report();
                      }
                    } catch (e) {}
                  }).catch(function() {});
                }
              } catch (e) {}
            }).catch(function() {});
          }
        } catch (e) {}
        return p;
      };
    }
  } catch (e) {}
})();
""".trimIndent()

class AndroidSpotifyTokenRefresher(private val context: Context) : SpotifyTokenRefresher {
    private val mutex = Mutex()

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun refresh(anonymous: Boolean): SpotifyWebSession? = mutex.withLock {
        withTimeoutOrNull(15_000L) {
            withContext(Dispatchers.Main) {
                val result = CompletableDeferred<SpotifyWebSession?>()
                val completed = AtomicBoolean(false)
                val seenClientToken = AtomicReference("")
                val seenPlatform = AtomicReference("")
                val webView = runCatching { WebView(context) }.getOrElse { return@withContext null }
                val cm = runCatching {
                    CookieManager.getInstance().also {
                        it.setAcceptCookie(true)
                        it.setAcceptThirdPartyCookies(webView, true)
                    }
                }.getOrNull()

                fun complete(session: SpotifyWebSession?) {
                    if (completed.compareAndSet(false, true)) {
                        if (session != null) runCatching { cm?.flush() }
                        result.complete(session)
                    }
                }

                try {
                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        databaseEnabled = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        mediaPlaybackRequiresUserGesture = false
                        userAgentString = SPOTIFY_DESKTOP_UA
                    }
                    webView.addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onAuth(token: String, clientToken: String, platform: String, expiresAtMs: Long) {
                            if (completed.get()) return
                            val cleanToken = token.trim()
                            if (cleanToken.length < 20) return
                            if (clientToken.isNotBlank()) seenClientToken.set(clientToken.trim())
                            if (platform.isNotBlank()) seenPlatform.set(platform.trim())
                            val cookie = runCatching { cm?.getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
                            if (!anonymous && !hasSpotifyAuthCookies(cookie)) return
                            val exp = if (expiresAtMs > 0L) expiresAtMs else System.currentTimeMillis() + 50 * 60_000L
                            logSpotify("refresher bridge captured clientTok=${seenClientToken.get().isNotEmpty()} anon=$anonymous")
                            complete(
                                SpotifyWebSession(
                                    accessToken = cleanToken,
                                    clientToken = seenClientToken.get(),
                                    appPlatform = seenPlatform.get(),
                                    expiresAtMs = exp,
                                    cookies = cookie
                                )
                            )
                        }
                    }, "RegaliaSpotifyBridge")
                    webView.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true
                    }
                    webView.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val scheme = request?.url?.scheme?.lowercase(Locale.ROOT).orEmpty()
                            return scheme != "https" && scheme != "http"
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            view?.evaluateJavascript(spotifyAuthHookJs(anonymous), null)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            view?.evaluateJavascript(spotifyAuthHookJs(anonymous), null)
                            val uri = runCatching { Uri.parse(url.orEmpty()) }.getOrNull()
                            val host = uri?.host.orEmpty()
                            logSpotify("refresher finished $host anon=$anonymous")
                            if (!anonymous && host.equals("accounts.spotify.com", true)) {
                                complete(null)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                logSpotify("refresher err code=${error?.errorCode} host=${request.url?.host}")
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val req = request ?: return null
                            val host = req.url?.host.orEmpty()
                            if (!completed.get() && isSpotifyApiHost(host)) {
                                val headers = req.requestHeaders.orEmpty()
                                for ((k, v) in headers) {
                                    when (k.lowercase(Locale.ROOT)) {
                                        "client-token" -> if (v.isNotBlank()) seenClientToken.set(v.trim())
                                        "app-platform" -> if (v.isNotBlank()) seenPlatform.set(v.trim())
                                    }
                                }
                                val cookie = runCatching { cm?.getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
                                if (anonymous || hasSpotifyAuthCookies(cookie)) {
                                    val session = extractSpotifySessionFromHeaders(
                                        headers = headers,
                                        cookies = cookie,
                                        previousClientToken = seenClientToken.get(),
                                        previousAppPlatform = seenPlatform.get()
                                    )
                                    if (session != null) {
                                        logSpotify("refresher header captured host=$host clientTok=${session.clientToken.isNotEmpty()}")
                                        complete(session)
                                    }
                                }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }
                    }
                    logSpotify("refresher loading open.spotify.com anon=$anonymous")
                    webView.layoutParams = ViewGroup.LayoutParams(1280, 800)
                    webView.measure(
                        View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
                    )
                    webView.layout(0, 0, 1280, 800)
                    webView.loadUrl("https://open.spotify.com/")
                    result.await()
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
