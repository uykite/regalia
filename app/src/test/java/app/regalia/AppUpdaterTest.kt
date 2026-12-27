package app.regalia

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.AppUpdater
import app.regalia.data.UpdatePhase
import app.regalia.data.compareVersions
import app.regalia.data.isNewerVersion
import app.regalia.data.parseLatestRelease
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppUpdaterTest {
    private lateinit var context: Application
    private lateinit var updatesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("app_updater", Context.MODE_PRIVATE).edit().clear().commit()
        updatesDir = File(context.cacheDir, "updater-test").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun fakeApkBytes(size: Int = 4096): ByteArray = ByteArray(size) { i ->
        when (i) {
            0 -> 0x50
            1 -> 0x4B
            2 -> 0x03
            3 -> 0x04
            else -> (i * 31).toByte()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun releaseJson(
        tag: String = "v1.2",
        draft: Boolean = false,
        prerelease: Boolean = false,
        assetName: String = "regalia.apk",
        assetUrl: String = "https://github.com/uykite/regalia/releases/download/$tag/$assetName",
        size: Int = 4096,
        digest: String? = null,
        body: String = "Release notes"
    ): String {
        val digestField = if (digest != null) ""","digest":"$digest"""" else ""
        return """
            {
              "tag_name": "$tag",
              "name": "Regalia ${tag.removePrefix("v")}",
              "draft": $draft,
              "prerelease": $prerelease,
              "html_url": "https://github.com/uykite/regalia/releases/tag/$tag",
              "body": "$body",
              "assets": [
                {
                  "name": "notes.txt",
                  "size": 120,
                  "browser_download_url": "https://github.com/uykite/regalia/releases/download/$tag/notes.txt"
                },
                {
                  "name": "$assetName",
                  "size": $size,
                  "browser_download_url": "$assetUrl"$digestField
                }
              ]
            }
        """.trimIndent()
    }

    private fun response(req: okhttp3.Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun binaryResponse(req: okhttp3.Request, bytes: ByteArray): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody("application/vnd.android.package-archive".toMediaType()))
            .build()

    @Test
    fun comparesSemanticVersionsCorrectly() {
        assertTrue(isNewerVersion("1.2", "1.1"))
        assertTrue(isNewerVersion("v1.10", "1.2"))
        assertTrue(isNewerVersion("1.2.1", "1.2"))
        assertEquals(0, compareVersions("v1.2", "1.2"))
        assertTrue(isNewerVersion("1.2", "1.2-beta"))
        assertFalse(isNewerVersion("1.1", "1.2"))
        assertFalse(isNewerVersion("1.2", "1.2"))
    }

    @Test
    fun parsesReleaseDigestAndFallbackBodySha256() {
        val hash = "a".repeat(64)
        val parsed = parseLatestRelease(releaseJson(tag = "v1.3", digest = "sha256:$hash"))
        assertNotNull(parsed)
        assertEquals("1.3", parsed?.version)
        assertEquals("regalia.apk", parsed?.apkUrl?.substringAfterLast('/'))
        assertEquals(hash, parsed?.sha256)

        val fallback = parseLatestRelease(
            releaseJson(tag = "v1.3", digest = null, body = "**SHA-256** `${hash.uppercase()}`")
        )
        assertEquals(hash, fallback?.sha256)
    }

    @Test
    fun rejectsDraftPrereleaseAndUntrustedUrls() {
        assertNull(parseLatestRelease(releaseJson(draft = true)))
        assertNull(parseLatestRelease(releaseJson(prerelease = true)))
        assertNull(parseLatestRelease(releaseJson(assetUrl = "http://github.com/uykite/regalia/releases/download/v1.2/regalia.apk")))
        assertNull(parseLatestRelease(releaseJson(assetUrl = "https://evil.example.com/regalia.apk")))
    }

    @Test
    fun autoDownloadVerifiesSha256AndCleansStaleFiles() = runBlocking {
        val stale = File(updatesDir, "regalia-v1.0.apk").apply { writeBytes(fakeApkBytes(2048)) }
        val apkBytes = fakeApkBytes(4096)
        val hash = sha256Hex(apkBytes)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host == "api.github.com") {
                response(req, releaseJson(tag = "v1.3", size = apkBytes.size, digest = "sha256:$hash"))
            } else {
                binaryResponse(req, apkBytes)
            }
        }.build()

        val updater = AppUpdater(
            context = context,
            http = client,
            currentVersion = "1.2",
            apiUrl = "https://api.github.com/repos/uykite/regalia/releases/latest",
            updatesDir = updatesDir,
            minAutoCheckIntervalMs = 30L * 60_000L,
            clock = { 10_000L }
        )

        val result = updater.checkForUpdate(manual = false, autoDownload = true)
        assertEquals(UpdatePhase.READY, result.phase)
        assertNotNull(result.apkPath)
        assertTrue(File(result.apkPath!!).isFile)
        assertFalse(stale.exists())
    }

    @Test
    fun corruptedDownloadDeletesPartAndDoesNotBecomeReady() = runBlocking {
        val apkBytes = fakeApkBytes(4096)
        val wrongHash = "0".repeat(64)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host == "api.github.com") {
                response(req, releaseJson(tag = "v1.3", size = apkBytes.size, digest = "sha256:$wrongHash"))
            } else {
                binaryResponse(req, apkBytes)
            }
        }.build()

        val updater = AppUpdater(
            context = context,
            http = client,
            currentVersion = "1.2",
            apiUrl = "https://api.github.com/repos/uykite/regalia/releases/latest",
            updatesDir = updatesDir,
            minAutoCheckIntervalMs = 0L,
            clock = { 10_000L }
        )

        val result = updater.checkForUpdate(manual = true, autoDownload = true)
        assertEquals(UpdatePhase.ERROR, result.phase)
        assertNull(result.apkPath)
        assertTrue(updatesDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun upToDateCleansStaleApkAndRespectsManualFlag() = runBlocking {
        val stale = File(updatesDir, "regalia-v1.1.apk").apply { writeBytes(fakeApkBytes(2048)) }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            response(chain.request(), releaseJson(tag = "v1.2"))
        }.build()

        val updater = AppUpdater(
            context = context,
            http = client,
            currentVersion = "1.2",
            apiUrl = "https://api.github.com/repos/uykite/regalia/releases/latest",
            updatesDir = updatesDir,
            minAutoCheckIntervalMs = 0L,
            clock = { 10_000L }
        )

        val bg = updater.checkForUpdate(manual = false, autoDownload = true)
        assertEquals(UpdatePhase.IDLE, bg.phase)
        assertFalse(stale.exists())

        val manual = updater.checkForUpdate(manual = true, autoDownload = true)
        assertEquals(UpdatePhase.UP_TO_DATE, manual.phase)
    }

    @Test
    fun autoDownloadDisabledStopsAtAvailable() = runBlocking {
        var apkRequested = false
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host == "api.github.com") {
                response(req, releaseJson(tag = "v1.3"))
            } else {
                apkRequested = true
                binaryResponse(req, fakeApkBytes(4096))
            }
        }.build()

        val updater = AppUpdater(
            context = context,
            http = client,
            currentVersion = "1.2",
            apiUrl = "https://api.github.com/repos/uykite/regalia/releases/latest",
            updatesDir = updatesDir,
            minAutoCheckIntervalMs = 0L,
            clock = { 10_000L }
        )

        val result = updater.checkForUpdate(manual = false, autoDownload = false)
        assertEquals(UpdatePhase.AVAILABLE, result.phase)
        assertFalse(apkRequested)
    }
}
