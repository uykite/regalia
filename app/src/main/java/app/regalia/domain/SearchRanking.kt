package app.regalia.domain

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

// Discovery can be forgiving. Substituting audio behind an existing cover must be conservative.
private val punctuation = Regex("""[^\p{L}\p{N}]+""")
private val marks = Regex("""\p{Mn}+""")
private val quoted = Regex("""['’‘ʼ]""")
internal fun normalized(input: String): String {
    val lower = input.lowercase(Locale.ROOT).replace('ё','е').replace('й','\ue000')
    return Normalizer.normalize(lower,Normalizer.Form.NFKD).replace(marks,"").replace('\ue000','й')
        .replace(quoted,"").replace(punctuation," ").trim()
}

private val editions = mapOf(
    "instrumental" to "instrumental|instrumentals|instrumental version|instrumental only|instr|inst|no vocals?|without vocals?|vocals? removed|no voice|no lyrics|backing track|minus one|минус(?:овка)?|без (?:слов|вокала|голоса)|инструментал(?:ьная версия)?",
    "beat" to "type ?beat|free beat|beat remake|beat only|prod by|тайп ?бит|бит из|бит в стиле",
    "karaoke" to "karaoke|караоке|sing along",
    "cover" to "cover|covers|кавер|piano version|guitar version|tribute|re ?make|recreation|tutorial",
    "remix" to "re ?mix|rmx|bootleg|flip|mash ?up|mixcut|ремикс|мэшап|мэш ап|edit",
    "speed" to "sped ?up|speed ?up|nightcore|ускоренн(?:ый|ая|о)|ускорение",
    "slow" to "slowed|slow ?down|reverb|замедлен(?:ный|ная|но)|замедление",
    "stage" to "live|concert|unplugged|концерт|лайв|session",
    "acoustic" to "acoustic|акустика|акустическ(?:ий|ая)",
    "vocal" to "a ?cap+el+as?|vocals? only|isolated vocals?|акапелла",
    "demo" to "demo|snippet|leak|teaser|preview|trailer|демо|сниппет",
    "commentary" to "reaction|review|explained|analysis|разбор|реакция|обзор",
    "clean" to "clean version|radio edit|censored|clean audio|без мата",
    "extended" to "extended|loop(?:ed)?|1 hour|8d|bass boosted|full album"
).mapValues { Regex("(?:^| )(?:${it.value})(?= |$)") }

internal fun versions(value: String): Set<String> = editions.filterValues { it.containsMatchIn(value) }.keys
private val decorations = Regex("""(?:^| )(?:(?:official |original )?(?:music video|lyric video|lyrics video|audio|visuali[sz]er|video|lyrics|hd audio|mix)|official|explicit|album version|original mix|hq|hd|4k|prod(?:uced)?(?: by)? [a-z0-9]+|официальн(?:ое|ый) (?:видео|клип|аудио)|текст песни)(?= |$)""")
private val prodSuffix = Regex("""(?i)\s*[(\[]\s*(?:prod(?:uced)?\.?\s*(?:by\.?\s*)?|w/\s*|with\s+)[^)\]]*[)\]]""")
private val featuring = Regex("""(?i)\s*[(\[]?\s*\b(?:feat(?:uring)?|ft)\.?\s+.*$""")
private val artistSeparator = Regex("""(?i)\s+(?:x|&|and|feat\.?|ft\.?|with)\s+|\s*[,;]\s*""")
private val topic = Regex("""(?i)(?:\s*[-–—]\s*topic|\s+official(?:\s+music)?|vevo)$""")
private val titleParts = Regex("""\s+[-–—|]\s+""")
internal fun artistName(s: String) = normalized(s.trim().replace(topic,""))
internal fun mainArtist(s: String) = artistName(s.split(artistSeparator,limit=2).first())
internal fun plainTitle(title: String, artist: String): String {
    val parts = title.split(titleParts, limit=2)
    val raw = when {
        parts.size < 2 -> title
        artistName(parts[0]) == artist || mainArtist(parts[0]) == artist -> parts[1]
        artistName(parts[1]) == artist -> parts[0]
        else -> title
    }
    // Only strip a feature/prod credit if it cannot hide a version qualifier.
    val core = raw.replace(prodSuffix, "").replace(featuring, "")
    val cleaned = normalized(core).replace(decorations," ").replace(Regex(" +")," ").trim()
    return cleaned.ifEmpty { normalized(raw) }
}

