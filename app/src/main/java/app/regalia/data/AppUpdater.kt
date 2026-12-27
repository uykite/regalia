package app.regalia.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import app.regalia.BuildConfig
import app.regalia.R
import app.regalia.domain.json
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class AppRelease(
    val tag: String,
    val version: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val pageUrl: String,
    val sizeBytes: Long,
    val sha256: String? = null
)

enum class UpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    READY,
    ERROR
}

data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: AppRelease? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val apkPath: String? = null,
    val errorRes: Int? = null,
    val dismissedTag: String? = null,
    val pendingInstallAfterPermission: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

sealed interface InstallOutcome {
    data object Launched : InstallOutcome
    data object NeedsPermission : InstallOutcome
    data object MissingFile : InstallOutcome
    data object Failed : InstallOutcome
}

private val SHA256_DIGEST_REGEX = Regex("""(?i)^sha256:([0-9a-f]{64})$""")
private val SHA256_BODY_REGEX = Regex("""(?is)sha-?256[^0-9a-f]{0,24}([0-9a-f]{64})""")
private val SAFE_TAG_REGEX = Regex("""[^a-zA-Z0-9._-]""")
private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

internal fun normalizeVersion(raw: String): String {
    var s = raw.trim()
    if (s.startsWith('v') || s.startsWith('V')) s = s.substring(1)
    val plus = s.indexOf('+')
    if (plus >= 0) s = s.substring(0, plus)
    return s.trim()
}

internal fun compareVersions(a: String, b: String): Int {
    val normA = normalizeVersion(a)
    val normB = normalizeVersion(b)
    if (normA == normB) return 0

    val dashA = normA.indexOf('-')
    val dashB = normB.indexOf('-')
    val coreA = if (dashA >= 0) normA.substring(0, dashA) else normA
    val coreB = if (dashB >= 0) normB.substring(0, dashB) else normB
    val preA = if (dashA >= 0) normA.substring(dashA + 1) else ""
    val preB = if (dashB >= 0) normB.substring(dashB + 1) else ""

    val partsA = coreA.split('.').map { it.toIntOrNull() }
    val partsB = coreB.split('.').map { it.toIntOrNull() }
    val maxLen = maxOf(partsA.size, partsB.size)
    for (i in 0 until maxLen) {
        val pa = partsA.getOrNull(i) ?: 0
        val pb = partsB.getOrNull(i) ?: 0
        if (pa != pb) return pa.compareTo(pb)
    }

    if (preA.isEmpty() && preB.isNotEmpty()) return 1
    if (preA.isNotEmpty() && preB.isEmpty()) return -1
    if (preA.isNotEmpty() && preB.isNotEmpty()) {
        return preA.lowercase(Locale.ROOT).compareTo(preB.lowercase(Locale.ROOT))
    }
    return 0
}

internal fun isNewerVersion(candidate: String, current: String): Boolean =
    compareVersions(candidate, current) > 0

internal fun extractSha256(assetDigest: String?, releaseBody: String?): String? {
    assetDigest?.trim()?.let { digest ->
        SHA256_DIGEST_REGEX.matchEntire(digest)?.groupValues?.getOrNull(1)?.let {
            return it.lowercase(Locale.ROOT)
        }
    }
    releaseBody?.let { body ->
        SHA256_BODY_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
            return it.lowercase(Locale.ROOT)
        }
    }
    return null
}

