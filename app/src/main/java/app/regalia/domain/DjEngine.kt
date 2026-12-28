package app.regalia.domain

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
    val searchQuery: String = ""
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
    val prompt: String? = null
)

object DjRequestParser {

    private val bpmRegex = Regex("""(\d{2,3})\s*(?:bpm|бпм|уд(?:/мин)?)""", RegexOption.IGNORE_CASE)
    private val artistLikeRegex = Regex(
        """(?:как|типа|в стиле|похоже на|like|similar to|style of|vibe of)\s+([^,.;!?]{2,40})""",
        RegexOption.IGNORE_CASE
    )

    private val genrePatterns: List<Pair<String, List<String>>> = listOf(
        "synthwave" to listOf("синтвейв", "synthwave", "retrowave", "ретровейв"),
        "phonk" to listOf("фонк", "phonk", "drift phonk", "мемфис", "memphis"),
        "techno" to listOf("техно", "techno"),
        "house" to listOf("хаус", "house", "deep house", "tech house"),
        "lofi" to listOf("лоуфай", "lofi", "lo-fi", "lo fi"),
        "hip-hop" to listOf("рэп", "хип-хоп", "хип хоп", "hip hop", "hip-hop", "rap", "trap", "трэп", "дрилл", "drill"),
        "rock" to listOf("рок", "rock", "альт", "alt rock", "grunge", "гранж"),
        "pop" to listOf("поп", "pop", "synth pop", "синт поп"),
        "dnb" to listOf("днб", "dnb", "drum and bass", "драм"),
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

        // BPM target
        var bpmMin: Int? = null
        var bpmMax: Int? = null
        bpmRegex.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { bpm ->
            if (bpm in 55..210) {
                bpmMin = (bpm - 10).coerceAtLeast(55)
                bpmMax = (bpm + 10).coerceAtMost(210)
            }
        }

        // Artist hint
        val artistHint = artistLikeRegex.find(text)?.groupValues?.getOrNull(1)?.trim()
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

        // Instrumental
        if (hasAny(lower, "без слов", "инструментал", "минус", "бит", "instrumental", "no vocals", "no lyrics", "beats")) {
            instrumentalOnly = true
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
            searchQuery = searchQuery
        )
    }

    private fun hasAny(haystack: String, vararg terms: String): Boolean =
        terms.any { haystack.contains(it) }
}

object DjSessionPlanner {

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

        // Avoid repeating the previous set or the last 2 when possible
        val preferred = candidates.filterNot { it in recentTwo }.ifEmpty {
            candidates.filterNot { it == last }
        }.ifEmpty { candidates }

