package app.regalia.domain

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

enum class DjSetKind(val id: String, val accentArgb: Long) {
    CURRENT_VIBE("current_vibe", 0xFF7C5CFFL),
    FORGOTTEN_LIKES("forgotten_likes", 0xFFFF6B8BL),
    ARTIST_SPOTLIGHT("artist_spotlight", 0xFFFF8F3FL),
    FRESH_DISCOVERY("fresh_discovery", 0xFF1ED760L),
    TIME_OF_DAY("time_of_day", 0xFF38BDF8L),
    ENERGY_SHIFT("energy_shift", 0xFFF43F5EL),
    USER_REQUEST("user_request", 0xFFA78BFAL)
}

data class DjRequest(
    val rawPrompt: String,
    val moods: Set<TrackMood> = emptySet(),
    val genres: List<String> = emptyList(),
    val targetBpmMin: Int? = null,
    val targetBpmMax: Int? = null,
    val artistHint: String? = null,
    val familiarBias: Float = 0f,
    val instrumentalOnly: Boolean = false,
    val energyDelta: Int = 0,
    val searchQuery: String = "",
    val allowRemix: Boolean = false,
    val allowSlowSpeed: Boolean = false
)

data class DjCandidate(
    val track: Track,
    val isFamiliar: Boolean,
    val fromAnchorRelated: Boolean = false,
    val baseRelevance: Double = 0.0
)

data class DjSetSelection(
    val tracks: List<Track>,
    val reserve: List<DjCandidate> = emptyList()
)

data class DjSetBlock(
    val id: String,
    val setNumber: Int,
    val kind: DjSetKind,
    val title: String,
    val commentary: String,
    val accentArgb: Long = kind.accentArgb,
    val tracks: List<Track>,
    val bpmSummary: String = "",
    val prompt: String? = null,
    val anchorTrack: Track? = null
)

private val djAlwaysBannedEditions = setOf(
    "karaoke", "commentary", "demo", "extended", "stage", "cover", "vocal"
)

fun isEligibleDjTrack(
    track: Track,
    allowRemix: Boolean = false,
    allowInstrumental: Boolean = false,
    allowSlowSpeed: Boolean = false
): Boolean {
    if (!isEligibleWaveTrack(track)) return false
    if (track.duration > 0L && track.duration !in 50_000L..480_000L) return false
    val eds = versions(normalized(track.title))
    if (eds.any { it in djAlwaysBannedEditions }) return false
    if (!allowSlowSpeed && ("slow" in eds || "speed" in eds)) return false
    if (!allowInstrumental && "beat" in eds) return false
    if (!allowRemix && "remix" in eds) return false
    return true
}

object DjRequestParser {

    private val bpmRegex = Regex("""(\d{2,3})\s*(?:bpm|бпм|уд(?:/мин)?)""", RegexOption.IGNORE_CASE)
    private val artistLikeRegex = Regex(
        """(?:как|типа|в стиле|похоже на|like|similar to|style of|vibe of)\s+([^,.;!?]{2,40})""",
        RegexOption.IGNORE_CASE
    )
    private val artistTrailingNoiseRegex = Regex(
        """\s+(?:\d{2,3}\s*(?:bpm|бпм|уд(?:/мин)?)|fresh|new|old|classic|throwback|favorites?|favourites?|instrumental|no vocals?|no lyrics?|remix|slowed|sped\s*up|nightcore|свеж\w*|нов\w*|стар\w*|классик\w*|любим\w*|забыт\w*|без слов|инструментал\w*|ремикс\w*).*$""",
        RegexOption.IGNORE_CASE
    )

    private val genrePatterns: List<Pair<String, List<String>>> = listOf(
        "synthwave" to listOf("синтвейв", "synthwave", "retrowave", "ретровейв"),
        "phonk" to listOf("фонк", "phonk", "drift phonk", "мемфис", "memphis"),
        "techno" to listOf("техно", "techno"),
        "deep house" to listOf("дип хаус", "deep house"),
        "house" to listOf("хаус", "house", "tech house", "electro house", "bass house"),
        "uk garage" to listOf("uk garage", "гэридж", "геридж", "garage"),
        "jersey club" to listOf("jersey club", "джерси", "jersey"),
        "hyperpop" to listOf("гиперпоп", "hyperpop", "glitchcore", "digicore"),
        "cloud rap" to listOf("клауд", "cloud rap", "cloud"),
        "witch house" to listOf("витч хаус", "witch house", "witchhouse"),
        "lofi" to listOf("лоуфай", "lofi", "lo-fi", "lo fi"),
        "trap" to listOf("трэп", "trap", "dark trap"),
        "drill" to listOf("дрилл", "drill", "uk drill"),
        "russian rap" to listOf("русский рэп", "ру рэп", "russian rap"),
        "hip-hop" to listOf("рэп", "хип-хоп", "хип хоп", "hip hop", "hip-hop", "rap"),
        "rock" to listOf("рок", "rock", "альт", "alt rock", "grunge", "гранж"),
        "dark pop" to listOf("дарк поп", "dark pop"),
        "pop" to listOf("поп", "pop", "synth pop", "синт поп"),
        "dnb" to listOf("днб", "dnb", "drum and bass", "драм"),
        "afrobeat" to listOf("афробит", "afrobeat", "afro"),
        "electronic" to listOf("электроника", "электроник", "electronic", "edm", "electro"),
        "jazz" to listOf("джаз", "jazz"),
        "ambient" to listOf("эмбиент", "ambient", "downtempo"),
        "post-punk" to listOf("постпанк", "пост-панк", "пост панк", "post punk", "post-punk", "shoegaze", "шугейз"),
        "metal" to listOf("метал", "metal", "hardcore", "хардкор", "punk", "панк"),
        "rnb" to listOf("r&b", "rnb", "soul", "соул"),
        "indie" to listOf("инди", "indie")
    )