internal fun recordingQuery(track: Track): String {
    val artist = artistName(track.artist)
    val name = plainTitle(track.title,mainArtist(track.artist))
    return if (name.startsWith("$artist ")) name else "$artist $name".trim()
}

private const val LATIN = "qwertyuiop[]asdfghjkl;'zxcvbnm,."
private const val RUSSIAN = "йцукенгшщзхъфывапролджэячсмитьбю"
private const val CYRILLIC = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
private val transliteration = listOf("a","b","v","g","d","e","yo","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","h","ts","ch","sh","sch","","y","","e","yu","ya")

private fun transliterate(input: String): String = buildString {
    input.forEach { ch ->
        val i = CYRILLIC.indexOf(ch)
        if (i<0) append(ch) else append(transliteration[i])
    }
}

internal fun transliterationQuery(term: String): String? {
    val lower = term.lowercase(Locale.ROOT).trim()
    val ru = lower.count { it in CYRILLIC }
    val en = lower.count { it in 'a'..'z' }
    if (ru < 3 || en > 0) return null
    val result = transliterate(lower)
    return result.takeIf { it != lower && normalized(it).isNotBlank() }
}

/** Only try a second spelling when the original service response is a poor match. */
internal fun alternativeQueries(term: String): List<String> {
    val lower = term.lowercase(Locale.ROOT).trim()
    val ru = lower.count { it in CYRILLIC }
    val en = lower.count { it in 'a'..'z' }
    if (maxOf(ru,en)<3) return emptyList()
    val (from,to) = if (ru>en) RUSSIAN to LATIN else LATIN to RUSSIAN
    val switched = lower.map { ch -> from.indexOf(ch).let { if(it<0) ch else to[it] } }.joinToString("")
    return buildList {
        if (ru>0 && en==0) add(transliterate(lower))
        if (ru==0 || en==0) add(switched)
    }.distinct().filter { it!=lower && normalized(it).isNotBlank() }
}

private fun oneTypo(a: String,b: String): Boolean {
    if (minOf(a.length,b.length)<4 || abs(a.length-b.length)>1 || maxOf(a.length,b.length)>45) return false
    val short = if(a.length<=b.length) a else b
    val long = if(a.length<=b.length) b else a
    val i = short.indices.firstOrNull { short[it]!=long[it] } ?: return true
    if (short.length!=long.length) return short.substring(i)==long.substring(i+1)
    if (short.substring(i+1)==long.substring(i+1)) return true
    return i+1<short.length && short[i]==long[i+1] && short[i+1]==long[i] &&
        short.substring(i+2)==long.substring(i+2)
}

internal val nonSongVideo = Regex("""(?:^| )(?:shorts|interviews?|podcasts?|documentary|full concert|интервью|подкаст|документальный фильм)(?= |$)""")

private data class Query(val text: String) {
    val tokens = text.split(' ').filter(String::isNotEmpty).distinct().take(24)
    private val translitText = transliterationQuery(text)
    private val translitTokens = translitText?.split(' ')?.filter(String::isNotEmpty)?.distinct()?.take(24).orEmpty()
    val wanted = versions(text)
    private val compact = text.removeSuffix(" topic").replace(" ","")

    private fun tokenMatches(token: String, word: String): Boolean {
        if (token == word) return true
        return token.length >= 3 && token.replace('y', 'i') == word.replace('y', 'i')
    }

    private fun prefixMatches(token: String, word: String): Boolean =
        token.length >= 3 && (word.startsWith(token) || word.replace('y', 'i').startsWith(token.replace('y', 'i')))

    private fun tokenCoverage(list: List<String>, words: List<String>): Double =
        if (list.isEmpty()) 0.0 else list.sumOf { token ->
            when {
                words.any { tokenMatches(token, it) } -> 1.0
                token.length >= 3 && words.any { prefixMatches(token, it) } -> .84
                words.any { oneTypo(token, it) } -> .78
                else -> 0.0
            }
        } / list.size.coerceAtLeast(1)

