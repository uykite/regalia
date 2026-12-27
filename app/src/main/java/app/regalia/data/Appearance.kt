package app.regalia.data

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import app.regalia.domain.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

val sections = listOf("shortcuts","recent","daily","similar","popular","frequent","chart","likes")
val controls = listOf("like","shuffle","repeat","lyrics","download","eq","timer","queue","add")
val miniControls = listOf("like","play","next","previous","download","queue")
val librarySections = listOf("likes","offline","history","playlists")
val browseSections = listOf("featured","genres","artists","popular")
val tabOrder = listOf("home","search","library")
val stationOrder = listOf("wave","discover","similar")
val defaultZones = mapOf("like" to 0,"shuffle" to 1,"repeat" to 2)
val fonts = listOf("inter","manrope","nunito","onest","system","serif","mono","custom")

@Serializable
data class Look(
    val name: String = "Spotify", val mode: String = "spotify", val scheme: String = "dark",
    val accent: String = "#1ED760", val background: String = "#121212", val card: String = "#292929",
    val foreground: String = "#FFFFFF", val secondary: String = "#B3B3B3", val font: String = "inter",
    val scale: Int = 100, val textSize: Int = 100, val corners: Int = 5, val shelf: Int = 152,
    val glow: Int = 86, val artColors: Boolean = true, val motion: Boolean = true, val floating: Boolean = false,
    val showDeck: Boolean = true, val labels: Boolean = true, val compact: Boolean = false, val rows: Int = 4,
    val coverSize: Int = 100, val coverOpacity: Int = 100, val miniOpacity: Int = 96,
    val imageOpacity: Int = 85, val dim: Int = 55, val blur: Int = 0,
    val walls: List<String> = emptyList(), val rotation: Int = 0, val random: Boolean = false,
    val customFont: String = "", val avatar: String = "", val profile: String = "Regalia",
    val home: List<String> = sections, val player: List<String> = controls,
    val mini: List<String> = miniControls, val library: List<String> = librarySections,
    val stations: List<String> = stationOrder, val nav: List<String> = tabOrder, val zones: Map<String,Int> = defaultZones,
    val hidden: Set<String> = setOf("player.add","mini.previous","mini.queue","mini.download","mini.next"),
    val pins: List<String> = emptyList(),
    val browse: List<String> = browseSections, val genreList: Boolean = false,
    val tactile: Boolean = false,
    val visualizer: Boolean = true, val spectrum: Boolean = true
) {
    fun visible(group: String, key: String) = "$group.$key" !in hidden
    fun zone(key: String) = zones[key] ?: 3
    fun checked(): Look {
        require(mode in listOf("spotify","wave","art","bento") && scheme in listOf("dark","light","system"))
        require(listOf(accent,background,card,foreground,secondary).all { it.matches(Regex("#[0-9a-fA-F]{6}")) })
        require(font in fonts && name.length in 1..60 && profile.length in 1..45 && profile.isNotBlank() && name.isNotBlank())
        require(scale in 85..115 && textSize in 85..125 && corners in 0..32 && rows in 1..4 && shelf in 110..195)
        require(coverSize in 65..105 && coverOpacity in 25..100 && miniOpacity in 35..100)
        require(glow in 0..100 && imageOpacity in 0..100 && dim in 0..95 && blur in 0..50 && rotation in 0..1440)
        require(zones.all { it.key in controls && it.value in 0..3 })
        require(listOf(home to sections,player to controls,mini to miniControls,library to librarySections,nav to tabOrder,stations to stationOrder,browse to browseSections)
            .all { (values,allowed) -> values.sorted() == allowed.sorted() })
        require("nav.home" !in hidden && stations.any { visible("stations",it) })
        require(pins.all { it.matches(Regex("[a-zA-Z0-9-]{1,80}")) })
        require(hidden.size < 60 && "mini.play" !in hidden && pins.size <= 8 && walls.size <= 12)
        require(home.any { visible("home",it) && it in listOf("daily","shortcuts","chart") })
        require(visible("browse","featured") || visible("browse","genres"))
        require(library.any { visible("library",it) })
        require((walls + avatar + customFont).all { it.isEmpty() || it.matches(Regex("[a-zA-Z0-9_-]{1,80}")) })
        return this
    }

    fun colors(preset: Look) = copy(name=preset.name,scheme=preset.scheme,accent=preset.accent,
        background=preset.background,card=preset.card,foreground=preset.foreground,secondary=preset.secondary,
        font=preset.font,corners=preset.corners)
    fun style(id: String): Look {
        val base = when (id) {
            "wave" -> presets[1]
            "art" -> presets[2]
            "bento" -> presets[3]
            else -> presets[0]
        }
        return colors(base).copy(mode=id,floating=id!="spotify",labels=true,compact=false,
            hidden=hidden.filterNot { it.startsWith("mini.") }.toSet() + base.hidden.filter { it.startsWith("mini.") })
    }

    fun portable() = copy(walls=walls.filter { it in builtInWalls }, avatar="",customFont="",
        font=if (font=="custom") "system" else font,pins=emptyList(),profile="Regalia")
    fun withLocalFiles(old: Look) = copy(avatar=old.avatar,profile=old.profile,pins=old.pins,
        customFont=old.customFont,walls=walls.filter { it in builtInWalls })
}

