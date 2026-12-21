package app.regalia.data

import app.regalia.domain.Hit
import app.regalia.domain.ImportPriority
import app.regalia.domain.Kind
import app.regalia.domain.Source
import app.regalia.domain.SpotifyTrackItem
import app.regalia.domain.Track
import app.regalia.domain.matchSpotifyTrack
import app.regalia.domain.spotifySearchQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SpotifyMatcher private constructor(
    private val searchFn: suspend (String, Source) -> List<Track>
) {
    @Inject constructor(catalog: Catalog) : this({ query, source ->
        catalog.search(query, source, Kind.TRACK).mapNotNull(Hit::track)
    })

    internal companion object {
        fun forTest(search: suspend (String, Source) -> List<Track>): SpotifyMatcher = SpotifyMatcher(search)
    }

    private fun sourcesFor(priority: ImportPriority): List<Source> = when (priority) {
        ImportPriority.YT_FIRST -> listOf(Source.YT, Source.SC)
        ImportPriority.SC_FIRST -> listOf(Source.SC, Source.YT)
        ImportPriority.YT_ONLY -> listOf(Source.YT)
        ImportPriority.SC_ONLY -> listOf(Source.SC)
    }

    suspend fun match(item: SpotifyTrackItem, priority: ImportPriority): Track? {
        val query = spotifySearchQuery(item)
        if (query.isBlank()) return null
        for (source in sourcesFor(priority)) {
            currentCoroutineContext().ensureActive()
            val candidates = try {
                searchFn(query, source)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val found = matchSpotifyTrack(item, candidates)
            if (found != null) return found
        }
        return null
    }
}
