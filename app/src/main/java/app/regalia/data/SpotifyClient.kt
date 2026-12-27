package app.regalia.data

import app.regalia.domain.SpotifyPlaylistSummary
import app.regalia.domain.SpotifyProfile
import app.regalia.domain.SpotifyTrackItem
import app.regalia.domain.SpotifyTracksPage
import app.regalia.domain.isSpotifyShortLink
import app.regalia.domain.json
import app.regalia.domain.parseSpotifyPlaylistId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

class SpotifyAuthExpiredException(message: String = "Spotify session expired") : IOException(message)
private class SpotifyHttpException(val code: Int, message: String = "Spotify HTTP $code") : IOException(message)

private fun JsonObject.str(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.bool(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.int(key: String): Int = (get(key) as? JsonPrimitive)?.intOrNull ?: 0
private fun JsonObject.long(key: String): Long = (get(key) as? JsonPrimitive)?.longOrNull ?: 0L
private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
private fun JsonObject.arr(key: String): List<JsonElement> = (get(key) as? JsonArray).orEmpty()

private fun bestSpotifyArt(obj: JsonObject?): String {
    val images = obj?.arr("images").orEmpty().filterIsInstance<JsonObject>()
        .filter { it.str("url").startsWith("https://") }
    return images.maxByOrNull { it.int("width") }?.str("url").orEmpty()
}

private fun parseAddedAt(raw: String): Long =
    if (raw.isBlank()) 0L else runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)

private val nextDataRegex = Regex(
    """<script[^>]*id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
)

internal fun parseSpotifyEmbedPlaylist(html: String, playlistId: String): SpotifyTracksPage? {
    val raw = nextDataRegex.find(html)?.groupValues?.get(1)?.trim() ?: return null
    val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
    val entity = root.obj("props")?.obj("pageProps")?.obj("state")?.obj("data")?.obj("entity") ?: return null
    val title = entity.str("name").ifBlank { entity.str("title") }.ifBlank { "Spotify" }
    val trackList = entity.arr("trackList").filterIsInstance<JsonObject>()
    if (trackList.isEmpty()) return null
    var skipped = 0
    val items = mutableListOf<SpotifyTrackItem>()
    for (entry in trackList) {
        val uri = entry.str("uri")
        val entityType = entry.str("entityType")
        if (entityType.isNotBlank() && !entityType.equals("track", true)) {
            skipped++
            continue
        }
        if (uri.isNotBlank() && !uri.startsWith("spotify:track:", true)) {
            skipped++
            continue
        }
        val id = uri.substringAfter("spotify:track:", "").ifBlank { entry.str("uid") }
        val name = entry.str("title").ifBlank { entry.str("name") }.trim()
        if (id.isBlank() || name.isBlank()) {
            skipped++
            continue
        }
        val subtitle = entry.str("subtitle").replace('\u00A0', ' ').trim()
        val artists = subtitle.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        items += SpotifyTrackItem(
            spotifyId = id,
            title = name,
            artist = artists.firstOrNull().orEmpty(),
            allArtists = artists,
            durationMs = entry.long("duration").coerceAtLeast(0L)
        )
    }
    return SpotifyTracksPage(title = title, tracks = items, skippedCount = skipped)
}

@Singleton
class SpotifyClient @Inject constructor(
    private val http: OkHttpClient,
    private val auth: SpotifyAuth,
    private val refresher: SpotifyTokenRefresher
) {
    @Volatile private var anonToken: String = ""
    @Volatile private var anonExpiresAt: Long = 0L
    @Volatile private var anonClientToken: String = ""
    @Volatile private var anonPlatform: String = ""

    private val pathfinderHashes = mutableMapOf(
        "profileAttributes" to "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0",
        "libraryV3" to "83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c",
        "fetchLibraryTracks" to "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240",
        "fetchPlaylist" to "9d10e82a075b6d371a5a8161fc8b1b802ca55971d52bb79d127a0251a432c57e"
    )
    private val jsonMediaType = "application/json;charset=UTF-8".toMediaType()
    private val webPlayerJsRegex = Regex("""https://open\.spotifycdn\.com/cdn/build/web-player/web-player\.[a-f0-9]+\.js""")

    private fun hashFor(operationName: String): String =
        synchronized(pathfinderHashes) { pathfinderHashes[operationName].orEmpty() }

    private data class Reply(val code: Int, val body: String, val retryAfter: String?, val url: String) {
        val isSuccessful get() = code in 200..299
    }

    // Keep cancellation attached through the entire body read. Release the socket before
    // backing off on 429 or starting another request after a 401.
    private suspend fun request(request: Request, readBody: Boolean = true): Reply = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching {
                call.execute().use { r ->
                    val body = if (readBody && r.isSuccessful) r.body?.string().orEmpty() else ""
                    Reply(r.code, body, r.header("Retry-After"), r.request.url.toString())
                }
            })
        }
    }

    private suspend fun refreshPathfinderHashes(): Boolean {
        return runCatching {
            val htmlReq = Request.Builder()
                .url("https://open.spotify.com/")
                .header("User-Agent", SPOTIFY_DESKTOP_UA)
                .build()
            val html = request(htmlReq).body
            val bundleUrl = webPlayerJsRegex.find(html)?.value ?: return false
            val jsReq = Request.Builder()
                .url(bundleUrl)
                .header("User-Agent", SPOTIFY_DESKTOP_UA)
                .build()
            val js = request(jsReq).body
            if (js.isBlank()) return false
            var updated = false
            val ops = listOf("profileAttributes", "libraryV3", "fetchLibraryTracks", "fetchPlaylist")
            synchronized(pathfinderHashes) {
                for (op in ops) {
                    val match = Regex(""""$op","query","([a-f0-9]{64})"""").find(js)
                    if (match != null) {
                        pathfinderHashes[op] = match.groupValues[1]
                        updated = true
                    }
                }
            }
            logSpotify("pathfinder hashes refreshed=$updated")
            updated
        }.getOrDefault(false)
    }

    private suspend fun pathfinderPost(
        operationName: String,
        variables: JsonObject,
        anonymousAllowed: Boolean = false
    ): JsonObject = withContext(Dispatchers.IO) {
        var retriedAuth = false
        var retriedHash = false
        var rateRetries = 0
        while (true) {
            coroutineContext.ensureActive()
            val (token, clientToken, platform) = ensureToken(anonymousAllowed)
            val hash = hashFor(operationName)
            if (hash.isBlank()) throw IOException("Missing Pathfinder hash for $operationName")
            val payload = buildJsonObject {
                put("operationName", operationName)
                put("variables", variables)
                put("extensions", buildJsonObject {
                    put("persistedQuery", buildJsonObject {
                        put("version", 1)
                        put("sha256Hash", hash)
                    })
                })
            }.toString()
            val reqBuilder = Request.Builder()
                .url("https://api-partner.spotify.com/pathfinder/v2/query")
                .post(payload.toRequestBody(jsonMediaType))
                .header("Authorization", "Bearer $token")
                .header("app-platform", platform.ifBlank { "WebPlayer" })
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", SPOTIFY_DESKTOP_UA)
            if (clientToken.isNotBlank()) reqBuilder.header("client-token", clientToken)

            request(reqBuilder.build()).let { r ->
                when {
                    r.isSuccessful -> {
                        val root = json.parseToJsonElement(r.body) as? JsonObject
                            ?: throw IOException("Invalid Pathfinder response")
                        val errors = root.arr("errors").filterIsInstance<JsonObject>()
                        if (errors.isNotEmpty()) {
                            val message = errors.first().str("message")
                            if (!retriedHash && message.contains("PersistedQueryNotFound", ignoreCase = true)) {
                                logSpotify("pathfinder $operationName -> PersistedQueryNotFound (refreshing hashes)")
                                retriedHash = true
                                if (!refreshPathfinderHashes()) throw IOException("Pathfinder hash refresh failed")
                                return@let
                            }
                            logSpotify("pathfinder $operationName -> GraphQL error")
                            if (root.obj("data") == null) throw IOException("Pathfinder error for $operationName")
                        }
                        return@withContext root
                    }
                    r.code == 401 && !retriedAuth -> {
                        logSpotify("pathfinder $operationName -> HTTP 401 (refreshing)")
                        retriedAuth = true
                        ensureToken(anonymousAllowed, forceRefresh = true)
                    }
                    r.code == 401 -> throw SpotifyAuthExpiredException()
                    r.code == 429 && rateRetries < 2 -> {
                        rateRetries++
                        val waitSec = r.retryAfter?.toLongOrNull()?.coerceIn(1L, 15L) ?: 2L
                        logSpotify("pathfinder $operationName -> HTTP 429 retry in ${waitSec}s")
                        delay(waitSec * 1000L)
                    }
                    else -> {
                        logSpotify("pathfinder $operationName -> HTTP ${r.code}")
                        throw SpotifyHttpException(r.code)
                    }
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IOException("Unreachable")
    }

    private fun tokenFresh(token: String, expiresAtMs: Long): Boolean =
        token.isNotBlank() && (expiresAtMs == 0L || System.currentTimeMillis() + 60_000L < expiresAtMs)

    private suspend fun ensureToken(anonymousAllowed: Boolean, forceRefresh: Boolean = false): Triple<String, String, String> {
        if (!forceRefresh) {
            if (tokenFresh(auth.accessToken, auth.expiresAtMs)) {
                return Triple(auth.accessToken, auth.clientToken, auth.appPlatform)
            }
            if (anonymousAllowed && !auth.signedIn && tokenFresh(anonToken, anonExpiresAt)) {
                return Triple(anonToken, anonClientToken, anonPlatform)
            }
        }
        val useAnon = anonymousAllowed && !auth.signedIn
        val refreshed = refresher.refresh(anonymous = useAnon)
        coroutineContext.ensureActive()
        if (refreshed != null && refreshed.accessToken.isNotBlank()) {
            if (useAnon) {
                anonToken = refreshed.accessToken
                anonExpiresAt = refreshed.expiresAtMs
                anonClientToken = refreshed.clientToken
                anonPlatform = refreshed.appPlatform
            } else {
                auth.saveSession(refreshed)
            }
            return Triple(refreshed.accessToken, refreshed.clientToken, refreshed.appPlatform)
        }
        throw SpotifyAuthExpiredException()
    }

    private suspend fun apiGet(url: String, anonymousAllowed: Boolean = false): JsonObject = withContext(Dispatchers.IO) {
        var retriedAuth = false
        var stripExtraHeaders = false
        var rateRetries = 0
        while (true) {
            coroutineContext.ensureActive()
            val (token, clientToken, platform) = ensureToken(anonymousAllowed)
            val includeExtras = !stripExtraHeaders && (clientToken.isNotBlank() || platform.isNotBlank())
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", SPOTIFY_DESKTOP_UA)
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
            if (!stripExtraHeaders) {
                if (clientToken.isNotBlank()) reqBuilder.header("client-token", clientToken)
                if (platform.isNotBlank()) reqBuilder.header("app-platform", platform)
            }

            val req = reqBuilder.build()
            request(req).let { r ->
                when {
                    r.isSuccessful -> {
                        return@withContext json.parseToJsonElement(r.body) as? JsonObject
                            ?: throw IOException("Invalid Spotify response")
                    }
                    r.code == 401 && !retriedAuth -> {
                        logSpotify("apiGet -> HTTP 401 (refreshing)")
                        retriedAuth = true
                        ensureToken(anonymousAllowed, forceRefresh = true)
                    }
                    r.code == 401 -> {
                        throw SpotifyAuthExpiredException()
                    }
                    r.code in listOf(400, 403) && includeExtras -> {
                        logSpotify("apiGet -> HTTP ${r.code} (retrying without extra headers)")
                        stripExtraHeaders = true
                    }
                    r.code == 429 && rateRetries < 2 -> {
                        rateRetries++
                        val waitSec = r.retryAfter?.toLongOrNull()?.coerceIn(1L, 15L) ?: 2L
                        logSpotify("apiGet -> HTTP 429 retry in ${waitSec}s")
                        delay(waitSec * 1000L)
                    }
                    else -> {
                        logSpotify("apiGet -> HTTP ${r.code}")
                        throw SpotifyHttpException(r.code)
                    }
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IOException("Unreachable")
    }

    private suspend fun apiPages(
        first: String,
        anonymousAllowed: Boolean = false,
        consume: (JsonObject) -> Boolean
    ) {
        val visited = mutableSetOf<String>()
        var url = first
        while (url.isNotBlank()) {
            coroutineContext.ensureActive()
            if (!url.startsWith("https://api.spotify.com/v1/") || !visited.add(url))
                throw IOException("Invalid or repeated Spotify page")
            val page = apiGet(url, anonymousAllowed)
            if (page["items"] !is JsonArray) throw IOException("Missing Spotify items")
            if (!consume(page)) break
            url = page.str("next")
        }
    }

    private fun parseTrackEntry(entry: JsonObject, fallbackAddedAt: Long = 0L): SpotifyTrackItem? {
        if (entry.bool("is_local")) return null
        val track = entry.obj("track") ?: entry.obj("item") ?: return null
        if (track.bool("is_local")) return null
        val type = track.str("type")
        if (type.isNotBlank() && !type.equals("track", true)) return null
        val id = track.str("id").trim()
        val name = track.str("name").trim()
        if (id.isBlank() || name.isBlank()) return null
        val artists = track.arr("artists").filterIsInstance<JsonObject>()
            .map { it.str("name").trim() }
            .filter { it.isNotEmpty() }
        val album = track.obj("album")
        val isrc = track.obj("external_ids")?.str("isrc").orEmpty().trim()
        val addedAt = parseAddedAt(entry.str("added_at")).takeIf { it > 0L } ?: fallbackAddedAt
        return SpotifyTrackItem(
            spotifyId = id,
            title = name,
            artist = artists.firstOrNull().orEmpty(),
            allArtists = artists,
            album = album?.str("name").orEmpty().trim(),
            durationMs = track.long("duration_ms").coerceAtLeast(0L),
            isrc = isrc,
            art = bestSpotifyArt(album),
            addedAtMs = addedAt
        )
    }

    private suspend fun pathfinderLibraryOverview(): Pair<SpotifyProfile, List<SpotifyPlaylistSummary>> {
        val profileResp = pathfinderPost("profileAttributes", buildJsonObject {})
        val profileObj = profileResp.obj("data")?.obj("me")?.obj("profile")
            ?: throw IOException("Missing profile in Pathfinder response")
        val userId = profileObj.str("username").ifBlank { profileObj.str("uri").substringAfterLast(':') }
        val displayName = profileObj.str("name").ifBlank { userId }
        val profile = SpotifyProfile(userId, displayName)
        auth.saveProfile(displayName, userId)
        logSpotify("pathfinder profileAttributes ok")

        var likedTotal = 0
        val playlists = mutableListOf<SpotifyPlaylistSummary>()
        val seen = mutableSetOf<String>()
        var offset = 0
        val limit = 100
        while (playlists.size < 2000) {
            coroutineContext.ensureActive()
            val vars = buildJsonObject {
                put("filters", buildJsonArray { add(JsonPrimitive("Playlists")) })
                put("order", JsonNull)
                put("textFilter", "")
                put("features", buildJsonArray { add(JsonPrimitive("LIKED_SONGS")) })
                put("limit", limit)
                put("offset", offset)
                put("flatten", true)
                put("expandedFolders", buildJsonArray {})
                put("folderUri", JsonNull)
                put("includeFoldersWhenFlattening", false)
            }
            val resp = pathfinderPost("libraryV3", vars)
            val lib = resp.obj("data")?.obj("me")?.obj("libraryV3")
                ?: throw IOException("Missing libraryV3 in Pathfinder response")
            val totalCount = lib.int("totalCount")
            val rawItems = lib.arr("items")
            if (rawItems.isEmpty()) break

            for (entry in rawItems.filterIsInstance<JsonObject>()) {
                val itemObj = entry.obj("item") ?: continue
                val wrapperType = itemObj.str("__typename")
                val data = itemObj.obj("data") ?: continue
                val dataType = data.str("__typename")
                if (wrapperType == "LibraryPseudoPlaylistResponseWrapper" && dataType == "PseudoPlaylist") {
                    likedTotal = data.int("count").coerceAtLeast(0)
                    continue
                }
                if (wrapperType == "PlaylistResponseWrapper" && dataType == "Playlist") {
                    val uri = data.str("uri").ifBlank { itemObj.str("_uri") }
                    if (!uri.startsWith("spotify:playlist:")) continue
                    val id = uri.substringAfter("spotify:playlist:").trim()
                    val name = data.str("name").trim()
                    if (id.isBlank() || name.isBlank() || !seen.add(id)) continue
                    val ownerData = data.obj("ownerV2")?.obj("data")
                    val owner = ownerData?.let {
                        it.str("name").ifBlank { it.str("username") }
                    }.orEmpty()
                    val firstImg = data.obj("images")?.arr("items")
                        ?.filterIsInstance<JsonObject>()
                        ?.firstOrNull()
                        ?.arr("sources")
                        ?.filterIsInstance<JsonObject>()
                        ?.firstOrNull { it.str("url").startsWith("https://") }
                        ?.str("url").orEmpty()
                    playlists += SpotifyPlaylistSummary(
                        id = id,
                        name = name,
                        owner = owner,
                        trackCount = -1,
                        art = firstImg
                    )
                }
            }
            offset += rawItems.size
            if (offset >= totalCount) break
        }

        if (likedTotal == 0) {
            val likedProbe = runCatching {
                pathfinderPost("fetchLibraryTracks", buildJsonObject {
                    put("offset", 0)
                    put("limit", 1)
                })
            }.onFailure {
                if (it is CancellationException || it is SpotifyAuthExpiredException) throw it
            }.getOrNull()
            likedTotal = likedProbe?.obj("data")?.obj("me")?.obj("library")?.obj("tracks")?.int("totalCount") ?: 0
        }

        val items = buildList {
            add(
                SpotifyPlaylistSummary(
                    id = "liked",
                    name = "",
                    owner = displayName,
                    trackCount = likedTotal,
                    isLiked = true
                )
            )
            addAll(playlists)
        }
        logSpotify("pathfinder overview loaded liked=$likedTotal playlists=${playlists.size}")
        return profile to items
    }

    private suspend fun pathfinderLikedTracks(): SpotifyTracksPage {
        val tracks = mutableListOf<SpotifyTrackItem>()
        var skipped = 0
        var offset = 0
        val limit = 50
        while (true) {
            coroutineContext.ensureActive()
            val resp = pathfinderPost("fetchLibraryTracks", buildJsonObject {
                put("offset", offset)
                put("limit", limit)
            })
            val page = resp.obj("data")?.obj("me")?.obj("library")?.obj("tracks")
                ?: throw IOException("Missing tracks in fetchLibraryTracks response")
            val totalCount = page.int("totalCount")
            val rawItems = page.arr("items")
            if (rawItems.isEmpty()) break

            for (entry in rawItems) {
                if (entry !is JsonObject) { skipped++; continue }
                val addedAt = parseAddedAt(entry.obj("addedAt")?.str("isoString").orEmpty())
                val trackObj = entry.obj("track")
                val uri = trackObj?.str("_uri").orEmpty()
                val data = trackObj?.obj("data")
                if (data == null || data.str("__typename") != "Track" || !uri.startsWith("spotify:track:")) {
                    skipped++
                    continue
                }
                val id = uri.substringAfter("spotify:track:").trim()
                val name = data.str("name").trim()
                if (id.isBlank() || name.isBlank()) {
                    skipped++
                    continue
                }
                val artists = data.obj("artists")?.arr("items")
                    ?.filterIsInstance<JsonObject>()
                    ?.mapNotNull { it.obj("profile")?.str("name")?.trim()?.takeIf(String::isNotEmpty) }
                    .orEmpty()
                val albumObj = data.obj("albumOfTrack")
                val art = albumObj?.obj("coverArt")?.arr("sources")
                    ?.filterIsInstance<JsonObject>()
                    ?.firstOrNull { it.str("url").startsWith("https://") }
                    ?.str("url").orEmpty()
                val durationMs = data.obj("duration")?.long("totalMilliseconds")?.coerceAtLeast(0L) ?: 0L
                tracks += SpotifyTrackItem(
                    spotifyId = id,
                    title = name,
                    artist = artists.firstOrNull().orEmpty(),
                    allArtists = artists,
                    album = albumObj?.str("name").orEmpty().trim(),
                    durationMs = durationMs,
                    art = art,
                    addedAtMs = addedAt
                )
            }
            offset += rawItems.size
            if (offset >= totalCount) break
        }
        logSpotify("pathfinder liked loaded=${tracks.size} skipped=$skipped")
        return SpotifyTracksPage(title = "", tracks = tracks, skippedCount = skipped)
    }

    private suspend fun pathfinderPlaylistTracks(playlistId: String, publicFallback: Boolean): SpotifyTracksPage {
        var title = "Spotify"
        val tracks = mutableListOf<SpotifyTrackItem>()
        var skipped = 0
        var offset = 0
        val limit = 100
        while (true) {
            coroutineContext.ensureActive()
            val resp = pathfinderPost("fetchPlaylist", buildJsonObject {
                put("uri", "spotify:playlist:$playlistId")
                put("offset", offset)
                put("limit", limit)
                put("enableWatchFeedEntrypoint", false)
            }, anonymousAllowed = publicFallback)
            val playlist = resp.obj("data")?.obj("playlistV2")
                ?: throw IOException("Missing playlistV2 in fetchPlaylist response")
            if (playlist.str("__typename") != "Playlist") {
                throw IOException("Unexpected playlistV2 type: ${playlist.str("__typename")}")
            }
            if (offset == 0) {
                title = playlist.str("name").trim().ifBlank { "Spotify" }
            }
            val content = playlist.obj("content")
                ?: throw IOException("Missing content in fetchPlaylist response")
            val totalCount = content.int("totalCount")
            val rawItems = content.arr("items")
            if (rawItems.isEmpty()) break

            for (entry in rawItems) {
                if (entry !is JsonObject) { skipped++; continue }
                val itemV2 = entry.obj("itemV2")
                val data = itemV2?.obj("data")
                if (itemV2 == null || data == null ||
                    itemV2.str("__typename") != "TrackResponseWrapper" ||
                    data.str("__typename") != "Track"
                ) {
                    skipped++
                    continue
                }
                val uri = data.str("uri").ifBlank { itemV2.str("_uri") }
                if (!uri.startsWith("spotify:track:")) {
                    skipped++
                    continue
                }
                val id = uri.substringAfter("spotify:track:").trim()
                val name = data.str("name").trim()
                if (id.isBlank() || name.isBlank()) {
                    skipped++
                    continue
                }
                val artists = data.obj("artists")?.arr("items")
                    ?.filterIsInstance<JsonObject>()
                    ?.mapNotNull { it.obj("profile")?.str("name")?.trim()?.takeIf(String::isNotEmpty) }
                    .orEmpty()
                val albumObj = data.obj("albumOfTrack")
                val art = albumObj?.obj("coverArt")?.arr("sources")
                    ?.filterIsInstance<JsonObject>()
                    ?.firstOrNull { it.str("url").startsWith("https://") }
                    ?.str("url").orEmpty()
                val durationMs = (data.obj("trackDuration")?.long("totalMilliseconds")
                    ?: data.obj("duration")?.long("totalMilliseconds")
                    ?: 0L).coerceAtLeast(0L)
                val addedAt = parseAddedAt(entry.obj("addedAt")?.str("isoString").orEmpty())
                tracks += SpotifyTrackItem(
                    spotifyId = id,
                    title = name,
                    artist = artists.firstOrNull().orEmpty(),
                    allArtists = artists,
                    album = albumObj?.str("name").orEmpty().trim(),
                    durationMs = durationMs,
                    art = art,
                    addedAtMs = addedAt
                )
            }
            offset += rawItems.size
            if (offset >= totalCount) break
        }
        logSpotify("pathfinder playlist=$playlistId loaded=${tracks.size} skipped=$skipped")
        return SpotifyTracksPage(title = title, tracks = tracks, skippedCount = skipped)
    }

    suspend fun libraryOverview(): Pair<SpotifyProfile, List<SpotifyPlaylistSummary>> {
        if (auth.clientToken.isNotBlank()) {
            try {
                return pathfinderLibraryOverview()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpotifyAuthExpiredException) {
                throw e
            } catch (e: Exception) {
                logSpotify("pathfinder overview failed (${e.javaClass.simpleName}), falling back to REST")
            }
        }
        val me = apiGet("https://api.spotify.com/v1/me")
        val userId = me.str("id")
        val displayName = me.str("display_name").ifBlank { userId }
        val profile = SpotifyProfile(userId, displayName)
        auth.saveProfile(displayName, userId)
        logSpotify("overview /v1/me ok")

        val likedPage = runCatching { apiGet("https://api.spotify.com/v1/me/tracks?limit=1") }
            .onFailure { if (it is CancellationException || it is SpotifyAuthExpiredException) throw it }
            .getOrNull()
        val likedTotal = likedPage?.int("total") ?: 0

        val playlists = mutableListOf<SpotifyPlaylistSummary>()
        val seen = mutableSetOf<String>()
        apiPages("https://api.spotify.com/v1/me/playlists?limit=50") { page ->
            for (item in page.arr("items").filterIsInstance<JsonObject>()) {
                val id = item.str("id").trim()
                val name = item.str("name").trim()
                if (id.isBlank() || name.isBlank() || !seen.add(id)) continue
                val owner = item.obj("owner")?.let { it.str("display_name").ifBlank { it.str("id") } }.orEmpty()
                val total = item.obj("tracks")?.int("total")?.takeIf { it >= 0 }
                    ?: item.obj("items")?.int("total")
                    ?: 0
                playlists += SpotifyPlaylistSummary(
                    id = id,
                    name = name,
                    owner = owner,
                    trackCount = total,
                    art = bestSpotifyArt(item)
                )
            }
            playlists.size < 2000
        }

        val items = buildList {
            add(
                SpotifyPlaylistSummary(
                    id = "liked",
                    name = "",
                    owner = displayName,
                    trackCount = likedTotal,
                    isLiked = true
                )
            )
            addAll(playlists)
        }
        logSpotify("overview loaded liked=$likedTotal playlists=${playlists.size}")
        return profile to items
    }

    suspend fun likedTracks(): SpotifyTracksPage {
        if (auth.clientToken.isNotBlank()) {
            try {
                return pathfinderLikedTracks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpotifyAuthExpiredException) {
                throw e
            } catch (e: Exception) {
                logSpotify("pathfinder liked failed (${e.javaClass.simpleName}), falling back to REST")
            }
        }
        val tracks = mutableListOf<SpotifyTrackItem>()
        var skipped = 0
        apiPages("https://api.spotify.com/v1/me/tracks?limit=50") { page ->
            for (entry in page.arr("items")) {
                val parsed = (entry as? JsonObject)?.let { parseTrackEntry(it) }
                if (parsed != null) tracks += parsed else skipped++
            }
            true
        }
        return SpotifyTracksPage(title = "", tracks = tracks, skippedCount = skipped)
    }

    suspend fun playlistTracks(playlistId: String, publicFallback: Boolean = false): SpotifyTracksPage {
        if (auth.clientToken.isNotBlank() || publicFallback) {
            try {
                return pathfinderPlaylistTracks(playlistId, publicFallback)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpotifyAuthExpiredException) {
                if (!publicFallback) throw e
                logSpotify("pathfinder public playlist auth expired, falling back to REST/embed")
            } catch (e: Exception) {
                logSpotify("pathfinder playlist failed (${e.javaClass.simpleName}), falling back to REST/embed")
            }
        }
        val apiResult = runCatching {
            val meta = apiGet("https://api.spotify.com/v1/playlists/$playlistId", anonymousAllowed = publicFallback)
            val title = meta.str("name").trim().ifBlank { "Spotify" }
            val tracks = mutableListOf<SpotifyTrackItem>()
            var skipped = 0
            apiPages("https://api.spotify.com/v1/playlists/$playlistId/tracks?limit=100", publicFallback) { page ->
                for (entry in page.arr("items")) {
                    val parsed = (entry as? JsonObject)?.let { parseTrackEntry(it) }
                    if (parsed != null) tracks += parsed else skipped++
                }
                true
            }
            SpotifyTracksPage(title = title, tracks = tracks, skippedCount = skipped)
        }
        if (apiResult.isSuccess) return apiResult.getOrThrow()
        val error = apiResult.exceptionOrNull()!!
        if (error is CancellationException) throw error
        val canFallback = publicFallback && (error is SpotifyAuthExpiredException || (error is SpotifyHttpException && error.code in setOf(401, 403)))
        if (!canFallback) throw error
        return fetchEmbedPlaylist(playlistId) ?: throw error
    }

    private suspend fun fetchEmbedPlaylist(playlistId: String): SpotifyTracksPage? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$playlistId")
            .header("User-Agent", SPOTIFY_DESKTOP_UA)
            .build()
        parseSpotifyEmbedPlaylist(request(req).body, playlistId)
    }

    suspend fun resolvePlaylistUrl(raw: String): String = withContext(Dispatchers.IO) {
        val trimmed = raw.trim()
        parseSpotifyPlaylistId(trimmed)?.let { return@withContext it }
        if (isSpotifyShortLink(trimmed)) {
            val finalUrl = resolveShortLink(trimmed)
            return@withContext parseSpotifyPlaylistId(finalUrl)
                ?: throw IllegalArgumentException("Invalid Spotify playlist URL")
        }
        throw IllegalArgumentException("Invalid Spotify playlist URL")
    }

    suspend fun resolveShortLink(raw: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(raw.trim()).header("User-Agent", SPOTIFY_DESKTOP_UA).build()
        request(req, readBody = false).url
    }

    suspend fun fetchPublicEntityMeta(kind: String, id: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        // Prefer embed __NEXT_DATA__ because it includes both title and artist cleanly
        runCatching {
            val embedReq = Request.Builder()
                .url("https://open.spotify.com/embed/$kind/$id")
                .header("User-Agent", SPOTIFY_DESKTOP_UA)
                .build()
            val html = request(embedReq).body
            val rawJson = nextDataRegex.find(html)?.groupValues?.get(1)?.trim()
            if (!rawJson.isNullOrBlank()) {
                val root = json.parseToJsonElement(rawJson) as? JsonObject
                val entity = root?.obj("props")?.obj("pageProps")?.obj("state")?.obj("data")?.obj("entity")
                if (entity != null) {
                    val title = entity.str("name").ifBlank { entity.str("title") }.trim()
                    val artist = entity.arr("artists").filterIsInstance<JsonObject>()
                        .firstOrNull()?.str("name")
                        ?.ifBlank { entity.str("subtitle") }
                        .orEmpty()
                        .replace('\u00A0', ' ')
                        .substringBefore(',')
                        .trim()
                    if (title.isNotBlank()) return@withContext title to artist
                }
            }
        }
        // Fallback: Spotify public oEmbed endpoint
        runCatching {
            val oembedUrl = "https://open.spotify.com/oembed?url=https://open.spotify.com/$kind/$id"
            val req = Request.Builder().url(oembedUrl).header("User-Agent", SPOTIFY_DESKTOP_UA).build()
            val body = request(req).body
            if (body.isNotBlank()) {
                val obj = json.parseToJsonElement(body) as? JsonObject
                val title = obj?.str("title").orEmpty().trim()
                if (title.isNotBlank()) return@withContext title to ""
            }
        }
        null
    }
}
