package app.regalia.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.regalia.domain.json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class JsSolveResult(
    val n: Map<String, String> = emptyMap(),
    val sig: Map<String, String> = emptyMap()
)

interface YoutubeJsSolver {
    fun solve(
        playerHash: String,
        playerJs: String,
        nChallenges: List<String> = emptyList(),
        sigChallenges: List<String> = emptyList()
    ): JsSolveResult
}

object NoopYoutubeJsSolver : YoutubeJsSolver {
    override fun solve(
        playerHash: String,
        playerJs: String,
        nChallenges: List<String>,
        sigChallenges: List<String>
    ): JsSolveResult = JsSolveResult()
}

private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun parseEjsSolverOutput(rawJson: String, requestTypes: List<String>): JsSolveResult {
    val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return JsSolveResult()
    if (root.str("type") != "result") {
        val err = root.str("error").ifBlank { rawJson.take(200) }
        runCatching { android.util.Log.w("RegaliaYT", "EJS top-level error: $err") }
        return JsSolveResult()
    }
    val responses = root["responses"] as? JsonArray ?: return JsSolveResult()
    val nMap = linkedMapOf<String, String>()
    val sigMap = linkedMapOf<String, String>()
    responses.forEachIndexed { index, element ->
        val obj = element as? JsonObject ?: return@forEachIndexed
        val kind = requestTypes.getOrNull(index) ?: return@forEachIndexed
        if (obj.str("type") != "result") {
            runCatching { android.util.Log.w("RegaliaYT", "EJS $kind error: ${obj.str("error").take(200)}") }
            return@forEachIndexed
        }
        val data = obj["data"] as? JsonObject ?: return@forEachIndexed
        val target = if (kind == "n") nMap else if (kind == "sig") sigMap else return@forEachIndexed
        data.forEach { (challenge, value) ->
            val solved = (value as? JsonPrimitive)?.contentOrNull
            if (!solved.isNullOrBlank()) target[challenge] = solved
        }
    }
    return JsSolveResult(n = nMap, sig = sigMap)
}

private val SOLVER_HTML = """
<!doctype html>
<html>
<head><meta charset="utf-8"></head>
<body>
<script src="https://solver.local/lib.js"></script>
<script>
function require(name) {
  var result = (lib && lib.lib ? lib.lib : lib)[name];
  if (!result) throw new Error("Missing library: " + name);
  return result;
}
if (typeof structuredClone !== "function") {
  function structuredClone(x) { return JSON.parse(JSON.stringify(x)); }
}
</script>
<script src="https://solver.local/core.js"></script>
<script>
window.__ytPlayerHash = "";
window.__ytPreprocessed = null;
window.__solve = function() {
  try {
    var hash = RegaliaSolver.getHash();
    var reqs = JSON.parse(RegaliaSolver.getRequests());
    var runner = (typeof jsc !== "undefined" && jsc.default) ? jsc.default : jsc;
    var input;
    if (window.__ytPreprocessed && window.__ytPlayerHash === hash) {
      input = { type: "preprocessed", preprocessed_player: window.__ytPreprocessed, requests: reqs };
    } else {
      var player = RegaliaSolver.getPlayer();
      if (!player) {
        RegaliaSolver.postResult(JSON.stringify({ type: "error", error: "missing player js" }));
        return;
      }
      input = { type: "player", player: player, requests: reqs, output_preprocessed: true };
    }
    var out = runner(input);
    if (out && out.preprocessed_player) {
      window.__ytPreprocessed = out.preprocessed_player;
      window.__ytPlayerHash = hash;
      delete out.preprocessed_player;
    }
    RegaliaSolver.postResult(JSON.stringify(out));
  } catch (e) {
    RegaliaSolver.postResult(JSON.stringify({ type: "error", error: String(e && e.message ? e.message : e) }));
  }
};
RegaliaSolver.onReady();
</script>
</body>
</html>
""".trimIndent()

class AndroidYoutubeJsSolver(private val context: Context) : YoutubeJsSolver {
    private val lock = ReentrantLock()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var webView: WebView? = null
    @Volatile private var readyLatch: CountDownLatch = CountDownLatch(1)
    @Volatile private var readyOk: Boolean = false
    @Volatile private var lastPreprocessedHash: String = ""

    @Volatile private var pendingHash: String = ""
    @Volatile private var pendingPlayer: String = ""
    @Volatile private var pendingRequests: String = "[]"
    @Volatile private var solveLatch: CountDownLatch = CountDownLatch(0)
    @Volatile private var solveOutput: String? = null