    // A named artist can be one of several credits. Compare the complete credit, never a
    // substring of a channel name. Spelling tolerance belongs to discovery only.
    private fun youtubeCredit(track: Track, artist: String, title: String): Int {
        if (track.sc || compact.isEmpty()) return 0
        val song = title.replace(" ","")
        val trusted = track.musicCatalog || track.verified || track.artist.endsWith(" - Topic",true)
        val credits = sequenceOf(artist) + artistSeparator.splitToSequence(track.artist).take(8).map(::artistName)
        return credits.filter(String::isNotEmpty).distinct().maxOfOrNull { name ->
            val credit = name.replace(" ","")
            when {
                compact==credit -> 40
                compact==credit+song || compact==song+credit -> 51
                !trusted || credit.length<5 -> 0
                oneTypo(compact,credit) -> 34
                oneTypo(compact,credit+song) || oneTypo(compact,song+credit) -> 43
                else -> 0
            }
        } ?: 0
    }

    fun score(track: Track): Double {
        val artist = artistName(track.artist)
        val title = plainTitle(track.title, mainArtist(track.artist))
        val full = "$artist $title".trim()
        val rawTitle = normalized(track.title)
        val credit = youtubeCredit(track,artist,title)
        val words = (full+" "+rawTitle).split(' ').distinct().take(90)
        val directCoverage = if (credit>0) 1.0 else tokenCoverage(tokens, words)
        val translitCoverage = if (credit>0 || translitTokens.isEmpty()) 0.0 else tokenCoverage(translitTokens, words) * .96
        val coverage = maxOf(directCoverage, translitCoverage)
        val translitCompact = translitText?.replace(" ", "")?.replace('y', 'i').orEmpty()
        val artistNorm = artist.replace(" ", "").replace('y', 'i')
        val fullNorm = full.replace(" ", "").replace('y', 'i')
        val exact = when {
            text==full || text=="$title $artist" -> 46
            text==title || text==artist -> 34
            translitCompact.isNotEmpty() && translitCompact == fullNorm -> 42
            translitCompact.isNotEmpty() && translitCompact == artistNorm -> 30
            text.isNotEmpty() && (" $full ".contains(" $text ") || " $title $artist ".contains(" $text ")) -> 16
            else -> 0
        }
        // "Live Forever" and "Beat It" are titles. Do not penalise a word present in the request.
        val variants = versions(rawTitle)
        val mismatch = (variants - wanted).size.coerceAtMost(2) * 32 +
            (wanted - variants).size.coerceAtMost(2) * 34
        val trust = (if(track.musicCatalog) 9 else 0) + (if(track.verified) 6 else 0) +
            (if(track.isrc.isNotBlank()) 6 else 0) + (if(track.album.isNotBlank()) 2 else 0) +
            (if(track.artist.endsWith(" - Topic",true)) 5 else 0)
        val popularity = ln(1.0+track.plays.coerceAtLeast(0)).coerceAtMost(22.0) * .22
        val lengthPenalty = if (track.duration > 1_200_000 && text!=title && text!=full) 18 else 0
        val videoPenalty = when {
            track.sc || track.musicCatalog || text==title || text==full -> 0
            nonSongVideo.containsMatchIn(rawTitle) && !nonSongVideo.containsMatchIn(text) -> 45
            track.duration in 1L..45_000L -> 18
            else -> 0
        }
        return coverage*100 + maxOf(exact,credit) + trust*coverage + popularity - mismatch - lengthPenalty - videoPenalty
    }
}

internal fun rankTracks(term: String, tracks: List<Track>): List<Track> {
    val query = Query(normalized(term))
    if (query.tokens.isEmpty()) return tracks.distinctBy(Track::id)
    // One video can have a music entry and an ordinary video card. Keep the actual
    // catalogue entry, including its artist metadata, at the earliest provider position.
    val music = tracks.asSequence().filter { !it.sc && it.musicCatalog &&
        it.artist.isNotBlank() && it.title.isNotBlank() && it.duration>0 }.associateBy(Track::id)
    // Keep distinct video IDs selectable, including edits and separately uploaded versions.
    return tracks.mapIndexed { i,card ->
        val track=music[card.id] ?: card
        track to (query.score(track) - i.coerceAtMost(50)*.24)
    }.sortedByDescending { it.second }.distinctBy { it.first.id }.map { it.first }
}
internal fun hasGoodResult(term: String, tracks: List<Track>): Boolean {
    val q = Query(normalized(term))
    return tracks.take(8).any { q.score(it)>=96 }
}

