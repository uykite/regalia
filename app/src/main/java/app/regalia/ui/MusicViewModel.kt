package app.regalia.ui

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.*
import app.regalia.playback.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import javax.inject.Inject

data class Feed(val genre: String = "all-music", val items: List<Track> = emptyList(),
                val loading: Boolean = true, val issue: Int? = null)
data class SearchState(val query: String = "", val source: Source = Source.SC, val kind: Kind = Kind.TRACK,
                       val hits: List<Hit> = emptyList(), val loading: Boolean = false, val issue: Int? = null)
data class RemoteState(val hit: Hit, val items: List<Track> = emptyList(),
                       val loading: Boolean = true, val issue: Int? = null, val title: String = hit.displayTitle())
data class Words(val lyrics: Lyrics? = null, val error: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MusicViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val catalog: Catalog, private val store: LibraryStore,
    val settings: Settings, val audio: AudioStore, val player: Playback
) : ViewModel() {
    private val scope get() = viewModelScope
    private fun <T> Flow<T>.state(initial: T) = stateIn(scope,SharingStarted.Eagerly,initial)
    val library = store.library.state(Library())
    val prefs = settings.prefs.state(Prefs())
    val look = settings.look.state(initialLook)
    val themes = settings.themes.state(emptyList())
    val queries = store.dao.queries().state(emptyList())
    val messages = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val feed = MutableStateFlow(Feed())
    private val allChart = MutableStateFlow<List<Track>>(emptyList())
    val daily = MutableStateFlow<List<Track>>(emptyList())
    val dailyPending = MutableStateFlow(false)
    // A tile and the page it opens share one ordered list. No separate artwork query.
    private val mixFeeds = mutableMapOf<String,MutableStateFlow<Feed>>()
    private val mixLoads = mutableMapOf<String,Job>()
    private val mixRequests = Semaphore(3)
    private var playDailyJob: Job? = null
    val search = MutableStateFlow(SearchState())
    val focusSearch = MutableStateFlow(false)
    val remote = MutableStateFlow<RemoteState?>(null)
    val importing = MutableStateFlow(false)
    val cache = MutableStateFlow(0L)
    val words = MutableStateFlow(Words())
    val youtubeSignedIn = MutableStateFlow(catalog.youtubeSignedIn)
    suspend fun waveformFor(song: Track): List<Float> = try { catalog.wave(song) }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); waveform(emptyList(),song.id) }
    val wave = player.now.map { it.track }.distinctUntilChanged().transformLatest { song ->
        emit(emptyList<Float>())
        if (song!=null) emit(waveformFor(song))
    }.state(emptyList())
    val similar = library.map { lib -> lib.likes.filter(Track::sc).take(3) }.distinctUntilChanged().mapLatest { seeds ->
        coroutineScope {
            seeds.map { async { runCatching { catalog.related(it) }.getOrDefault(emptyList()).take(6) } }
                .awaitAll().flatten().distinctBy(Track::id).filterNot { it in seeds }
        }
    }.state(emptyList())
    private var searchJob: Job? = null
    private var feedJob: Job? = null
    private var remoteJob: Job? = null
    private var lyricJob: Job? = null
    private var lyricId: String? = null
    private val controller = MediaController.Builder(context,SessionToken(context,
        ComponentName(context,PlayerService::class.java))).buildAsync()

    init {
        controller.addListener({ runCatching { controller.get() }.onFailure { notify(R.string.service_error) } },
            ContextCompat.getMainExecutor(context))
        scope.launch { player.alerts.collect { notify(it) } }
        scope.launch { audio.failures.collect { notify(R.string.download_failed) } }
        scope.launch {
            combine(allChart,similar,library) { chart,related,lib ->
                val saved = lib.downloads.mapNotNull(lib.byId::get)
                val seed = LocalDate.now().toEpochDay()
                val pool = (related + chart).distinctBy { it.id }.filterNot { it.preview }
                if (!audio.online() && saved.isNotEmpty()) saved.shuffled(kotlin.random.Random(seed))
                else pool.shuffled(kotlin.random.Random(seed)).take(25).ifEmpty { saved }
            }.collect { daily.value = it }
        }
        charts()
    }
    override fun onCleared() { MediaController.releaseFuture(controller) }
    fun notify(res: Int) { messages.tryEmit(res) }
    private fun problem() = if (audio.online()) R.string.network_error else R.string.offline

    fun charts(genre: String = feed.value.genre) {
        feedJob?.cancel()
        feed.value = Feed(genre)
        feedJob = scope.launch {
            val file = File(context.cacheDir,"chart-$genre.json")
            val local = withContext(Dispatchers.IO) {
                runCatching { json.decodeFromString<List<Track>>(file.readText()) }.getOrDefault(emptyList())
            }
            if (local.isNotEmpty()) {
                feed.value = Feed(genre,local,false)
                if (genre == "all-music") allChart.value = local
            }
            try {
                if (!audio.online()) {
                    feed.value = Feed(genre,local,false,if(local.isEmpty()) R.string.offline else null)
                    return@launch
                }
                val songs = catalog.charts(genre)
                ensureActive()
                if (songs.isEmpty()) throw java.io.IOException()
                if (genre == "all-music") allChart.value = songs
                feed.value = Feed(genre,songs,false)
                withContext(Dispatchers.IO) { runCatching { file.writeText(json.encodeToString(songs)) } }
            } catch (e: Exception) {
                ensureActive()
                feed.value = Feed(genre,local,false,problem())
            }
        }
    }

    fun playDaily() {
        if (dailyPending.value) { playDailyJob?.cancel(); dailyPending.value=false; return }
        val picks = daily.value
        if (picks.isNotEmpty()) { player.play(picks); return }
        dailyPending.value = true
        playDailyJob = scope.launch {
            try {
                if (feed.value.issue != null) charts("all-music")
                val ready = withTimeoutOrNull(15000) {
                    combine(daily,feed) { songs,state -> songs to state.issue }
                        .first { (songs,issue) -> songs.isNotEmpty() || issue != null }.first
                }
                if (ready.isNullOrEmpty()) notify(problem()) else player.play(ready)
            } finally { dailyPending.value=false }
        }
    }
    private fun mixKey(id: String) = when(id) {
        "pulse" -> "electronic"
        "rap" -> "hiphoprap"
        else -> id
    }

    fun mixState(id: String): StateFlow<Feed> {
        val key=mixKey(id)
        require(key in listOf("drive","calm","hiphoprap","electronic","pop","rock","danceedm","indie"))
        return mixFeeds.getOrPut(key) { MutableStateFlow(Feed(key)) }
    }

    fun openMood(id: String, retry: Boolean = false) {
        val key=mixKey(id)
        val state=mixState(key)
        if(mixLoads[key]?.isActive==true || (!retry && state.value.items.isNotEmpty())) return
        val target=mixFeeds.getValue(key)
        target.value=state.value.copy(loading=true,issue=null)
        mixLoads[key]=scope.launch {
            val file=File(context.cacheDir,"mix-$key.json")
            val (cached,fresh)=withContext(Dispatchers.IO) {
                val songs=runCatching { json.decodeFromString<List<Track>>(file.readText()) }.getOrDefault(emptyList())
                songs to (System.currentTimeMillis()-file.lastModified() in 0..3_600_000L)
            }
            if(cached.isNotEmpty()) {
                target.value=Feed(key,cached,false)
                if(!retry && fresh) return@launch
            }
            if(!audio.online()) {
                target.value=Feed(key,cached,false,if(cached.isEmpty()) R.string.offline else null)
                return@launch
            }
            try {
                val result=mixRequests.withPermit {
                    when(key) {
                        "drive" -> catalog.search("synthwave night drive",Source.SC,Kind.TRACK).mapNotNull(Hit::track)
                        "calm" -> catalog.search("ambient instrumental",Source.SC,Kind.TRACK).mapNotNull(Hit::track)
                        else -> catalog.charts(key)
                    }
                }
                ensureActive()
                val sorted=result.distinctBy(Track::id).sortedBy(Track::preview)
                if(sorted.isEmpty()) throw java.io.IOException()
                target.value=Feed(key,sorted,false)
                withContext(Dispatchers.IO) { runCatching { file.writeText(json.encodeToString(sorted)) } }
            } catch(e: Exception) {
                ensureActive()
                android.util.Log.w("Regalia","Could not refresh $key (${e.javaClass.simpleName})")
                target.value=Feed(key,cached,false,if(cached.isEmpty()) problem() else null)
            }
        }
    }

    fun find(text: String = search.value.query, source: Source = search.value.source,
             kind: Kind = search.value.kind, submit: Boolean = false) {
        searchJob?.cancel()
        val term = text.trim()
        val previous=search.value
        val keep=term.isNotBlank() && previous.kind==kind && previous.source==source &&
            previous.query.isNotBlank() && (text.startsWith(previous.query) || previous.query.startsWith(text))
        val initial = SearchState(text,source,kind,hits=if(keep) previous.hits else emptyList(),loading = term.isNotBlank())
        search.value = initial
        if (term.isEmpty()) return
        searchJob = scope.launch {
            if (!submit) delay(285)
            try {
                val hits = catalog.search(term,source,kind)
                ensureActive()
                search.value = initial.copy(hits=hits,loading=false)
                if (submit) store.search(term)
            } catch (e: Exception) {
                ensureActive()
                search.value = initial.copy(hits=emptyList(),loading=false,issue=problem())
            }
        }
    }
    suspend fun versions(song: Track,source: Source): List<Track> {
        val hits=catalog.search(recordingQuery(song),source,Kind.TRACK)
        return versionOptions(song,hits.mapNotNull(Hit::track))
    }
    fun rememberSearch() {
        val q = search.value.query.trim()
        if (q.isNotEmpty()) scope.launch { store.search(q) }
    }
    fun clearSearch() { scope.launch { store.dao.clearQueries() } }
    fun open(hit: Hit) {
        remoteJob?.cancel()
        remote.value = RemoteState(hit)
        remoteJob = scope.launch {
            try {
                val page = catalog.open(hit)
                ensureActive()
                remote.value = RemoteState(hit,page.tracks,false,title=hit.displayTitle(page.title.ifBlank { hit.name }))
            }
            catch (e: Exception) { ensureActive(); remote.value = RemoteState(hit,loading=false,issue=problem()) }
        }
    }
    fun cancelRemoteLoad() {
        remoteJob?.cancel()
        remoteJob = null
    }
    fun lyrics(song: Track, retry: Boolean = false) {
        if (lyricId == song.id && !retry) return
        lyricId = song.id
        lyricJob?.cancel()
        words.value = Words()
        lyricJob = scope.launch {
            try { words.value = Words(catalog.lyrics(song)) }
            catch (e: Exception) { ensureActive(); words.value = Words(error=true) }
        }
    }
    fun like(track: Track) { scope.launch { store.like(track) } }
    fun playlist(name: String, songs: List<Track> = emptyList()) { scope.launch {
        store.create(name,songs)
        notify(R.string.saved)
    } }
    fun add(id: String, song: Track) { scope.launch { store.add(id,song); notify(R.string.saved) } }
    fun updateMix(id: String, edit: (Mix) -> Mix) { scope.launch { store.change(id,edit) } }
    fun delete(id: String) { scope.launch {
        store.dao.remove(id)
        val current=settings.look.first()
        if (id in current.pins) settings.appearance(current.copy(pins=current.pins-id))
    } }
    fun importLink(link: String) {
        if (importing.value) return
        importing.value = true
        scope.launch {
            try {
                val result = catalog.playlist(link)
                store.create(result.title,result.tracks)
                notify(R.string.import_ok)
            } catch (e: Exception) { ensureActive(); notify(R.string.import_failed) }
            finally { importing.value = false }
        }
    }
    fun download(list: List<Track>) {
        scope.launch {
            for (song in list.distinctBy(Track::id)) {
                if (song.id in library.value.downloads) continue
                audio.progress.first { it.size < 4 }
                audio.enqueue(song)
            }
        }
    }
    fun backup(uri: Uri, restore: Boolean) {
        scope.launch(Dispatchers.IO) {
            try {
                if (restore) {
                    val raw = checkNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(16384)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            require(out.size() + n <= 32 * 1024 * 1024)
                            out.write(buffer,0,n)
                        }
                        out.toString("UTF-8")
                    }
                    store.restore(raw)
                } else {
                    val raw = store.export()
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(raw) }
                }
                notify(if (restore) R.string.import_ok else R.string.backup_ok)
            } catch (e: Exception) { ensureActive(); notify(R.string.backup_failed) }
        }
    }
    fun refreshCache(clear: Boolean = false) { scope.launch {
        if (clear) { audio.clear(); notify(R.string.cache_done) }
        cache.value = audio.used()
    } }
    fun saveYoutubeCookies(cookie: String) {
        catalog.saveYoutubeCookies(cookie)
        youtubeSignedIn.value = catalog.youtubeSignedIn
        audio.clearForced()
        val current = player.now.value
        val track = current.track
        scope.launch {
            if (track != null && !track.sc) store.dao.forget(track.id)
            notify(R.string.yt_sign_in_done)
            if (current.error != null && track != null && !track.sc) player.toggle()
        }
    }
    fun signOutYoutube() {
        catalog.clearYoutubeAuth()
        youtubeSignedIn.value = false
        audio.clearForced()
        notify(R.string.yt_signed_out)
    }
    fun edit(block: suspend Settings.() -> Unit) { scope.launch { settings.block() } }
}