    fun parse(raw: String): DjRequest {
        val text = raw.trim()
        if (text.isEmpty()) return DjRequest(rawPrompt = "")
        val lower = text.lowercase()

        val moods = mutableSetOf<TrackMood>()
        val genres = mutableListOf<String>()
        var energyDelta = 0
        var familiarBias = 0f
        var instrumentalOnly = false
        var allowRemix = false
        var allowSlowSpeed = false

        // BPM target
        var bpmMin: Int? = null
        var bpmMax: Int? = null
        bpmRegex.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { bpm ->
            if (bpm in 55..210) {
                bpmMin = (bpm - 10).coerceAtLeast(55)
                bpmMax = (bpm + 10).coerceAtMost(210)
            }
        }

        // Artist hint (trim trailing BPM / mood / familiarity modifiers)
        val rawArtistHint = artistLikeRegex.find(text)?.groupValues?.getOrNull(1)?.trim()
        val artistHint = rawArtistHint
            ?.replace(artistTrailingNoiseRegex, "")
            ?.replace(bpmRegex, "")
            ?.trim()
            ?.takeIf { it.length >= 2 }

        // Mood & activity keywords
        if (hasAny(lower, "зал", "трениров", "кач", "потяжелее", "жестч", "жёстч", "агрессив", "разрыв", "gym", "workout", "heavy", "aggressive", "hard", "pump", "rage", "mosh")) {
            moods += TrackMood.AGGRESSIVE
            moods += TrackMood.ENERGETIC
            energyDelta = 1
        }
        if (hasAny(lower, "энергич", "бодр", "драйв", "танцев", "клуб", "быстр", "энерг", "hype", "energetic", "upbeat", "dance", "club", "fast", "running", "cardio", "banger")) {
            moods += TrackMood.ENERGETIC
            if (energyDelta == 0) energyDelta = 1
        }
        if (hasAny(lower, "ноч", "дорог", "вечер", "поздн", "неон", "атмосфер", "night", "drive", "late", "midnight", "after hours", "neon", "atmospheric", "dark")) {
            moods += TrackMood.NIGHT
        }
        if (hasAny(lower, "спокойн", "чилл", "мягк", "сон", "учеб", "полегче", "тише", "расслаб", "фокус", "релакс", "calm", "chill", "soft", "sleep", "study", "focus", "relax", "peaceful", "slow", "lighter")) {
            moods += TrackMood.CALM
            energyDelta = -1
        }
        if (hasAny(lower, "груст", "меланхол", "тоск", "печал", "лирик", "эмо", "sad", "melanchol", "emo", "heartbreak", "lonely", "ballad", "cry")) {
            moods += TrackMood.SAD
            if (energyDelta == 0) energyDelta = -1
        }
        if (hasAny(lower, "весел", "летн", "позитив", "счаст", "легк", "праздн", "тусов", "happy", "summer", "sunny", "party", "feel good", "groovy", "bright", "uplifting")) {
            moods += TrackMood.HAPPY
        }

        // Genres
        for ((canonical, keywords) in genrePatterns) {
            if (keywords.any { kw -> lower.contains(kw) }) {
                genres += canonical
            }
        }

        // Familiarity
        if (hasAny(lower, "новинк", "свеж", "нов", "открыт", "редк", "незнаком", "discover", "fresh", "new", "unfamiliar", "hidden")) {
            familiarBias = -0.8f
        } else if (hasAny(lower, "любим", "ностальг", "стар", "классик", "знаком", "забыт", "favorites", "favourites", "throwback", "nostalgia", "old", "classic", "familiar")) {
            familiarBias = 0.8f
        }

        // Instrumental / editions
        if (hasAny(lower, "без слов", "инструментал", "минус", "бит", "instrumental", "no vocals", "no lyrics", "beats")) {
            instrumentalOnly = true
        }
        if (hasAny(lower, "remix", "ремикс", "flip", "bootleg", "edit", "булег", "бутлег", "эдит")) {
            allowRemix = true
        }
        if (hasAny(lower, "slowed", "sped up", "speed up", "nightcore", "замедл", "ускор")) {
            allowSlowSpeed = true
        }

        val searchQuery = when {
            artistHint != null && genres.isNotEmpty() -> "$artistHint ${genres.first()}"
            artistHint != null -> artistHint
            genres.isNotEmpty() && moods.isNotEmpty() -> "${genres.first()} ${moods.first().id}"
            genres.isNotEmpty() -> genres.first()
            else -> text.replace(bpmRegex, "").trim().ifBlank { text }
        }

        return DjRequest(
            rawPrompt = text,
            moods = moods,
            genres = genres.distinct(),
            targetBpmMin = bpmMin,
            targetBpmMax = bpmMax,
            artistHint = artistHint,
            familiarBias = familiarBias,
            instrumentalOnly = instrumentalOnly,
            energyDelta = energyDelta,
            searchQuery = searchQuery,
            allowRemix = allowRemix,
            allowSlowSpeed = allowSlowSpeed
        )
    }