private fun identityScore(original: Track, item: Track): Double? {
    if (item.preview || item.duration<=0 || original.duration<=0) return null
    val delta = abs(item.duration-original.duration)
    if (delta > (original.duration*.027).toLong().coerceIn(2_000,7_000)) return null
    val artist = mainArtist(original.artist)
    if (artist.isBlank() || mainArtist(item.artist)!=artist && artistName(item.artist)!=artistName(original.artist)) return null
    val expected = plainTitle(original.title,artist)
    if (expected.isBlank() || plainTitle(item.title,artist)!=expected) return null
    if (versions(normalized(original.title))!=versions(normalized(item.title))) return null
    if (item.uploader.isNotBlank() && versions(normalized(item.uploader)).minus(versions(artist)).isNotEmpty()) return null
    if (original.isrc.isNotBlank() && item.isrc.isNotBlank() && !item.isrc.equals(original.isrc,true)) return null
    val sameIsrc = original.isrc.isNotBlank() && item.isrc.equals(original.isrc,true)
    val topicChannel = item.artist.endsWith(" - Topic",true)
    val artistChannel = item.uploader.isBlank() || artistName(item.uploader)==artistName(original.artist) ||
        mainArtist(item.uploader)==artist
    if (!artistChannel && !sameIsrc && !item.musicCatalog) return null
    if (!item.sc && !item.musicCatalog && !item.verified && !topicChannel) return null
    return (if (sameIsrc) 120.0 else 0.0) + (if (item.musicCatalog) 55.0 else 0.0) +
        (if (topicChannel) 25.0 else 0.0) + (if (item.verified) 18.0 else 0.0) +
        (if (normalized(item.title).contains("official audio")) 8.0 else 0.0) -
        delta / 1000.0 + ln(1.0+item.plays.coerceAtLeast(0))*.12
}

// Different durations are eligible for acoustic comparison only. Metadata alone never authorises them.
internal fun mayCompareAudio(original: Track, item: Track): Boolean {
    if (!original.sc || !item.sc || item.id==original.id || original.duration<=0 ||
        item.duration.toDouble()/original.duration !in .85..1.16 || item.preview) return false
    val knownUploader = item.uploader.takeIf { it.any(Char::isLetterOrDigit) }
    if (knownUploader!=null && (versions(normalized(knownUploader))-versions(normalized(original.artist))).isNotEmpty()) return false
    return identityScore(original,item.copy(duration=original.duration,uploader=""))!=null
}

fun matches(original: Track, candidates: List<Track>): List<Track> = candidates.mapNotNull { item ->
    identityScore(original,item)?.let { item to it }
}.sortedByDescending { it.second }.distinctBy { it.first.id }.map { it.first }

/** Relaxed fallback for YouTube playback & SC Go+/blocked replacements: allow clean reuploads
 * with exact artist, title, edition qualifiers, and close duration (supports Cyrillic/Latin transliteration). */
