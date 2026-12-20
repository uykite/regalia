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

private fun versions(value: String): Set<String> = editions.filterValues { it.containsMatchIn(value) }.keys
private val decorations = Regex("""(?:^| )(?:(?:official |original )?(?:music video|lyric video|lyrics video|audio|visuali[sz]er|video|lyrics|hd audio)|official|explicit|hq|hd|4k|официальн(?:ое|ый) (?:видео|клип|аудио)|текст песни)(?= |$)""")
private val featuring = Regex("""(?i)\s*[(\[]?\s*\b(?:feat(?:uring)?|ft)\.?\s+.*$""")
private val artistSeparator = Regex("""(?i)\s+(?:x|&|and|feat\.?|ft\.?|with)\s+|\s*[,;]\s*""")
private val topic = Regex("""(?i)(?:\s*[-–—]\s*topic|\s+official(?:\s+music)?|vevo)$""")
private val titleParts = Regex("""\s+[-–—|]\s+""")
private fun artistName(s: String) = normalized(s.trim().replace(topic,""))
private fun mainArtist(s: String) = artistName(s.split(artistSeparator,limit=2).first())
private fun plainTitle(title: String, artist: String): String {
    val parts = title.split(titleParts, limit=2)
    val raw = when {
        parts.size < 2 -> title
        artistName(parts[0]) == artist || mainArtist(parts[0]) == artist -> parts[1]
        artistName(parts[1]) == artist -> parts[0]
        else -> title
    }
    // Only strip a feature credit if it cannot hide a version qualifier.
    val core = raw.replace(featuring,"")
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

private data class Query(val text: String) {
    val tokens = text.split(' ').filter(String::isNotEmpty).distinct().take(24)
    val wanted = versions(text)

    fun score(track: Track): Double {
        val artist = artistName(track.artist)
        val title = plainTitle(track.title, mainArtist(track.artist))
        val full = "$artist $title".trim()
        val words = (full+" "+normalized(track.title)).split(' ').distinct().take(90)
        val coverage = tokens.sumOf { token ->
            when {
                token in words -> 1.0
                token.length>=3 && words.any { it.startsWith(token) } -> .84
                words.any { oneTypo(token,it) } -> .78
                else -> 0.0
            }
        } / tokens.size.coerceAtLeast(1)
        val exact = when {
            text==full || text=="$title $artist" -> 46
            text==title || text==artist -> 34
            text.isNotEmpty() && (" $full ".contains(" $text ") || " $title $artist ".contains(" $text ")) -> 16
            else -> 0
        }
        // "Live Forever" and "Beat It" are titles. Do not penalise a word present in the request.
        val variants = versions(normalized(track.title))
        val mismatch = (variants - wanted).size.coerceAtMost(2) * 32 +
            (wanted - variants).size.coerceAtMost(2) * 34
        val trust = (if(track.musicCatalog) 9 else 0) + (if(track.verified) 6 else 0) +
            (if(track.isrc.isNotBlank()) 6 else 0) + (if(track.album.isNotBlank()) 2 else 0) +
            (if(track.artist.endsWith(" - Topic",true)) 5 else 0)
        val popularity = ln(1.0+track.plays.coerceAtLeast(0)).coerceAtMost(22.0) * .22
        val lengthPenalty = if (track.duration > 1_200_000 && text!=title && text!=full) 18 else 0
        return coverage*100 + exact + trust*coverage + popularity - mismatch - lengthPenalty
    }
}

internal fun rankTracks(term: String, tracks: List<Track>): List<Track> {
    val query = Query(normalized(term))
    if (query.tokens.isEmpty()) return tracks.distinctBy(Track::id)
    // Keep the provider's ranking as a tie breaker, particularly for genre and mood searches.
    return tracks.mapIndexed { i,t -> t to (query.score(t) - i.coerceAtMost(50)*.24) }
        .sortedByDescending { it.second }.distinctBy { it.first.id }.map { it.first }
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