val builtInWalls = listOf("daily","drive","pulse","rap","calm")
val presets = listOf(
    Look(),
    Look("SoundCloud","wave",accent="#FF5500",background="#09090C",card="#19191D",font="inter",corners=18,
        floating=true,hidden=setOf("mini.previous","mini.download","mini.queue","mini.like","player.add")),
    Look("Regalia","art",accent="#ABC7FF",background="#0A0B0E",card="#21232A",font="manrope",corners=17,floating=true),
    Look("Bento","bento",scheme="system",accent="#0066FF",background="#0B0D12",card="#14171F",
        foreground="#F4F6FA",secondary="#8E95A5",font="inter",corners=18,floating=true,
        hidden=setOf("mini.previous","mini.download","mini.queue","player.add")),
    Look("Carbon",accent="#F2F2F2",background="#0C0C0C",card="#191919",corners=12),
    Look("Midnight",accent="#7AA2FF",background="#070A12",card="#171E33",font="onest",corners=14),
    Look("Night Flight",accent="#FF5500",background="#07060B",card="#201836",font="manrope",corners=14),
    Look("Forest",accent="#18CD6A",background="#08110C",card="#16271C",corners=10),
    Look("Neon",accent="#BE67FF",background="#0A0812",card="#211632",corners=15),
    Look("Crimson",accent="#FF365F",background="#10080A",card="#291419",corners=11),
    Look("Sugar Cloud",accent="#FF85C2",background="#160C22",card="#36203F",font="nunito",corners=24),
    Look("Bonbon",scheme="light",accent="#C0256A",background="#FFF7FB",card="#F5DEEC",
        foreground="#2A1321",secondary="#765368",font="nunito",corners=22)
)

val initialLook get() = presets[3]

fun Look.switchScheme(value: String): Look {
    val light = value=="light"
    if (mode == "bento") {
        return copy(scheme=value,background=if(light) "#F5F6F9" else "#0B0D12",
            card=if(light) "#FFFFFF" else "#14171F",foreground=if(light) "#111318" else "#F4F6FA",
            secondary=if(light) "#646975" else "#8E95A5")
    }
    return copy(scheme=value,background=if(light) "#FAFAFA" else "#121212",
        card=if(light) "#E9E9EC" else "#292929",foreground=if(light) "#151517" else "#FFFFFF",
        secondary=if(light) "#56565C" else "#B3B3B3")
}

fun parseLook(raw: String): Look {
    val obj = json.parseToJsonElement(raw).jsonObject
    if ("mode" in obj) return json.decodeFromString<Look>(raw).checked().portable()
    // SoundCloud Desktop's theme.json interchange fields. CSS and executable content are never loaded.
    fun value(key: String) = obj[key]?.jsonPrimitive?.contentOrNull
    val scheme = if (value("scheme")=="white") "light" else "dark"
    val background = requireNotNull(value("background"))
    val accent = requireNotNull(value("accent"))
    val known = presets.firstOrNull { it.name.equals(value("name"),true) }
    val start = if (known == null) initialLook.switchScheme(scheme) else initialLook.colors(known)
    return start.copy(name=value("name") ?: "Custom",mode="wave",scheme=scheme,
        accent=accent,background=background,font=value("font")?.takeIf { it in fonts } ?: "inter").checked().portable()
}

object AppearanceFiles {
    suspend fun readTheme(context: Context, uri: Uri): Look = withContext(Dispatchers.IO) {
        checkNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { input ->
            val buffer = CharArray(4096)
            val text = StringBuilder()
            while (true) {
                val n=input.read(buffer)
                if (n<0) break
                require(text.length+n<=256*1024)
                text.append(buffer,0,n)
            }
            parseLook(text.toString().removePrefix("\uFEFF"))
        }
    }

    suspend fun writeTheme(context: Context, uri: Uri, look: Look) = withContext(Dispatchers.IO) {
        checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {
            it.write(json.encodeToString(look.checked().portable()))
        }
    }

    fun file(context: Context, id: String) = File(File(context.filesDir,"appearance"),id)
    suspend fun add(context: Context, uri: Uri, font: Boolean): String = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val dst = file(context,id)
        dst.parentFile!!.mkdirs()
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                dst.outputStream().use { out ->
                    val bytes = ByteArray(16384)
                    var size = 0L
                    while (true) {
                        val count = input.read(bytes)
                        if (count < 0) break
                        size += count
                        require(size <= 24 * 1024 * 1024)
                        out.write(bytes,0,count)
                    }
                }
            }
            if (font) Typeface.createFromFile(dst) else {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds=true }
                BitmapFactory.decodeFile(dst.absolutePath,options)
                require(options.outWidth>0 && options.outHeight>0)
            }
            id
        } catch (e: Exception) { dst.delete(); throw e }
    }
}