internal fun looseYoutubeMatches(original: Track, candidates: List<Track>): List<Track> {
    val artist = mainArtist(original.artist)
    if (artist.isBlank()) return emptyList()
    val expected = plainTitle(original.title, artist)
    if (expected.isBlank()) return emptyList()
    val expectedTranslit = transliterationQuery(expected)?.let(::normalized).orEmpty()
    val artistTranslit = transliterationQuery(artist)?.let(::normalized).orEmpty()
    val wantedVersions = versions(normalized(original.title))
    val maxDelta = if (original.duration > 0) (original.duration * .04).toLong().coerceIn(3_000, 8_000) else 0L
    return candidates.mapNotNull { item ->
        if (item.sc || item.id == original.id || item.preview || item.duration <= 0) return@mapNotNull null
        val delta = if (original.duration > 0) abs(item.duration - original.duration) else 0L
        if (original.duration > 0 && delta > maxDelta) return@mapNotNull null
        val itemTitle = plainTitle(item.title, artist)
        val itemTitleTranslit = transliterationQuery(itemTitle)?.let(::normalized).orEmpty()
        val titleOk = itemTitle == expected ||
            (expectedTranslit.isNotEmpty() && itemTitle == expectedTranslit) ||
            (itemTitleTranslit.isNotEmpty() && itemTitleTranslit == expected)
        if (!titleOk) return@mapNotNull null
        val normItemTitle = " ${normalized(item.title)} "
        val artistOk = artistMatches(artist, item.artist) ||
            artistMatches(original.artist, item.artist) ||
            normItemTitle.contains(" $artist ") ||
            (artistTranslit.isNotEmpty() && (artistMatches(artistTranslit, item.artist) || normItemTitle.contains(" $artistTranslit "))) ||
            (transliterationQuery(mainArtist(item.artist))?.let(::normalized) == artist)
        if (!artistOk) return@mapNotNull null
        if (versions(normalized(item.title)) != wantedVersions) return@mapNotNull null
        if (item.uploader.isNotBlank() && versions(normalized(item.uploader)).minus(versions(artist)).isNotEmpty())
            return@mapNotNull null
        val score = (if (item.musicCatalog) 55.0 else 0.0) +
            (if (item.artist.endsWith(" - Topic", true)) 25.0 else 0.0) +
            (if (item.verified) 18.0 else 0.0) -
            delta / 500.0 + ln(1.0 + item.plays.coerceAtLeast(0)) * .12
        item to score
    }.sortedByDescending { it.second }.distinctBy { it.first.id }.map { it.first }
}

/** Different edits can be chosen explicitly. Weed out unrelated radio shows and accidental keyword hits. */
internal fun versionOptions(original: Track, results: List<Track>): List<Track> {
    val artist = mainArtist(original.artist)
    val title = plainTitle(original.title,artist)
    val tokens = title.split(' ').filter(String::isNotEmpty).toSet()
    if (tokens.isEmpty()) return emptyList()
    val eligible = results.filter { item ->
        val combined = normalized(item.artist+" "+item.title)
        val found = combined.split(' ').toSet()
        item.id!=original.id && !item.preview && item.duration>0 &&
            (original.duration<=0 || item.duration in (original.duration*.55).toLong()..(original.duration*1.6).toLong()) &&
            (artist.isBlank() || " $combined ".contains(" $artist ")) &&
            (tokens.intersect(found).size >= tokens.size * .75)
    }
    val automatic = matches(original,eligible).map { it.id }.toSet()
    return rankTracks(recordingQuery(original),eligible).sortedByDescending { it.id in automatic }.take(12)
}

internal fun artistMatches(artist: String, candidate: String): Boolean {
    val expected = normalized(youtubeArtistName(artist))
    if (expected.isEmpty()) return false
    val expectedCompact = expected.replace(" ", "")
    val clean = youtubeArtistName(candidate)
    val full = normalized(clean)
    if (full == expected || full.replace(" ", "") == expectedCompact) return true
    return artistSeparator.splitToSequence(clean).map { normalized(it) }.filter(String::isNotEmpty).any { credit ->
        credit == expected || credit.replace(" ", "") == expectedCompact
    }
}

private data class ArtistScore(val hit: Hit, val nameScore: Double, val total: Double)

private fun sameCharClassTypo(a: String, b: String): Boolean {
    if (!oneTypo(a, b)) return false
    if (a.length == b.length) {
        val i = a.indices.firstOrNull { a[it] != b[it] } ?: return true
        // Reject single digit↔letter substitutions (e.g. "2holis" vs "cholis").
        if (a[i].isDigit() != b[i].isDigit()) return false
    }
    return true
}

private fun artistNameScore(query: String, compact: String, tokens: List<String>, hit: Hit): Double {
    val clean = if (hit.source == Source.YT) youtubeArtistName(hit.name) else hit.name
    val n = normalized(clean)
    val compactName = n.replace(" ", "")
    val by = normalized(hit.by)
    val credits = artistSeparator.splitToSequence(clean).map(::artistName).filter(String::isNotEmpty).toList()
    return when {
        n == query || compactName == compact -> 100.0
        credits.any { it == query || it.replace(" ", "") == compact } -> 92.0
        sameCharClassTypo(compact, compactName) || credits.any { sameCharClassTypo(compact, it.replace(" ", "")) } -> 88.0
        else -> {
            val words = "$n $by".split(' ').filter(String::isNotEmpty).distinct().take(48)
            val coverage = tokens.sumOf { token ->
                when {
                    token in words -> 1.0
                    token.length >= 3 && words.any { it.startsWith(token) } -> .84
                    words.any { sameCharClassTypo(token, it) } -> .78
                    else -> 0.0
                }
            } / tokens.size.coerceAtLeast(1)
            coverage * 68.0 - (if (coverage < 0.5) 45.0 else 0.0)
        }
    }
}