    private fun hasAny(haystack: String, vararg terms: String): Boolean =
        terms.any { haystack.contains(it) }
}

object DjSessionPlanner {

    private val opposingMoods: Map<TrackMood, Set<TrackMood>> = mapOf(
        TrackMood.AGGRESSIVE to setOf(TrackMood.CALM, TrackMood.HAPPY),
        TrackMood.ENERGETIC to setOf(TrackMood.CALM, TrackMood.SAD),
        TrackMood.HAPPY to setOf(TrackMood.AGGRESSIVE, TrackMood.SAD),
        TrackMood.CALM to setOf(TrackMood.AGGRESSIVE, TrackMood.ENERGETIC),
        TrackMood.SAD to setOf(TrackMood.HAPPY, TrackMood.ENERGETIC),
        TrackMood.NIGHT to setOf(TrackMood.HAPPY)
    )

    fun nextSetKind(
        history: List<DjSetKind>,
        hasLikes: Boolean,
        hasForgotten: Boolean,
        hasTopArtists: Boolean,
        rng: Random = Random.Default
    ): DjSetKind {
        val last = history.lastOrNull()
        val recentTwo = history.takeLast(2).toSet()

        val candidates = mutableListOf<DjSetKind>()
        candidates += DjSetKind.CURRENT_VIBE
        candidates += DjSetKind.FRESH_DISCOVERY
        candidates += DjSetKind.TIME_OF_DAY
        candidates += DjSetKind.ENERGY_SHIFT
        if (hasForgotten && hasLikes) candidates += DjSetKind.FORGOTTEN_LIKES
        if (hasTopArtists) candidates += DjSetKind.ARTIST_SPOTLIGHT

        val preferred = candidates.filterNot { it in recentTwo }.ifEmpty {
            candidates.filterNot { it == last }
        }.ifEmpty { candidates }

        return preferred[rng.nextInt(preferred.size)]
    }

    fun pickFreshAnchor(
        likes: List<Track>,
        recent: List<Track>,
        frequent: List<Track>,
        profile: TasteProfile?,
        features: Map<String, TrackFeatures>,
        mixProfiles: Map<String, TrackMixProfile>,
        excludeKeys: Set<String> = emptySet(),
        recentAnchorArtists: Set<String> = emptySet(),
        avoidGenres: Set<String> = emptySet(),
        avoidBpmCenter: Float = 0f,
        avoidMood: TrackMood? = null,
        rng: Random = Random.Default
    ): Track? {
        val likedKeys = likes.mapTo(mutableSetOf(), ::canonicalTrackKey)
        val recentKeys = recent.take(20).mapTo(mutableSetOf(), ::canonicalTrackKey)
        val freqKeys = frequent.take(25).mapTo(mutableSetOf(), ::canonicalTrackKey)
        val pool = (likes + recent.take(25) + frequent.take(25))
            .distinctBy(::canonicalTrackKey)
            .filter { isEligibleDjTrack(it) && (profile == null || it.id !in profile.dislikedIds) }
        if (pool.isEmpty()) return null

        val vibe = profile?.vibe
        val avoidGenresNorm = avoidGenres.map(::normalized).filter(String::isNotBlank).toSet()
        val scored = pool.map { track ->
            val key = canonicalTrackKey(track)
            val artist = mainArtist(track.artist)
            val feat = features[track.id] ?: SmartWaveEngine.quickFeatureOf(track)
            val trackMoods = feat.moodSet()
            var s = 0.0
            if (key in likedKeys) s += 2.2
            if (key in recentKeys) s += 1.6
            if (key in freqKeys) s += 1.2
            if (vibe != null) {
                if (vibe.dominantMood != null && vibe.dominantMood in trackMoods) s += 1.8
                if (vibe.secondaryMood != null && vibe.secondaryMood in trackMoods) s += 0.9
                val script = detectTrackScript(track.title, track.artist)
                val scAff = vibe.scriptAffinity[script] ?: 0.0
                if (scAff > 0.1) s += (scAff * 1.4).coerceAtMost(1.8)
                val aAff = vibe.artistAffinity[artist] ?: 0.0
                if (aAff > 0.0) s += (aAff * 0.6).coerceAtMost(1.5)
            }
            val bpm = HarmonicOrdering.resolveBpm(track, features, mixProfiles)
            if (bpm in 45f..220f) s += 1.4
            if (mixProfiles[track.id]?.hasRealAudio == true) s += 1.8

            // Penalize already-played or recent anchor artists
            if (key in excludeKeys) s -= 4.5
            if (artist.isNotBlank() && artist in recentAnchorArtists) s -= 5.0

            // When switching sets, strongly prefer a different sonic cluster
            if (avoidBpmCenter in 45f..220f && bpm in 45f..220f) {
                val ratio = HarmonicOrdering.effectiveBpmRatio(avoidBpmCenter, bpm)
                if (ratio != null && abs(ratio - 1f) >= 0.14f) s += 2.6
                else if (ratio != null && abs(ratio - 1f) <= 0.06f) s -= 2.0
            }
            if (avoidGenresNorm.isNotEmpty()) {
                val tg = normalized(listOf(feat.genre, track.genre).joinToString(" "))
                val sameGenre = avoidGenresNorm.any { g -> tg.contains(g) }
                s += if (sameGenre) -2.4 else 1.8
            }
            if (avoidMood != null) {
                if (avoidMood in trackMoods) s -= 2.0
                else if (trackMoods.isNotEmpty()) s += 1.4
            }
            track to s
        }.sortedByDescending { it.second }

        val topPool = scored.take(minOf(6, scored.size))
        return topPool[rng.nextInt(topPool.size)].first
    }