private fun isTrustedGithubUrl(url: String): Boolean {
    val lower = url.trim().lowercase(Locale.ROOT)
    if (!lower.startsWith("https://")) return false
    val host = runCatching { java.net.URI(url.trim()).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
    return host == "github.com" ||
        host.endsWith(".github.com") ||
        host == "githubusercontent.com" ||
        host.endsWith(".githubusercontent.com")
}

internal fun parseLatestRelease(rawJson: String): AppRelease? {
    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    if (root["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
    if (root["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return null

    val tag = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    if (tag.isEmpty()) return null
    val version = normalizeVersion(tag)
    if (version.isEmpty()) return null

    val title = root["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Regalia $version" }
    val rawBody = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val notes = rawBody.trim().let { if (it.length > 2000) it.take(2000).trimEnd() + "…" else it }
    val pageUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

    val assets = root["assets"]?.jsonArray.orEmpty().mapNotNull { runCatching { it.jsonObject }.getOrNull() }
    val apkAssets = assets.filter { asset ->
        val name = asset["name"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        name.endsWith(".apk") && isTrustedGithubUrl(url)
    }
    val chosen = apkAssets.firstOrNull {
        it["name"]?.jsonPrimitive?.contentOrNull?.trim().equals("regalia.apk", ignoreCase = true)
    } ?: apkAssets.firstOrNull() ?: return null

    val apkUrl = chosen["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    if (!isTrustedGithubUrl(apkUrl)) return null
    val sizeBytes = chosen["size"]?.jsonPrimitive?.longOrNull ?: 0L
    val digest = chosen["digest"]?.jsonPrimitive?.contentOrNull
    val sha256 = extractSha256(digest, rawBody)

    return AppRelease(
        tag = tag,
        version = version,
        title = title,
        notes = notes,
        apkUrl = apkUrl,
        pageUrl = pageUrl,
        sizeBytes = sizeBytes,
        sha256 = sha256
    )
}

internal fun fileSha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(16 * 1024)
    FileInputStream(file).use { input ->
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            md.update(buf, 0, read)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

internal fun isValidApkFile(file: File, expectedSize: Long, expectedSha256: String?): Boolean {
    if (!file.isFile) return false
    val length = file.length()
    if (length <= 1024L) return false
    if (expectedSize > 0L && length != expectedSize) return false
    val magicOk = runCatching {
        val header = ByteArray(4)
        FileInputStream(file).use { input ->
            val read = input.read(header)
            read == 4 && header.contentEquals(ZIP_MAGIC)
        }
    }.getOrDefault(false)
    if (!magicOk) return false
    if (!expectedSha256.isNullOrBlank()) {
        val actual = runCatching { fileSha256(file) }.getOrNull() ?: return false
        if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) return false
    }
    return true
}

@Singleton
class AppUpdater internal constructor(
    private val context: Context,
    http: OkHttpClient,
    private val currentVersion: String,
    private val apiUrl: String,
    private val updatesDir: File,
    private val minAutoCheckIntervalMs: Long,
    private val clock: () -> Long
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        http: OkHttpClient
    ) : this(
        context = context,
        http = http,
        currentVersion = BuildConfig.VERSION_NAME,
        apiUrl = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest",
        updatesDir = File(context.cacheDir, "updates"),
        minAutoCheckIntervalMs = 30L * 60_000L,
        clock = System::currentTimeMillis
    )

    private val apiClient = http
    private val downloadClient = http.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    private val prefs = context.getSharedPreferences("app_updater", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private fun targetApkFile(tag: String): File {
        val safeTag = tag.replace(SAFE_TAG_REGEX, "_").ifBlank { "latest" }
        return File(updatesDir, "regalia-$safeTag.apk")
    }

    private fun cleanOldFiles(keep: File? = null) {
        if (!updatesDir.isDirectory) return
        updatesDir.listFiles()?.forEach { file ->
            if (keep == null || file.absolutePath != keep.absolutePath) {
                runCatching { file.delete() }
            }
        }
    }

    suspend fun checkForUpdate(manual: Boolean, autoDownload: Boolean): UpdateState = mutex.withLock {
        val existing = _state.value
        if (!manual) {
            val lastCheck = prefs.getLong("last_check_ms", 0L)
            val now = clock()
            val recentlyChecked = lastCheck > 0L && (now - lastCheck) in 0 until minAutoCheckIntervalMs
            if (recentlyChecked && existing.phase != UpdatePhase.READY && existing.phase != UpdatePhase.IDLE) {
                return@withLock existing
            }
            if (existing.phase == UpdatePhase.READY && existing.apkPath != null) {
                val apk = File(existing.apkPath)
                val rel = existing.release
                if (rel != null && isNewerVersion(rel.version, currentVersion) &&
                    isValidApkFile(apk, rel.sizeBytes, rel.sha256)
                ) {
                    return@withLock existing
                }
            }
            if (recentlyChecked) {
                return@withLock existing
            }
        }

        _state.update {
            it.copy(
                phase = UpdatePhase.CHECKING,
                errorRes = null
            )
        }

        val release = try {
            withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(apiUrl)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "Regalia/$currentVersion")
                    .build()
                val body = apiClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    response.body?.string().orEmpty()
                }
                prefs.edit().putLong("last_check_ms", clock()).apply()
                parseLatestRelease(body)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val next = if (manual) {
                UpdateState(phase = UpdatePhase.ERROR, errorRes = R.string.update_check_failed)
            } else {
                UpdateState(phase = UpdatePhase.IDLE)
            }
            _state.value = next
            return@withLock next
        }

        if (release != null && isNewerVersion(release.version, currentVersion)) {
            val target = targetApkFile(release.tag)
            val alreadyReady = withContext(Dispatchers.IO) {
                isValidApkFile(target, release.sizeBytes, release.sha256)
            }
            if (alreadyReady) {
                withContext(Dispatchers.IO) { cleanOldFiles(keep = target) }
                val next = UpdateState(
                    phase = UpdatePhase.READY,
                    release = release,
                    downloadedBytes = target.length(),
                    totalBytes = target.length(),
                    apkPath = target.absolutePath
                )
                _state.value = next
                return@withLock next
            }
            if (autoDownload) {
                return@withLock downloadReleaseLocked(release, manual)
            }
            val next = UpdateState(
                phase = UpdatePhase.AVAILABLE,
                release = release,
                totalBytes = release.sizeBytes
            )
            _state.value = next
            return@withLock next
        }

        withContext(Dispatchers.IO) { cleanOldFiles(keep = null) }
        val next = UpdateState(phase = if (manual) UpdatePhase.UP_TO_DATE else UpdatePhase.IDLE)
        _state.value = next
        return@withLock next
    }

    suspend fun downloadRelease(release: AppRelease): UpdateState = mutex.withLock {
        downloadReleaseLocked(release, manual = true)
    }

    private suspend fun downloadReleaseLocked(release: AppRelease, manual: Boolean): UpdateState {
        val target = targetApkFile(release.tag)
        val part = File(updatesDir, "${target.name}.part")
        _state.value = UpdateState(
            phase = UpdatePhase.DOWNLOADING,
            release = release,
            downloadedBytes = 0L,
            totalBytes = release.sizeBytes
        )
        return try {
            val downloadedSize = withContext(Dispatchers.IO) {
                if (!updatesDir.exists() && !updatesDir.mkdirs()) {
                    throw IOException("Cannot create updates directory")
                }
                if (part.exists()) part.delete()
                val request = Request.Builder()
                    .url(release.apkUrl)
                    .header("User-Agent", "Regalia/$currentVersion")
                    .build()
                downloadClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("Empty response body")
                    val contentLength = body.contentLength()
                    val total = when {
                        release.sizeBytes > 0L -> release.sizeBytes
                        contentLength > 0L -> contentLength
                        else -> 0L
                    }
                    var written = 0L
                    var lastEmitBytes = 0L
                    var lastEmitTime = 0L
                    val buf = ByteArray(16 * 1024)
                    body.byteStream().use { input ->
                        FileOutputStream(part).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                written += read
                                val now = System.nanoTime() / 1_000_000L
                                if (written - lastEmitBytes >= 131_072L || now - lastEmitTime >= 150L) {
                                    lastEmitBytes = written
                                    lastEmitTime = now
                                    _state.update {
                                        it.copy(downloadedBytes = written, totalBytes = total)
                                    }
                                }
                            }
                            output.flush()
                        }
                    }
                    if (!isValidApkFile(part, release.sizeBytes, release.sha256)) {
                        part.delete()
                        throw IOException("APK verification failed")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    cleanOldFiles(keep = target)
                    target.length()
                }
            }
            UpdateState(
                phase = UpdatePhase.READY,
                release = release,
                downloadedBytes = downloadedSize,
                totalBytes = downloadedSize,
                apkPath = target.absolutePath
            ).also { _state.value = it }
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { runCatching { part.delete() } }
            currentCoroutineContext().ensureActive()
            val next = if (manual) {
                UpdateState(
                    phase = UpdatePhase.ERROR,
                    release = release,
                    totalBytes = release.sizeBytes,
                    errorRes = R.string.update_download_failed
                )
            } else {
                UpdateState(
                    phase = UpdatePhase.AVAILABLE,
                    release = release,
                    totalBytes = release.sizeBytes
                )
            }
            _state.value = next
            next
        }
    }

    fun dismissPrompt(tag: String) {
        _state.update { it.copy(dismissedTag = tag) }
    }

    fun installApk(activityContext: Context): InstallOutcome {
        val current = _state.value
        val path = current.apkPath
        val rel = current.release
        if (path.isNullOrBlank()) {
            _state.update {
                if (rel != null) it.copy(phase = UpdatePhase.AVAILABLE, apkPath = null)
                else it.copy(phase = UpdatePhase.IDLE, apkPath = null)
            }
            return InstallOutcome.MissingFile
        }
        val apkFile = File(path)
        if (!apkFile.isFile || !isValidApkFile(apkFile, rel?.sizeBytes ?: 0L, rel?.sha256)) {
            runCatching { apkFile.delete() }
            _state.update {
                it.copy(
                    phase = if (rel != null) UpdatePhase.AVAILABLE else UpdatePhase.IDLE,
                    apkPath = null,
                    downloadedBytes = 0L,
                    pendingInstallAfterPermission = false
                )
            }
            return InstallOutcome.MissingFile
        }

        if (!activityContext.packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(pendingInstallAfterPermission = true) }
            return runCatching {
                val settingsIntent = Intent(
                    AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activityContext.packageName}")
                ).apply {
                    if (activityContext !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activityContext.startActivity(settingsIntent)
                InstallOutcome.NeedsPermission
            }.getOrElse {
                _state.update { it.copy(pendingInstallAfterPermission = false) }
                InstallOutcome.Failed
            }
        }

        _state.update { it.copy(pendingInstallAfterPermission = false) }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                activityContext,
                "${activityContext.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
            InstallOutcome.Launched
        }.getOrElse {
            InstallOutcome.Failed
        }
    }
}