    private val bridge = object {
        @JavascriptInterface fun getHash(): String = pendingHash
        @JavascriptInterface fun getPlayer(): String = pendingPlayer
        @JavascriptInterface fun getRequests(): String = pendingRequests
        @JavascriptInterface fun onReady() {
            readyOk = true
            readyLatch.countDown()
        }
        @JavascriptInterface fun postResult(rawJson: String) {
            solveOutput = rawJson
            solveLatch.countDown()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView? {
        webView?.let { if (readyOk) return it }
        val latch = CountDownLatch(1)
        readyLatch = latch
        readyOk = false
        val initError = arrayOfNulls<Throwable>(1)
        mainHandler.post {
            try {
                webView?.let { old ->
                    runCatching {
                        old.stopLoading()
                        old.destroy()
                    }
                    webView = null
                }
                val view = WebView(context)
                view.settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = false
                    domStorageEnabled = false
                }
                view.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                        if (msg != null && msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            runCatching { android.util.Log.w("RegaliaYT", "EJS console error: ${msg.message()}") }
                        }
                        return true
                    }
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString().orEmpty()
                        val asset = when (reqUrl) {
                            "https://solver.local/lib.js" -> "yt.solver.lib.min.js"
                            "https://solver.local/core.js" -> "yt.solver.core.min.js"
                            else -> return WebResourceResponse(
                                "text/plain", "utf-8", ByteArrayInputStream(byteArrayOf())
                            )
                        }
                        return try {
                            WebResourceResponse(
                                "application/javascript",
                                "utf-8",
                                context.assets.open(asset)
                            )
                        } catch (e: Exception) {
                            runCatching { android.util.Log.w("RegaliaYT", "EJS asset open failed $asset: ${e.message}") }
                            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))
                        }
                    }
                }
                view.addJavascriptInterface(bridge, "RegaliaSolver")
                webView = view
                view.loadDataWithBaseURL("https://solver.local/", SOLVER_HTML, "text/html", "UTF-8", null)
            } catch (e: Throwable) {
                initError[0] = e
                latch.countDown()
            }
        }
        val awaited = latch.await(8, TimeUnit.SECONDS)
        if (!awaited || !readyOk || initError[0] != null) {
            runCatching {
                android.util.Log.w(
                    "RegaliaYT",
                    "EJS WebView init failed awaited=$awaited ready=$readyOk err=${initError[0]?.message}"
                )
            }
            return null
        }
        return webView
    }

    override fun solve(
        playerHash: String,
        playerJs: String,
        nChallenges: List<String>,
        sigChallenges: List<String>
    ): JsSolveResult {
        if (Looper.myLooper() == Looper.getMainLooper()) return JsSolveResult()
        val nClean = nChallenges.filter(String::isNotBlank).distinct()
        val sigClean = sigChallenges.filter(String::isNotBlank).distinct()
        if (nClean.isEmpty() && sigClean.isEmpty()) return JsSolveResult()
        if (playerHash.isBlank() || (lastPreprocessedHash != playerHash && playerJs.isBlank())) return JsSolveResult()

        return lock.withLock {
            val view = ensureWebView() ?: return@withLock JsSolveResult()
            val types = mutableListOf<String>()
            val requestsJson = buildJsonArray {
                if (nClean.isNotEmpty()) {
                    types += "n"
                    add(buildJsonObject {
                        put("type", "n")
                        put("challenges", buildJsonArray { nClean.forEach { add(JsonPrimitive(it)) } })
                    })
                }
                if (sigClean.isNotEmpty()) {
                    types += "sig"
                    add(buildJsonObject {
                        put("type", "sig")
                        put("challenges", buildJsonArray { sigClean.forEach { add(JsonPrimitive(it)) } })
                    })
                }
            }.toString()

            val latch = CountDownLatch(1)
            pendingHash = playerHash
            pendingPlayer = if (lastPreprocessedHash == playerHash) "" else playerJs
            pendingRequests = requestsJson
            solveOutput = null
            solveLatch = latch
            try {
                mainHandler.post {
                    runCatching { view.evaluateJavascript("window.__solve()", null) }.onFailure {
                        solveOutput = """{"type":"error","error":"${it.message.orEmpty()}"}"""
                        latch.countDown()
                    }
                }
                if (!latch.await(15, TimeUnit.SECONDS)) {
                    runCatching { android.util.Log.w("RegaliaYT", "EJS solve timeout hash=$playerHash") }
                    return@withLock JsSolveResult()
                }
                val raw = solveOutput ?: return@withLock JsSolveResult()
                val parsed = parseEjsSolverOutput(raw, types)
                if (parsed.n.isNotEmpty() || parsed.sig.isNotEmpty()) {
                    lastPreprocessedHash = playerHash
                }
                parsed
            } finally {
                pendingPlayer = ""
            }
        }
    }
}