        return preferred[rng.nextInt(preferred.size)]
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
        rng: Random = Random.Default
    ): Pair<String, String> {
        val bpmTail = if (bpmSummary.isNotBlank()) " ($bpmSummary)" else ""
        val art = artistName?.takeIf { it.isNotBlank() } ?: if (isRussian) "твоих фаворитов" else "your favorites"

        val variants: List<Pair<String, String>> = if (isRussian) {
            when (kind) {
                DjSetKind.CURRENT_VIBE -> listOf(
                    "На твоей волне" to "Собрал плотный сет под текущий настрой$bpmTail — знакомое вперемешку со свежим.",
                    "Попадание в вайб" to "Подхватил темп последних прослушиваний и склеил плавную серию$bpmTail.",
                    "Твой ритм сейчас" to "Начинаю с проверенных треков и аккуратно поднимаю энергию в блоке$bpmTail."
                )
                DjSetKind.FORGOTTEN_LIKES -> listOf(
                    "Забытые лайки" to "Достал из архива треки, которые ты давно не включал$bpmTail. Вспомним этот вайб.",
                    "Ностальгия по медиатеке" to "Небольшой откат к старым фаворитам — все сведены в один ровный поток$bpmTail.",
                    "Давно не звучало" to "Пара проверенных хитов из твоих прошлых лайков с мягкими переходами$bpmTail."
                )
                DjSetKind.ARTIST_SPOTLIGHT -> listOf(
                    "Фокус: $art" to "Крутимся вокруг $art и артистов с близким саундом$bpmTail.",
                    "Вселенная $art" to "Сет, собранный вокруг любимого звучания $art и родственных находок$bpmTail.",
                    "На одной сцене с $art" to "Подобрал треки $art и похожие по динамике работы$bpmTail."
                )
                DjSetKind.FRESH_DISCOVERY -> listOf(
                    "Свежие открытия" to "Почти всё новое, но ровно в твоём вкусе$bpmTail. Вдруг здесь следующий репит.",
                    "Радар новинок" to "Вышел на пару шагов за пределы твоей медиатеки — держу темп и тональность$bpmTail.",
                    "Неизведанный сет" to "Минимум знакомого, максимум попаданий по атмосфере$bpmTail."
                )
                DjSetKind.TIME_OF_DAY -> when (dayPart) {
                    DayPart.NIGHT -> listOf(
                        "Ночной эфир" to "Позднее время — приглушённый свет, глубокий бас и плавные переходы$bpmTail.",
                        "После полуночи" to "Собранный ночной блок без резких скачков громкости$bpmTail."
                    )
                    DayPart.MORNING -> listOf(
                        "Утренний разгон" to "Мягко входим в день: чистый звук и бодрящий, но не давящий темп$bpmTail.",
                        "Старт дня" to "Свежий утренний сет с нарастающей энергией$bpmTail."
                    )
                    DayPart.DAY -> listOf(
                        "Дневной поток" to "Ровный фоновый сет для дел и дороги — без лишней суеты$bpmTail.",
                        "В ритме дня" to "Сбалансировал знакомые треки и пару новых открытий$bpmTail."
                    )
                    DayPart.EVENING -> listOf(
                        "Вечерний грув" to "Тёплый переход в вечер: чуть глубже, мягче и атмосфернее$bpmTail.",
                        "Смена света" to "Вечерняя подборка с ровным ходом и аккуратным сведением$bpmTail."
                    )
                }
                DjSetKind.ENERGY_SHIFT -> listOf(
                    "Смена оборотов" to "Чуть развернул динамику сессии — освежим слух новым темпом$bpmTail.",
                    "Новый импульс" to "Переключаем передачу: плотный переход и другой угол настроения$bpmTail.",
                    "Перезагрузка вайба" to "Меняю энергию блока, чтобы сессия не звучала однообразно$bpmTail."
                )
                DjSetKind.USER_REQUEST -> {
                    val p = prompt?.trim().orEmpty().ifBlank { "твой запрос" }
                    listOf(
                        "По запросу" to "Услышал: «$p». Собрал и гармонически выстроил сет$bpmTail.",
                        "DJ-сет: $p" to "Перестроил поток под «$p» — переходы подогнаны по темпу и ключу$bpmTail."
                    )
                }
            }
        } else {
            when (kind) {
                DjSetKind.CURRENT_VIBE -> listOf(
                    "On your wavelength" to "Queued a tight set matching your current mood$bpmTail — familiar mixed with fresh.",
                    "Right in the pocket" to "Picked up the pulse of your recent listens and blended them smoothly$bpmTail.",
                    "Your rhythm now" to "Starting with favorites and gently lifting energy across this block$bpmTail."
                )
                DjSetKind.FORGOTTEN_LIKES -> listOf(
                    "Forgotten likes" to "Pulled a few gems you haven't spun in a while$bpmTail. Let's bring them back.",
                    "Library throwback" to "A quick detour into older favorites, smoothly stitched together$bpmTail.",
                    "From the vault" to "Classic picks from your saved history with seamless transitions$bpmTail."
                )
                DjSetKind.ARTIST_SPOTLIGHT -> listOf(
                    "Spotlight: $art" to "Built this set around $art and closely related sounds$bpmTail.",
                    "Around $art" to "Pairing $art with artists that share the same groove$bpmTail.",
                    "Same stage as $art" to "Curated $art alongside matching discoveries$bpmTail."
                )
                DjSetKind.FRESH_DISCOVERY -> listOf(
                    "Fresh finds" to "Mostly unheard tracks tuned to your taste$bpmTail. Could be your next repeat.",
                    "Off the beaten path" to "Stepped outside your usual rotation while keeping tempo and key tight$bpmTail.",
                    "Discovery run" to "Low familiarity, high vibe match$bpmTail."
                )
                DjSetKind.TIME_OF_DAY -> when (dayPart) {
                    DayPart.NIGHT -> listOf(
                        "Late night session" to "Deep grooves, warm lows, and unhurried transitions$bpmTail.",
                        "After hours" to "A calm nocturnal set blended without sudden volume jumps$bpmTail."
                    )
                    DayPart.MORNING -> listOf(
                        "Morning lift" to "Easing into the day with clean energy and a steady pace$bpmTail.",
                        "Daybreak set" to "Fresh morning picks with a gentle upward curve$bpmTail."
                    )
                    DayPart.DAY -> listOf(
                        "Midday flow" to "Balanced momentum for work or transit$bpmTail.",
                        "In stride" to "Mixing familiar staples with a couple of new discoveries$bpmTail."
                    )
                    DayPart.EVENING -> listOf(
                        "Evening groove" to "Warmer textures and smoother pacing as the day winds down$bpmTail.",
                        "Golden hour mix" to "Relaxed evening block stitched cleanly together$bpmTail."
                    )
                }
                DjSetKind.ENERGY_SHIFT -> listOf(
                    "Changing gears" to "Shifted the pacing to keep this session fresh$bpmTail.",
                    "Energy pivot" to "A crisp turn into a different dynamic$bpmTail.",
                    "Fresh impulse" to "Switching up the feel with tight transitions$bpmTail."
                )
                DjSetKind.USER_REQUEST -> {
                    val p = prompt?.trim().orEmpty().ifBlank { "your request" }
                    listOf(
                        "On request" to "Got it: \"$p\". Built and harmonically ordered your set$bpmTail.",
                        "DJ Set: $p" to "Pivoted the flow for \"$p\" — tempo and key aligned$bpmTail."
                    )
                }
            }
        }

        val pickIdx = (setNumber + rng.nextInt(variants.size)).mod(variants.size)
        return variants[pickIdx]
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
    ): List<Track> {
        val count = targetCount.coerceIn(1, 8)
        val desiredFamiliar = (count * familiarTargetRatio.coerceIn(0f, 1f)).roundToInt().coerceIn(0, count)
        val desiredDiscovery = (count - desiredFamiliar).coerceAtLeast(0)

        val picked = mutableListOf<Track>()
        val usedKeys = excludeKeys.toMutableSet()
        val artistCounts = mutableMapOf<String, Int>()

        fun tryAdd(track: Track, maxPerArtist: Int): Boolean {
            if (!isEligibleWaveTrack(track)) return false
            val k = canonicalTrackKey(track)
            if (k in usedKeys) return false
            val a = mainArtist(track.artist)
            if (a.isNotBlank() && (artistCounts[a] ?: 0) >= maxPerArtist) return false
            usedKeys.add(k)
            if (a.isNotBlank()) artistCounts[a] = (artistCounts[a] ?: 0) + 1
            picked.add(track)
            return true
        }

        val famClean = familiarPool.distinctBy(::canonicalTrackKey)
        val discClean = discoveryPool.distinctBy(::canonicalTrackKey)

        var famAdded = 0
        for (t in famClean) {
            if (famAdded >= desiredFamiliar) break
            if (tryAdd(t, maxPerArtist = 1)) famAdded++
        }

        var discAdded = 0
        for (t in discClean) {
            if (discAdded >= desiredDiscovery) break
            if (tryAdd(t, maxPerArtist = 1)) discAdded++
        }

        // Backfill from either pool if one was short
        if (picked.size < count) {
            for (t in (famClean + discClean)) {
                if (picked.size >= count) break
                tryAdd(t, maxPerArtist = 2)
            }
        }
        if (picked.size < count) {
            for (t in (famClean + discClean)) {
                if (picked.size >= count) break
                tryAdd(t, maxPerArtist = 5)
            }
        }

        return HarmonicOrdering.orderForDjMix(
            tracks = picked,
            features = features,
            profiles = profiles,
            startTrack = lastPlayedTrack
        )
    }
}