    fun formatBpmSummary(
        tracks: List<Track>,
        features: Map<String, TrackFeatures>,
        profiles: Map<String, TrackMixProfile>
    ): String {
        val bpms = tracks.mapNotNull { t ->
            val p = profiles[t.id]
            when {
                p != null && p.bpm in 50f..210f && p.bpmConfidence >= 0.25f -> p.bpm.roundToInt()
                else -> features[t.id]?.bpm?.takeIf { it in 50..210 }
            }
        }
        if (bpms.isEmpty()) return ""
        val minB = bpms.min()
        val maxB = bpms.max()
        return if (maxB - minB <= 4) "${bpms.average().roundToInt()} BPM"
        else "$minB–$maxB BPM"
    }

    fun buildHostCopy(
        kind: DjSetKind,
        isRussian: Boolean,
        artistName: String?,
        dayPart: DayPart,
        mood: TrackMood?,
        bpmSummary: String,
        prompt: String?,
        setNumber: Int,
        rng: Random = Random.Default,
        anchorTrack: Track? = null
    ): Pair<String, String> {
        val hasBpm = bpmSummary.isNotBlank()
        val bpmTail = if (hasBpm) " ($bpmSummary)" else ""
        val art = artistName?.takeIf { it.isNotBlank() } ?: if (isRussian) "твоих фаворитов" else "your favorites"

        if (anchorTrack != null && kind == DjSetKind.CURRENT_VIBE) {
            val aTitle = anchorTrack.title.trim()
            val title = if (isRussian) "От «$aTitle»" else "From \"$aTitle\""
            val body = if (isRussian) {
                if (hasBpm) "Собрал близкие по саунду, темпу и вайбу треки$bpmTail — знакомое и свежие находки в одном потоке."
                else "Собрал близкие по саунду и вайбу треки вокруг ${anchorTrack.artist} — темп подтяну в фоне."
            } else {
                if (hasBpm) "Clustered matching vibes and tempo$bpmTail — mixing your library with close finds."
                else "Clustered tracks matching the sound of ${anchorTrack.artist} — analyzing exact BPM in the background."
            }
            return title to body
        }

        val variants: List<Pair<String, String>> = if (isRussian) {
            when (kind) {
                DjSetKind.CURRENT_VIBE -> listOf(
                    "На твоей волне" to if (hasBpm) "Плотный сет под текущий настрой$bpmTail — знакомое вперемешку со свежим."
                        else "Собрал цельный сет под текущий вайб — знакомое вперемешку с близкими находками.",
                    "Попадание в вайб" to if (hasBpm) "Подобрал треки близкого звучания$bpmTail и выстроил плавный переход."
                        else "Склеил треки с общим звучанием и энергией; точный BPM догружаю в фоне.",
                    "Твой ритм сейчас" to "Начинаю с проверенных треков и держу единую атмосферу по всему блоку$bpmTail."
                )
                DjSetKind.FORGOTTEN_LIKES -> listOf(
                    "Забытые лайки" to "Достал из архива треки, которые ты давно не включал$bpmTail. Вспомним этот вайб.",
                    "Ностальгия по медиатеке" to "Откат к старым фаворитам с близким звучанием$bpmTail.",
                    "Давно не звучало" to "Проверенные хиты из прошлых лайков в одном ровном потоке$bpmTail."
                )
                DjSetKind.ARTIST_SPOTLIGHT -> listOf(
                    "Фокус: $art" to "Крутимся вокруг $art и артистов с близким саундом$bpmTail.",
                    "Вселенная $art" to "Сет, собранный вокруг звучания $art и родственных находок$bpmTail.",
                    "На одной сцене с $art" to "Подобрал треки $art и похожие по динамике работы$bpmTail."
                )
                DjSetKind.FRESH_DISCOVERY -> listOf(
                    "Свежие открытия" to "Почти всё новое, но ровно в твоём вкусе$bpmTail.",
                    "Радар новинок" to "Чуть вышел за пределы медиатеки, не ломая вайб и темп$bpmTail.",
                    "Неизведанный сет" to "Минимум знакомого, максимум попаданий по атмосфере$bpmTail."
                )
                DjSetKind.TIME_OF_DAY -> when (dayPart) {
                    DayPart.NIGHT -> listOf(
                        "Ночной эфир" to "Позднее время — глубокий бас, плотная атмосфера и плавные переходы$bpmTail.",
                        "После полуночи" to "Собранный ночной блок без резких скачков динамики$bpmTail."
                    )
                    DayPart.MORNING -> listOf(
                        "Утренний разгон" to "Мягко входим в день: чистый звук и ровный темп$bpmTail.",
                        "Старт дня" to "Свежий утренний сет с нарастающей энергией$bpmTail."
                    )
                    DayPart.DAY -> listOf(
                        "Дневной поток" to "Ровный сет для дел и дороги — без лишней суеты$bpmTail.",
                        "В ритме дня" to "Сбалансировал знакомые треки и пару близких открытий$bpmTail."
                    )
                    DayPart.EVENING -> listOf(
                        "Вечерний грув" to "Тёплый переход в вечер: чуть глубже, мягче и атмосфернее$bpmTail.",
                        "Смена света" to "Вечерняя подборка с ровным ходом$bpmTail."
                    )
                }
                DjSetKind.ENERGY_SHIFT -> listOf(
                    "Смена оборотов" to "Развернул динамику сессии на новый кластер$bpmTail.",
                    "Новый импульс" to "Переключаем передачу: другой темп и настроение$bpmTail.",
                    "Перезагрузка вайба" to "Меняю энергию блока, сохраняя цельное звучание$bpmTail."
                )
                DjSetKind.USER_REQUEST -> {
                    val p = prompt?.trim().orEmpty().ifBlank { "твой запрос" }
                    listOf(
                        "По запросу" to if (hasBpm) "Услышал: «$p». Собрал и выстроил сет$bpmTail."
                            else "Услышал: «$p». Отфильтровал и собрал цельный сет под запрос.",
                        "DJ-сет: $p" to if (hasBpm) "Перестроил поток под «$p»$bpmTail."
                            else "Перестроил поток под «$p» — точный BPM и ключ догружаю в фоне."
                    )
                }
            }
        } else {
            when (kind) {
                DjSetKind.CURRENT_VIBE -> listOf(
                    "On your wavelength" to if (hasBpm) "A tight set matching your vibe$bpmTail — familiar mixed with close finds."
                        else "Cohesive set built around your current vibe — familiar mixed with close finds.",
                    "Right in the pocket" to if (hasBpm) "Picked tracks sharing the same pulse$bpmTail and blended them smoothly."
                        else "Paired tracks sharing the same sound and energy; analyzing BPM in the background.",
                    "Your rhythm now" to "Starting with favorites and holding one cohesive groove$bpmTail."
                )
                DjSetKind.FORGOTTEN_LIKES -> listOf(
                    "Forgotten likes" to "Pulled gems you haven't spun in a while$bpmTail.",
                    "Library throwback" to "A detour into older favorites with matching sound$bpmTail.",
                    "From the vault" to "Classic picks from your saved history in one steady flow$bpmTail."
                )
                DjSetKind.ARTIST_SPOTLIGHT -> listOf(
                    "Spotlight: $art" to "Built this set around $art and closely related sounds$bpmTail.",
                    "Around $art" to "Pairing $art with artists that share the same groove$bpmTail.",
                    "Same stage as $art" to "Curated $art alongside matching discoveries$bpmTail."
                )
                DjSetKind.FRESH_DISCOVERY -> listOf(
                    "Fresh finds" to "Mostly unheard tracks tuned to your taste$bpmTail.",
                    "Off the beaten path" to "Stepped slightly outside your library while keeping the vibe tight$bpmTail.",
                    "Discovery run" to "Low familiarity, high sonic match$bpmTail."
                )
                DjSetKind.TIME_OF_DAY -> when (dayPart) {
                    DayPart.NIGHT -> listOf(
                        "Late night session" to "Deep grooves, warm lows, and unhurried transitions$bpmTail.",
                        "After hours" to "A calm nocturnal set without sudden energy jumps$bpmTail."
                    )
                    DayPart.MORNING -> listOf(
                        "Morning lift" to "Easing into the day with clean energy and steady pace$bpmTail.",
                        "Daybreak set" to "Fresh morning picks with a gentle upward curve$bpmTail."
                    )
                    DayPart.DAY -> listOf(
                        "Midday flow" to "Balanced momentum for work or transit$bpmTail.",
                        "In stride" to "Mixing familiar staples with a couple of close discoveries$bpmTail."
                    )
                    DayPart.EVENING -> listOf(
                        "Evening groove" to "Warmer textures and smoother pacing as the day winds down$bpmTail.",
                        "Golden hour mix" to "Relaxed evening block stitched cleanly together$bpmTail."
                    )
                }
                DjSetKind.ENERGY_SHIFT -> listOf(
                    "Changing gears" to "Shifted to a fresh sonic cluster$bpmTail.",
                    "Energy pivot" to "A crisp turn into a different dynamic$bpmTail.",
                    "Fresh impulse" to "Switching up the feel with cohesive picks$bpmTail."
                )
                DjSetKind.USER_REQUEST -> {
                    val p = prompt?.trim().orEmpty().ifBlank { "your request" }
                    listOf(
                        "On request" to if (hasBpm) "Got it: \"$p\". Built and ordered your set$bpmTail."
                            else "Got it: \"$p\". Filtered and assembled a cohesive set for your prompt.",
                        "DJ Set: $p" to if (hasBpm) "Pivoted the flow for \"$p\"$bpmTail."
                            else "Pivoted the flow for \"$p\" — analyzing exact BPM and key in the background."
                    )
                }
            }
        }

        val pickIdx = (setNumber + rng.nextInt(variants.size)).mod(variants.size)
        return variants[pickIdx]
    }