private fun mergeArtist(a: Hit, b: Hit): Hit = Hit(
    id = if (a.musicArtist) a.id else b.id.ifBlank { a.id },
    name = if (a.musicArtist) a.name else b.name.ifBlank { a.name },
    by = a.by.ifBlank { b.by },
    art = a.art.ifBlank { b.art },
    url = if (a.musicArtist) a.url else b.url.ifBlank { a.url },
    source = a.source,
    kind = Kind.ARTIST,
    track = null,
    verified = a.verified || b.verified,
    followers = maxOf(a.followers, b.followers),
    trackCount = maxOf(a.trackCount, b.trackCount),
    musicArtist = a.musicArtist || b.musicArtist,
    artistId = a.artistId.ifBlank { b.artistId }
)

internal fun rankArtists(term: String, hits: List<Hit>): List<Hit> {
    val deduped = linkedMapOf<String, Hit>()
    for (hit in hits) {
        val key = if (hit.source == Source.SC) hit.id else hit.artistId.ifBlank { hit.id }
        val existing = deduped[key]
        deduped[key] = if (existing == null) hit else mergeArtist(existing, hit)
    }
    val unique = deduped.values.toList()
    val query = normalized(term)
    if (query.isEmpty()) return unique
    val compact = query.removeSuffix(" topic").replace(" ", "")
    val tokens = query.split(' ').filter(String::isNotEmpty).distinct().take(24)
    val wanted = versions(query)

    val scored = unique.mapIndexed { index, hit ->
        val clean = if (hit.source == Source.YT) youtubeArtistName(hit.name) else hit.name
        val n = normalized(clean)
        val nameScore = artistNameScore(query, compact, tokens, hit)
        val versionPenalty = if (versions(n).any { it !in wanted }) 25.0 else 0.0
        val auth = (if (hit.verified) 36.0 else 0.0) +
            (if (hit.musicArtist) 28.0 else 0.0) +
            (if (hit.followers > 0) ln(1.0 + hit.followers).coerceAtMost(18.0) * 3.8 else 0.0) +
            (if (hit.trackCount > 0) ln(1.0 + hit.trackCount).coerceAtMost(10.0) * 3.0 else 0.0) -
            (if (hit.trackCount == 0L) 65.0 else 0.0)
        val total = nameScore + auth - versionPenalty - index.coerceAtMost(40) * 0.15
        ArtistScore(hit, nameScore, total)
    }.sortedByDescending { it.total }

    val hasNonEmpty = scored.any { it.hit.trackCount != 0L }
    val nonEmpty = if (hasNonEmpty) scored.filter { it.hit.trackCount != 0L } else scored
    val topScore = nonEmpty.firstOrNull()?.total ?: return emptyList()
    val filtered = if (topScore >= 130.0) {
        nonEmpty.filter { entry ->
            val lowSignal = entry.hit.followers in 0L..100L && !entry.hit.verified && !entry.hit.musicArtist
            entry.nameScore >= 35.0 && !(lowSignal && entry.total < topScore - 75.0)
        }
    } else nonEmpty
    return filtered.ifEmpty { nonEmpty }.take(25).map { it.hit }
}

internal fun hasStrongArtistResult(term: String, hits: List<Hit>): Boolean {
    val query = normalized(term)
    if (query.isEmpty()) return false
    val compact = query.removeSuffix(" topic").replace(" ", "")
    val tokens = query.split(' ').filter(String::isNotEmpty).distinct().take(24)
    return hits.take(3).any { hit ->
        val strongName = artistNameScore(query, compact, tokens, hit) >= 88.0
        val real = hit.verified || hit.musicArtist || hit.followers >= 500 || hit.trackCount >= 5
        strongName && real
    }
}