    fun selectAndOrderSet(
        anchor: Track?,
        familiarCandidates: List<DjCandidate>,
        discoveryCandidates: List<DjCandidate>,
        targetCount: Int = 5,
        familiarTargetRatio: Float = 0.6f,
        features: Map<String, TrackFeatures>,
        profiles: Map<String, TrackMixProfile>,
        tasteProfile: TasteProfile? = null,
        request: DjRequest? = null,
        excludeKeys: Set<String> = emptySet(),
        lastPlayedTrack: Track? = null,
        includeAnchorFirst: Boolean = false
    ): DjSetSelection {
        val count = targetCount.coerceIn(1, 10)
        val anchorEds = anchor?.let { versions(normalized(it.title)) }.orEmpty()
        val allowRemix = request?.allowRemix == true || "remix" in anchorEds
        val allowSlowSpeed = request?.allowSlowSpeed == true || "slow" in anchorEds || "speed" in anchorEds
        val allowInstrumental = request?.instrumentalOnly == true || "beat" in anchorEds

        val anchorBpm = anchor?.let { HarmonicOrdering.resolveBpm(it, features, profiles) } ?: 0f
        val anchorKey = anchor?.let { profiles[it.id]?.camelot?.let(CamelotKey::parse) }
        val anchorMoods = anchor?.let { t ->
            features[t.id]?.moodSet().takeIf { !it.isNullOrEmpty() } ?: SmartWaveEngine.quickFeatureOf(t).moodSet()
        }.orEmpty()
        val reqMoods = request?.moods.orEmpty()
        val reqGenresNorm = request?.genres.orEmpty().map { normalized(it.replace("-", " ")) }.filter(String::isNotBlank)
        val reqArtistNorm = request?.artistHint?.let(::normalized).orEmpty()

        val vibe = tasteProfile?.vibe
        val usedKeys = excludeKeys.toMutableSet()
        if (anchor != null && includeAnchorFirst) {
            usedKeys.remove(canonicalTrackKey(anchor))
        }

        fun cohesionScore(cand: DjCandidate): Pair<Double, Boolean> {
            val t = cand.track
            var score = cand.baseRelevance
            var hardClash = false
            val tFeat = features[t.id] ?: SmartWaveEngine.quickFeatureOf(t)
            val tMoods = tFeat.moodSet()
            val tBpm = HarmonicOrdering.resolveBpm(t, features, profiles)
            val tKey = profiles[t.id]?.camelot?.let(CamelotKey::parse)
            val tArtist = mainArtist(t.artist)

            if (cand.fromAnchorRelated) score += 2.6

            // Anchor-based similarity
            if (anchor != null && t.id != anchor.id) {
                score += HarmonicOrdering.acousticSimilarityScore(anchor, t, features, profiles)
                val bpmRatio = HarmonicOrdering.effectiveBpmRatio(anchorBpm, tBpm)
                if (bpmRatio != null) {
                    val diff = abs(bpmRatio - 1f)
                    score += when {
                        diff <= 0.04f -> 5.0
                        diff <= 0.08f -> 3.6
                        diff <= 0.14f -> 1.4
                        diff <= 0.18f -> -2.2
                        else -> {
                            if (diff > 0.22f) hardClash = true
                            -5.0
                        }
                    }
                }
                if (anchorKey != null && tKey != null) {
                    score += when (anchorKey.relationTo(tKey)) {
                        HarmonicRelation.PERFECT -> 3.4
                        HarmonicRelation.RELATIVE -> 2.8
                        HarmonicRelation.NEIGHBOR -> 2.6
                        HarmonicRelation.ENERGY_BOOST -> 1.4
                        HarmonicRelation.CLASH -> -1.8
                        HarmonicRelation.UNKNOWN -> 0.0
                    }
                }
                if (anchorMoods.isNotEmpty() && tMoods.isNotEmpty()) {
                    val shared = anchorMoods.count { it in tMoods }
                    val opposed = anchorMoods.any { m -> opposingMoods[m]?.any { it in tMoods } == true }
                    if (opposed && shared == 0) {
                        hardClash = true
                        score -= 3.5
                    }
                }
            }

            // Explicit request constraints
            if (request != null) {
                if (request.targetBpmMin != null && request.targetBpmMax != null && tBpm in 45f..220f) {
                    val inRange = tBpm in request.targetBpmMin.toFloat()..request.targetBpmMax.toFloat()
                    val halfInRange = (tBpm * 2f) in request.targetBpmMin.toFloat()..request.targetBpmMax.toFloat()
                    val doubleInRange = (tBpm * 0.5f) in request.targetBpmMin.toFloat()..request.targetBpmMax.toFloat()
                    if (inRange || halfInRange || doubleInRange) score += 4.2
                    else {
                        hardClash = true
                        score -= 4.0
                    }
                }
                if (reqMoods.isNotEmpty()) {
                    val shared = reqMoods.count { it in tMoods }
                    val opposed = reqMoods.any { m -> opposingMoods[m]?.any { it in tMoods } == true }
                    score += if (shared > 0) shared * 2.5 else if (opposed) { hardClash = true; -3.8 } else -1.0
                }
                if (reqGenresNorm.isNotEmpty()) {
                    val hay = normalized("${tFeat.genre} ${t.genre} ${t.tags.joinToString(" ")} ${t.title}")
                    val hit = reqGenresNorm.any { hay.contains(it) }
                    score += if (hit) 3.4 else -1.2
                }
                if (reqArtistNorm.isNotBlank()) {
                    val artNorm = normalized(t.artist)
                    if (artNorm.contains(reqArtistNorm)) score += 4.0
                }
                if (request.instrumentalOnly) {
                    val eds = versions(normalized(t.title))
                    if ("instrumental" in eds || "beat" in eds) score += 3.0
                }
            }

            // TasteProfile & Co-Listen personalization
            if (tasteProfile != null) {
                val trackKey = canonicalTrackKey(t)
                if (t.id in tasteProfile.dislikedIds || trackKey in tasteProfile.dislikedKeys) {
                    return Double.NEGATIVE_INFINITY to true
                }
                val sysSkipArtist = tasteProfile.systemicSkippedArtists[tArtist] ?: 0
                val sesSkipArtist = tasteProfile.sessionSkippedArtists[tArtist] ?: 0
                score -= (sysSkipArtist * 1.4 + sesSkipArtist * 2.2)
                if (vibe != null) {
                    score += (vibe.coListenTrackBoosts[trackKey] ?: 0.0) * 1.6
                    score += (vibe.coListenArtistBoosts[tArtist] ?: 0.0) * 1.2
                    if (anchor == null) {
                        val script = detectTrackScript(t.title, t.artist)
                        val scAff = vibe.scriptAffinity[script] ?: 0.0
                        if (scAff > 0.1) score += (scAff * 1.0).coerceAtMost(1.2)
                    }
                }
            }

            return score to hardClash
        }

        val anchorCanonical = anchor?.let(::canonicalTrackKey)
        val famCleaned = familiarCandidates
            .filter { cand ->
                val t = cand.track
                isEligibleDjTrack(t, allowRemix = allowRemix, allowInstrumental = allowInstrumental, allowSlowSpeed = allowSlowSpeed) &&
                    canonicalTrackKey(t) !in usedKeys &&
                    !(includeAnchorFirst && anchorCanonical != null && canonicalTrackKey(t) == anchorCanonical)
            }
            .distinctBy { canonicalTrackKey(it.track) }
            .map { cand ->
                val (s, clash) = cohesionScore(cand)
                Triple(cand, s, clash)
            }
            .filter { it.second > Double.NEGATIVE_INFINITY / 2.0 }
            .sortedByDescending { it.second }

        val famKeys = famCleaned.mapTo(mutableSetOf()) { canonicalTrackKey(it.first.track) }
        val discCleaned = discoveryCandidates
            .filter { cand ->
                val t = cand.track
                val k = canonicalTrackKey(t)
                isEligibleDjTrack(t, allowRemix = allowRemix, allowInstrumental = allowInstrumental, allowSlowSpeed = allowSlowSpeed) &&
                    k !in usedKeys &&
                    k !in famKeys &&
                    !(includeAnchorFirst && anchorCanonical != null && k == anchorCanonical)
            }
            .distinctBy { canonicalTrackKey(it.track) }
            .map { cand ->
                val (s, clash) = cohesionScore(cand)
                Triple(cand, s, clash)
            }
            .filter { it.second > Double.NEGATIVE_INFINITY / 2.0 }
            .sortedByDescending { it.second }

        val picked = mutableListOf<Track>()
        val pickedKeys = mutableSetOf<String>()
        val artistCounts = mutableMapOf<String, Int>()
        var famAdded = 0
        var discAdded = 0

        if (anchor != null && includeAnchorFirst && isEligibleWaveTrack(anchor)) {
            picked += anchor
            val ak = canonicalTrackKey(anchor)
            pickedKeys += ak
            val aa = mainArtist(anchor.artist)
            if (aa.isNotBlank()) artistCounts[aa] = 1
            if (familiarCandidates.any { canonicalTrackKey(it.track) == ak }) famAdded++ else discAdded++
        }

        val desiredFamiliar = (count * familiarTargetRatio.coerceIn(0f, 1f)).roundToInt().coerceIn(0, count)
        val desiredDiscovery = (count - desiredFamiliar).coerceAtLeast(0)

        fun pickNext(pool: List<Triple<DjCandidate, Double, Boolean>>, maxPerArtist: Int, allowClash: Boolean): Track? {
            val prev = picked.lastOrNull() ?: lastPlayedTrack
            var bestTrack: Track? = null
            var bestTotal = Double.NEGATIVE_INFINITY
            for ((cand, coh, isClash) in pool) {
                if (!allowClash && isClash) continue
                val t = cand.track
                val k = canonicalTrackKey(t)
                if (k in pickedKeys) continue
                val a = mainArtist(t.artist)
                if (a.isNotBlank() && (artistCounts[a] ?: 0) >= maxPerArtist) continue
                val trans = if (prev != null) HarmonicOrdering.transitionScore(prev, t, features, profiles) * 0.55 else 0.0
                val total = coh + trans
                if (total > bestTotal) {
                    bestTotal = total
                    bestTrack = t
                }
            }
            return bestTrack
        }

        fun record(t: Track, isFamiliar: Boolean) {
            picked += t
            pickedKeys += canonicalTrackKey(t)
            val a = mainArtist(t.artist)
            if (a.isNotBlank()) artistCounts[a] = (artistCounts[a] ?: 0) + 1
            if (isFamiliar) famAdded++ else discAdded++
        }

        // First pass: clean non-clashing candidates respecting ~60/40 balance and max 1/artist
        while (picked.size < count) {
            val wantFam = famAdded < desiredFamiliar
            val wantDisc = discAdded < desiredDiscovery
            val candidate = when {
                wantFam && wantDisc -> {
                    val ratioDiff = (famAdded.toFloat() / (famAdded + discAdded).coerceAtLeast(1)) - familiarTargetRatio
                    if (ratioDiff <= 0f) {
                        pickNext(famCleaned, 1, allowClash = false)?.let { it to true }
                            ?: pickNext(discCleaned, 1, allowClash = false)?.let { it to false }
                    } else {
                        pickNext(discCleaned, 1, allowClash = false)?.let { it to false }
                            ?: pickNext(famCleaned, 1, allowClash = false)?.let { it to true }
                    }
                }
                wantFam -> pickNext(famCleaned, 1, allowClash = false)?.let { it to true }
                    ?: pickNext(discCleaned, 1, allowClash = false)?.let { it to false }
                wantDisc -> pickNext(discCleaned, 1, allowClash = false)?.let { it to false }
                    ?: pickNext(famCleaned, 1, allowClash = false)?.let { it to true }
                else -> pickNext(famCleaned, 1, allowClash = false)?.let { it to true }
                    ?: pickNext(discCleaned, 1, allowClash = false)?.let { it to false }
            } ?: break
            record(candidate.first, candidate.second)
        }

        // Second pass: relax maxPerArtist to 2 (still avoiding hard clashes where possible)
        if (picked.size < count) {
            for (allowClash in listOf(false, true)) {
                while (picked.size < count) {
                    val pick = pickNext(famCleaned, 2, allowClash)?.let { it to true }
                        ?: pickNext(discCleaned, 2, allowClash)?.let { it to false }
                        ?: break
                    record(pick.first, pick.second)
                }
            }
        }

        // Third pass: fill remaining slots if pool is very sparse
        if (picked.size < count) {
            while (picked.size < count) {
                val pick = pickNext(famCleaned, 5, true)?.let { it to true }
                    ?: pickNext(discCleaned, 5, true)?.let { it to false }
                    ?: break
                record(pick.first, pick.second)
            }
        }

        val ordered = HarmonicOrdering.orderForDjMix(
            tracks = picked,
            features = features,
            profiles = profiles,
            startTrack = if (includeAnchorFirst && anchor != null && picked.any { it.id == anchor.id }) anchor else lastPlayedTrack
        )

        val reserve = (famCleaned + discCleaned)
            .filter { !it.third && canonicalTrackKey(it.first.track) !in pickedKeys }
            .sortedByDescending { it.second }
            .take(10)
            .map { it.first }

        return DjSetSelection(tracks = ordered, reserve = reserve)
    }

    fun sequenceSetTracks(
        familiarPool: List<Track>,
        discoveryPool: List<Track>,
        targetCount: Int = 5,
        familiarTargetRatio: Float = 0.6f,
        features: Map<String, TrackFeatures>,
        profiles: Map<String, TrackMixProfile>,
        excludeKeys: Set<String> = emptySet(),
        lastPlayedTrack: Track? = null
    ): List<Track> = selectAndOrderSet(
        anchor = lastPlayedTrack,
        familiarCandidates = familiarPool.map { DjCandidate(it, isFamiliar = true) },
        discoveryCandidates = discoveryPool.map { DjCandidate(it, isFamiliar = false) },
        targetCount = targetCount,
        familiarTargetRatio = familiarTargetRatio,
        features = features,
        profiles = profiles,
        excludeKeys = excludeKeys,
        lastPlayedTrack = lastPlayedTrack,
        includeAnchorFirst = false
    ).tracks
}
