package app.regalia

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Looper
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import app.regalia.data.MixRow
import app.regalia.data.SpotifyWebSession
import app.regalia.domain.Hit
import app.regalia.domain.Kind
import app.regalia.domain.Source
import app.regalia.domain.SpotifyPlaylistSummary
import app.regalia.domain.SpotifyProfile
import app.regalia.domain.Track
import app.regalia.domain.TrackMood
import app.regalia.domain.WaveCharacter
import app.regalia.domain.WaveConfig
import app.regalia.domain.WaveReason
import app.regalia.domain.json
import app.regalia.playback.Now
import app.regalia.playback.Position
import app.regalia.ui.Feed
import app.regalia.ui.MusicViewModel
import app.regalia.ui.SearchState
import app.regalia.ui.SpotifyOverviewState
import app.regalia.ui.WaveUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Generates curated Regalia 1.1 showcase screenshots using procedural editorial
 * cover artwork and populated local UI state.
 *
 * Run with:
 *   .\gradlew.bat testDebugUnitTest --tests app.regalia.ShowcaseScreenshotsTest '-Dregalia.showcase=true' --console=plain
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w412dp-h892dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShowcaseScreenshotsTest {
    @get:Rule(order = 0) val session = BindPlayer()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    private fun awaitState(timeout: Long, check: () -> Boolean) {
        val deadline = System.nanoTime() + timeout * 1_000_000L
        while (!check() && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(32)
            Thread.sleep(24)
        }
        ui.waitForIdle()
        Assert.assertTrue("Android state did not update in $timeout ms", check())
    }

    private fun settle(frames: Int = 18, stepMs: Long = 100L) {
        repeat(frames) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(stepMs)
            Thread.sleep(45)
        }
        ui.waitForIdle()
    }

    private fun statusInset(dp: Int = 34) {
        ui.runOnIdle {
            val root = ui.activity.window.decorView
            val top = (dp * root.resources.displayMetrics.density).toInt()
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, top, 0, 0))
                .setVisible(WindowInsets.Type.statusBars(), true)
                .build()
            root.dispatchApplyWindowInsets(insets)
        }
        ui.waitForIdle()
    }

    private fun capture(name: String) {
        val dir = File("build/screenshots/showcase").apply { mkdirs() }
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            bmp
        }
        val targetWidth = 824
        val targetHeight = (bitmap.height.toLong() * targetWidth / bitmap.width).toInt()
        File(dir, "$name.png").outputStream().use {
            Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun awaitCover(id: String) {
        awaitState(15_000) {
            ui.onAllNodesWithTag("loaded-cover-$id", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun generateArtworks(): Map<String, String> {
        val dir = File(ui.activity.cacheDir, "showcase_art").apply { mkdirs() }
        val specs = listOf("horizon", "pulse", "aura", "mist", "drive", "velvet", "cobalt", "flare")
        val out = linkedMapOf<String, String>()
        specs.forEachIndexed { idx, name ->
            val file = File(dir, "$name.png")
            val bmp = renderCover(name, seed = 1337L + idx * 97L)
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            out[name] = file.toURI().toString()
        }
        return out
    }

    private fun addGrain(bitmap: Bitmap, seed: Long, strength: Int = 10) {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val rng = Random(seed)
        for (i in pixels.indices) {
            val c = pixels[i]
            val delta = rng.nextInt(strength * 2 + 1) - strength
            val r = (Color.red(c) + delta).coerceIn(0, 255)
            val g = (Color.green(c) + delta).coerceIn(0, 255)
            val b = (Color.blue(c) + delta).coerceIn(0, 255)
            pixels[i] = Color.argb(255, r, g, b)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun renderCover(style: String, seed: Long): Bitmap {
        val s = 512
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val sf = s.toFloat()

        fun radial(cx: Float, cy: Float, r: Float, colors: IntArray, stops: FloatArray? = null) {
            p.shader = RadialGradient(cx, cy, r, colors, stops, Shader.TileMode.CLAMP)
            p.style = Paint.Style.FILL
            c.drawRect(0f, 0f, sf, sf, p)
            p.shader = null
        }

        fun linear(
            x0: Float,
            y0: Float,
            x1: Float,
            y1: Float,
            colors: IntArray,
            stops: FloatArray? = null,
            rect: RectF = RectF(0f, 0f, sf, sf)
        ) {
            p.shader = LinearGradient(x0, y0, x1, y1, colors, stops, Shader.TileMode.CLAMP)
            p.style = Paint.Style.FILL
            c.drawRect(rect, p)
            p.shader = null
        }

        when (style) {
            "horizon" -> {
                // Obsidian sky with vivid warm coral/amber sunset orb and crisp perspective horizon
                linear(0f, 0f, 0f, sf, intArrayOf(0xFF0E0916.toInt(), 0xFF2B1124.toInt(), 0xFF6B1E28.toInt(), 0xFF14080C.toInt()), floatArrayOf(0f, 0.36f, 0.64f, 1f))
                radial(sf * 0.50f, sf * 0.50f, sf * 0.62f, intArrayOf(0xFFFF8F4C.toInt(), 0xCCFF4D24.toInt(), 0x44A11B3F.toInt(), 0x00000000), floatArrayOf(0f, 0.28f, 0.62f, 1f))
                // Glowing sun disc
                p.shader = LinearGradient(sf * 0.5f, sf * 0.24f, sf * 0.5f, sf * 0.68f, intArrayOf(0xFFFFF2C2.toInt(), 0xFFFF9142.toInt(), 0xFFFF2F56.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(sf * 0.50f, sf * 0.48f, sf * 0.23f, p)
                p.shader = null
                // Horizon band & subtle reflective water lines
                linear(
                    0f, sf * 0.56f, 0f, sf,
                    intArrayOf(0xFF170812.toInt(), 0xFF2C0D18.toInt(), 0xFF070509.toInt()),
                    floatArrayOf(0f, 0.25f, 1f),
                    RectF(0f, sf * 0.56f, sf, sf)
                )
                p.style = Paint.Style.FILL
                for (i in 0..14) {
                    val y = sf * (0.575f + i * i * 0.0020f)
                    val halfW = sf * (0.24f - i * 0.011f).coerceAtLeast(0.03f)
                    p.color = Color.argb((170 - i * 10).coerceAtLeast(18), 255, 162 - i * 5, 92)
                    c.drawRoundRect(RectF(sf * 0.5f - halfW, y, sf * 0.5f + halfW, y + (3f + i * 0.35f)), 8f, 8f, p)
                }
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2f
                p.color = 0x55FFD1A1
                c.drawLine(0f, sf * 0.56f, sf, sf * 0.56f, p)
                // Soft concentric halo ring
                p.strokeWidth = 2.5f
                p.color = 0x33FFFFFF
                c.drawCircle(sf * 0.50f, sf * 0.48f, sf * 0.33f, p)
            }

            "pulse" -> {
                // Midnight indigo with electric cyan/violet aurora rings and diagonal light beam
                linear(0f, 0f, sf, sf, intArrayOf(0xFF070B1E.toInt(), 0xFF0E1338.toInt(), 0xFF1B0F3A.toInt()))
                radial(sf * 0.22f, sf * 0.20f, sf * 0.70f, intArrayOf(0xCC00E5FF.toInt(), 0x442979FF.toInt(), 0x00000000), floatArrayOf(0f, 0.40f, 1f))
                radial(sf * 0.80f, sf * 0.78f, sf * 0.68f, intArrayOf(0xDD9C4DFF.toInt(), 0x445E2BFF.toInt(), 0x00000000), floatArrayOf(0f, 0.42f, 1f))
                // Luminous sweep rings
                val sweep = SweepGradient(sf * 0.5f, sf * 0.5f, intArrayOf(0xFF00F0FF.toInt(), 0xFF7B61FF.toInt(), 0xFFFF52D9.toInt(), 0xFF00F0FF.toInt()), null)
                p.shader = sweep
                p.style = Paint.Style.STROKE
                listOf(0.16f to 16f, 0.24f to 5f, 0.32f to 2.5f, 0.40f to 1.5f).forEachIndexed { i, (rf, sw) ->
                    p.strokeWidth = sw
                    p.alpha = 230 - i * 48
                    c.drawCircle(sf * 0.5f, sf * 0.5f, sf * rf, p)
                }
                p.shader = null
                p.alpha = 255
                // Soft inner glass core
                p.style = Paint.Style.FILL
                p.shader = RadialGradient(sf * 0.45f, sf * 0.43f, sf * 0.16f, intArrayOf(0xFFFFFFFF.toInt(), 0xFF66F3FF.toInt(), 0x220A1026), floatArrayOf(0f, 0.28f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(sf * 0.5f, sf * 0.5f, sf * 0.13f, p)
                p.shader = null
            }

            "aura" -> {
                // Deep plum obsidian with luminous magenta/lavender prism facets & bokeh
                linear(0f, sf, sf, 0f, intArrayOf(0xFF0B0714.toInt(), 0xFF210E36.toInt(), 0xFF140821.toInt()))
                radial(sf * 0.68f, sf * 0.30f, sf * 0.68f, intArrayOf(0xEEFF4DA6.toInt(), 0x66A855F7.toInt(), 0x00000000), floatArrayOf(0f, 0.38f, 1f))
                radial(sf * 0.28f, sf * 0.72f, sf * 0.62f, intArrayOf(0xCC7C4DFF.toInt(), 0x5538BDF8.toInt(), 0x00000000), floatArrayOf(0f, 0.45f, 1f))
                // Translucent layered glass ribbons
                p.style = Paint.Style.FILL
                val path1 = Path().apply {
                    moveTo(sf * 0.12f, sf * 0.78f)
                    cubicTo(sf * 0.24f, sf * 0.22f, sf * 0.66f, sf * 0.16f, sf * 0.90f, sf * 0.42f)
                    cubicTo(sf * 0.72f, sf * 0.80f, sf * 0.36f, sf * 0.88f, sf * 0.12f, sf * 0.78f)
                    close()
                }
                p.shader = LinearGradient(sf * 0.12f, sf * 0.20f, sf * 0.90f, sf * 0.80f, intArrayOf(0x77FFFFFF, 0x44FF66C4, 0x337C4DFF), null, Shader.TileMode.CLAMP)
                c.drawPath(path1, p)
                p.shader = null
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3f
                p.color = 0x88FFFFFF.toInt()
                c.drawPath(path1, p)
                // Organic aura outline
                val orbit = Path().apply {
                    val pts = 120
                    for (i in 0..pts) {
                        val a = i * 2.0 * PI / pts
                        val r = sf * (0.31f + 0.035f * sin(a * 3.0) + 0.018f * cos(a * 5.0))
                        val x = (sf * 0.50f + r * cos(a)).toFloat()
                        val y = (sf * 0.50f + r * sin(a)).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }
                p.strokeWidth = 10f
                p.color = 0x44FF7AC6
                c.drawPath(orbit, p)
                p.strokeWidth = 2.5f
                p.color = 0xCCFFD8F0.toInt()
                c.drawPath(orbit, p)
            }

            "mist" -> {
                // Deep slate-teal with emerald/mint atmospheric mist & minimalist crescent
                linear(0f, 0f, sf * 0.4f, sf, intArrayOf(0xFF06161B.toInt(), 0xFF0B2B31.toInt(), 0xFF071317.toInt()))
                radial(sf * 0.54f, sf * 0.38f, sf * 0.65f, intArrayOf(0xCC2DD4BF.toInt(), 0x5514B8A6.toInt(), 0x00000000), floatArrayOf(0f, 0.42f, 1f))
                radial(sf * 0.18f, sf * 0.80f, sf * 0.55f, intArrayOf(0x9938BDF8.toInt(), 0x00000000), floatArrayOf(0f, 1f))
                // Layered mist waves
                p.style = Paint.Style.FILL
                for (layer in 0..3) {
                    val baseY = sf * (0.56f + layer * 0.095f)
                    val path = Path().apply {
                        moveTo(0f, sf)
                        lineTo(0f, baseY)
                        cubicTo(sf * 0.33f, baseY - 38f + layer * 8f, sf * 0.66f, baseY + 42f - layer * 6f, sf, baseY - 12f)
                        lineTo(sf, sf)
                        close()
                    }
                    val alpha = 75 + layer * 42
                    p.color = Color.argb(alpha, 10 + layer * 4, 48 + layer * 10, 56 + layer * 12)
                    c.drawPath(path, p)
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 2f
                    p.color = Color.argb(95 - layer * 18, 125, 249, 224)
                    c.drawPath(path, p)
                    p.style = Paint.Style.FILL
                }
                // Minimal glowing moon
                radial(sf * 0.52f, sf * 0.36f, sf * 0.24f, intArrayOf(0xFFF0FDFA.toInt(), 0x995EEAD4.toInt(), 0x00000000), floatArrayOf(0f, 0.45f, 1f))
                p.color = 0xFFE6FFFA.toInt()
                c.drawCircle(sf * 0.52f, sf * 0.36f, sf * 0.115f, p)
            }

            "drive" -> {
                // Warm charcoal obsidian with copper/orange vinyl arc & dramatic rim lighting
                linear(0f, 0f, sf, sf, intArrayOf(0xFF120C0A.toInt(), 0xFF28130C.toInt(), 0xFF0A0809.toInt()))
                radial(sf * 0.72f, sf * 0.30f, sf * 0.72f, intArrayOf(0xEEFF6B1A.toInt(), 0x55FF3D00.toInt(), 0x00000000), floatArrayOf(0f, 0.42f, 1f))
                radial(sf * 0.18f, sf * 0.84f, sf * 0.55f, intArrayOf(0x88FFB74D.toInt(), 0x00000000), floatArrayOf(0f, 1f))
                // Abstract vinyl grooves offset
                p.style = Paint.Style.STROKE
                for (i in 0..18) {
                    val r = sf * (0.20f + i * 0.022f)
                    p.strokeWidth = if (i % 4 == 0) 2.5f else 1.1f
                    p.color = Color.argb(if (i % 4 == 0) 95 else 42, 255, 196, 140)
                    c.drawCircle(sf * 0.58f, sf * 0.56f, r, p)
                }
                // Warm center disc
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(sf * 0.38f, sf * 0.36f, sf * 0.78f, sf * 0.76f, intArrayOf(0xFFFFB74D.toInt(), 0xFFFF5500.toInt(), 0xFF9E1F00.toInt()), null, Shader.TileMode.CLAMP)
                c.drawCircle(sf * 0.58f, sf * 0.56f, sf * 0.17f, p)
                p.shader = null
                p.color = 0xFF140B08.toInt()
                c.drawCircle(sf * 0.58f, sf * 0.56f, sf * 0.036f, p)
                // Crisp specular highlight arc
                p.style = Paint.Style.STROKE
                p.strokeWidth = 6f
                p.color = 0x88FFE0B2.toInt()
                c.drawArc(RectF(sf * 0.30f, sf * 0.28f, sf * 0.86f, sf * 0.84f), 205f, 72f, false, p)
            }

            "velvet" -> {
                // Deep burgundy-navy with soft rose-coral glowing sphere & fine orbital arcs
                linear(0f, 0f, sf, sf, intArrayOf(0xFF0E0B1D.toInt(), 0xFF2B1026.toInt(), 0xFF120A16.toInt()))
                radial(sf * 0.48f, sf * 0.48f, sf * 0.68f, intArrayOf(0xDDFF5C77.toInt(), 0x55C23B78.toInt(), 0x00000000), floatArrayOf(0f, 0.40f, 1f))
                p.style = Paint.Style.FILL
                p.shader = RadialGradient(sf * 0.42f, sf * 0.38f, sf * 0.30f, intArrayOf(0xFFFFE4E6.toInt(), 0xFFFF6B8A.toInt(), 0xFF6B1839.toInt()), floatArrayOf(0f, 0.46f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(sf * 0.50f, sf * 0.50f, sf * 0.22f, p)
                p.shader = null
                // Tilted elliptical orbit rings
                c.save()
                c.rotate(-24f, sf * 0.5f, sf * 0.5f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3.5f
                p.color = 0xAAFFD1DC.toInt()
                c.drawOval(RectF(sf * 0.12f, sf * 0.39f, sf * 0.88f, sf * 0.61f), p)
                p.strokeWidth = 1.6f
                p.color = 0x55FFFFFF
                c.drawOval(RectF(sf * 0.06f, sf * 0.34f, sf * 0.94f, sf * 0.66f), p)
                c.restore()
            }

            "cobalt" -> {
                // Deep space blue with icy cyan luminous wave ribbons
                linear(0f, 0f, sf, sf, intArrayOf(0xFF040918.toInt(), 0xFF0A1E46.toInt(), 0xFF061229.toInt()))
                radial(sf * 0.78f, sf * 0.22f, sf * 0.62f, intArrayOf(0xCC38BDF8.toInt(), 0x442563EB.toInt(), 0x00000000), floatArrayOf(0f, 0.45f, 1f))
                radial(sf * 0.20f, sf * 0.82f, sf * 0.60f, intArrayOf(0xAA6366F1.toInt(), 0x00000000), floatArrayOf(0f, 1f))
                p.style = Paint.Style.STROKE
                for (i in 0..11) {
                    val path = Path()
                    val yOff = sf * (0.28f + i * 0.045f)
                    for (x in 0..s step 8) {
                        val xf = x.toFloat()
                        val yf = yOff + sin(xf / sf * 2.0 * PI * 1.4 + i * 0.42).toFloat() * (34f + i * 2.5f)
                        if (x == 0) path.moveTo(xf, yf) else path.lineTo(xf, yf)
                    }
                    p.strokeWidth = if (i == 5 || i == 6) 4.5f else 2f
                    p.color = Color.argb(210 - kotlin.math.abs(i - 5) * 26, 125, 226, 255)
                    c.drawPath(path, p)
                }
            }

            else -> {
                // "flare": obsidian solar eclipse with golden-amber/vermilion corona
                linear(0f, 0f, sf, sf, intArrayOf(0xFF09070B.toInt(), 0xFF1A0F0A.toInt(), 0xFF070609.toInt()))
                radial(sf * 0.50f, sf * 0.50f, sf * 0.62f, intArrayOf(0xFFFFD166.toInt(), 0xCCFF6B1A.toInt(), 0x33D62828.toInt(), 0x00000000), floatArrayOf(0f, 0.36f, 0.66f, 1f))
                p.style = Paint.Style.STROKE
                p.strokeWidth = 22f
                p.color = 0x55FFB703
                c.drawCircle(sf * 0.50f, sf * 0.50f, sf * 0.245f, p)
                p.strokeWidth = 5f
                p.color = 0xEEFFF3C4.toInt()
                c.drawCircle(sf * 0.50f, sf * 0.50f, sf * 0.240f, p)
                // Dark eclipse core
                p.style = Paint.Style.FILL
                p.color = 0xFF0B0709.toInt()
                c.drawCircle(sf * 0.50f, sf * 0.50f, sf * 0.228f, p)
                // Rim diamond flare
                radial(sf * 0.67f, sf * 0.33f, sf * 0.16f, intArrayOf(0xFFFFFFFF.toInt(), 0xCCFFD166.toInt(), 0x00000000), floatArrayOf(0f, 0.25f, 1f))
            }
        }

        // Subtle vignette for polish
        radial(sf * 0.5f, sf * 0.5f, sf * 0.78f, intArrayOf(0x00000000, 0x00000000, 0x66050508), floatArrayOf(0f, 0.68f, 1f))
        addGrain(bmp, seed, strength = 7)
        return bmp
    }

    @Test fun generateShowcase() {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.showcase"))

        val arts = generateArtworks()
        fun art(key: String) = arts.getValue(key)

        val afterglow = Track("sc:9001", "Afterglow", "Kestrel", "https://soundcloud.com/kestrel/afterglow", art("horizon"), 222_000L, verified = true)
        val neonTides = Track("sc:9002", "Neon Tides", "Sora & Kaito", "https://soundcloud.com/sora/neon-tides", art("pulse"), 204_000L, verified = true)
        val velvetStatic = Track("sc:9003", "Velvet Static", "Nora Vale", "https://soundcloud.com/nora/velvet-static", art("aura"), 248_000L, verified = true)
        val glassHorizon = Track("sc:9004", "Glass Horizon", "Mirelle", "https://soundcloud.com/mirelle/glass-horizon", art("mist"), 235_000L, verified = true)
        val midnightLoop = Track("sc:9005", "Midnight Loop", "Vesper", "https://soundcloud.com/vesper/midnight-loop", art("drive"), 199_000L, verified = true)
        val echoChamber = Track("sc:9006", "Echo Chamber", "Lumen", "https://soundcloud.com/lumen/echo-chamber", art("velvet"), 187_000L, verified = true)
        val cobaltDrift = Track("sc:9007", "Cobalt Drift", "Arden", "https://soundcloud.com/arden/cobalt-drift", art("cobalt"), 271_000L, verified = true)
        val solarFlare = Track("sc:9008", "Solar Flare", "Helios Drift", "https://soundcloud.com/helios/solar-flare", art("flare"), 254_000L, verified = true)

        val tracks = listOf(afterglow, neonTides, velvetStatic, glassHorizon, midnightLoop, echoChamber, cobaltDrift, solarFlare)
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val store = session.playerService.library

        statusInset(34)

        runBlocking {
            tracks.forEach { store.remember(it) }
            listOf(afterglow, neonTides, velvetStatic, midnightLoop, solarFlare).forEach { store.like(it) }
            listOf(afterglow, neonTides, glassHorizon, midnightLoop).forEach { store.downloaded(it.id, true) }
            listOf(echoChamber, cobaltDrift, afterglow).forEach { store.played(it) }
            // Save playlists directly in Room to avoid emitting creation snackbars into screenshots.
            val mixes = listOf(
                "mix-drive" to ("Ночной заезд" to listOf(midnightLoop, afterglow, solarFlare, cobaltDrift)),
                "mix-focus" to ("Фокус и код" to listOf(neonTides, cobaltDrift, glassHorizon, echoChamber)),
                "mix-synth" to ("Синтвейв" to listOf(velvetStatic, solarFlare, midnightLoop, afterglow)),
                "mix-calm" to ("Спокойный вечер" to listOf(glassHorizon, echoChamber, velvetStatic, neonTides))
            )
            mixes.forEach { (id, pair) ->
                store.dao.save(MixRow(id, pair.first, json.encodeToString(pair.second.map(Track::id))))
            }
        }

        awaitState(8_000) { model.library.value.mixes.size >= 4 && model.library.value.likes.size >= 5 }

        fun rotate(shift: Int): List<Track> = tracks.drop(shift % tracks.size) + tracks.take(shift % tracks.size)

        fun setPositionAndCapture(name: String, elapsedMs: Long, durationMs: Long) {
            ui.runOnIdle { model.player.position.value = Position(elapsedMs, durationMs) }
            ui.waitForIdle()
            capture(name)
        }

        ui.runOnIdle {
            model.feed.value = Feed("all-music", tracks, loading = false)
            model.daily.value = tracks
            val mixKeys = listOf("drive", "pulse", "rap", "calm", "electronic", "hiphoprap", "pop", "rock", "danceedm", "indie")
            val rotations = mapOf(
                "drive" to 4, "pulse" to 1, "rap" to 7, "calm" to 3,
                "electronic" to 1, "hiphoprap" to 4, "pop" to 2, "rock" to 7,
                "danceedm" to 6, "indie" to 5
            )
            mixKeys.forEach { key ->
                val state = model.mixState(key) as MutableStateFlow<Feed>
                state.value = Feed(key, rotate(rotations[key] ?: 0), loading = false)
            }
            model.player.now.value = Now(tracks, index = 0, playing = true)
            model.player.position.value = Position(88_000L, 222_000L)
        }

        // 1. Home (WaveDeck)
        awaitCover(afterglow.id)
        settle(22, 110)
        setPositionAndCapture("home", 88_000L, 222_000L)

        // 2. Full-screen Player (DesktopPlayer)
        ui.onAllNodesWithText("Afterglow").onLast().performClick()
        ui.onAllNodesWithContentDescription("Свернуть плеер").fetchSemanticsNodes().let {
            if (it.isEmpty()) {
                ui.onAllNodesWithContentDescription("Открыть плеер").onLast().performClick()
            }
        }
        awaitState(5_000) { ui.onAllNodesWithContentDescription("Свернуть плеер").fetchSemanticsNodes().isNotEmpty() }
        settle(20, 110)
        setPositionAndCapture("player", 88_000L, 222_000L)

        // Collapse player
        ui.onNodeWithContentDescription("Свернуть плеер").performClick()
        settle(12, 100)

        // 3. Aura / My Wave screen (R.string.my_wave == "Аура")
        ui.runOnIdle {
            model.player.waveActive.value = true
            model.player.now.value = Now(listOf(velvetStatic, neonTides, afterglow, cobaltDrift, solarFlare), index = 0, playing = true)
            model.player.position.value = Position(94_000L, 248_000L)
            model.waveState.value = WaveUiState(
                config = WaveConfig(mood = TrackMood.NIGHT, character = WaveCharacter.UNFAMILIAR),
                reasons = mapOf(velvetStatic.id to WaveReason.MoodMatch(TrackMood.NIGHT))
            )
        }
        ui.onNodeWithContentDescription("Аура").performClick()
        awaitState(5_000) { ui.onAllNodesWithText("Velvet Static").fetchSemanticsNodes().isNotEmpty() }
        settle(24, 120)
        setPositionAndCapture("wave", 94_000L, 248_000L)

        // Back from Aura & restore default queue
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)
        ui.runOnIdle {
            model.player.waveActive.value = false
            model.player.now.value = Now(tracks, index = 0, playing = true)
            model.player.position.value = Position(88_000L, 222_000L)
        }

        // 4. Search tab (FeaturedMixes + v1.1 glowing vector GenreTiles)
        ui.onNodeWithContentDescription("Поиск").performClick()
        awaitState(10_000) {
            ui.onAllNodes(hasTestTag("loaded-cover-" + afterglow.id) and hasAnyAncestor(hasTestTag("featured-mixes")), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        settle(20, 110)
        setPositionAndCapture("search", 88_000L, 222_000L)

        // 5. Genre detail (Electronic)
        ui.onNodeWithTag("genre-electronic").performClick()
        awaitCover(neonTides.id)
        settle(20, 110)
        setPositionAndCapture("genre", 88_000L, 222_000L)
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)

        // 6. Search Results
        ui.runOnIdle {
            model.search.value = SearchState(
                query = "kestrel afterglow",
                source = Source.SC,
                kind = Kind.TRACK,
                hits = tracks.map {
                    Hit(id = it.id, name = it.title, by = it.artist, art = it.art, url = it.url, source = Source.SC, kind = Kind.TRACK, track = it, verified = it.verified)
                },
                loading = false
            )
        }
        awaitState(8_000) { ui.onAllNodesWithText("Лучшее совпадение").fetchSemanticsNodes().isNotEmpty() }
        settle(20, 110)
        setPositionAndCapture("results", 88_000L, 222_000L)
        ui.runOnIdle { model.search.value = SearchState() }
        settle(8, 80)

        // 7. Library (populated 2-column playlist grid)
        ui.onNodeWithContentDescription("Медиатека").performClick()
        awaitCover(midnightLoop.id)
        settle(22, 110)
        setPositionAndCapture("library", 88_000L, 222_000L)

        // 8. Spotify Import (R.string.from_spotify == "Spotify")
        ui.runOnIdle {
            model.spotify.saveSession(SpotifyWebSession(accessToken = "demo_token_1234567890", cookies = "sp_dc=demo"))
            model.spotify.updateProfile("Regalia Demo", "demo")
            model.spotifyOverview.value = SpotifyOverviewState(
                loading = false,
                profile = SpotifyProfile(id = "demo", displayName = "Regalia Demo"),
                items = listOf(
                    SpotifyPlaylistSummary("likes", "Любимые треки", "", 148, isLiked = true),
                    SpotifyPlaylistSummary("sp1", "Ночной город", "Regalia Demo", 42, art("drive")),
                    SpotifyPlaylistSummary("sp2", "Синтвейв и дорога", "Regalia Demo", 64, art("pulse")),
                    SpotifyPlaylistSummary("sp3", "Фокус и код", "Regalia Demo", 31, art("mist")),
                    SpotifyPlaylistSummary("sp4", "Вечерний лоу-фай", "Regalia Demo", 28, art("velvet"))
                )
            )
        }
        ui.onNodeWithText("Spotify").performClick()
        awaitState(8_000) { ui.onAllNodesWithText("Ночной город").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("Любимые треки").onLast().performClick()
        ui.onAllNodesWithText("Ночной город").onLast().performClick()
        ui.onAllNodesWithText("Синтвейв и дорога").onLast().performClick()
        settle(20, 110)
        setPositionAndCapture("spotify-import", 88_000L, 222_000L)
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)
        ui.runOnIdle { model.spotify.signOut() }

        // 9. Appearance editor
        ui.onNodeWithContentDescription("Главная").performClick()
        settle(10, 90)
        ui.onNodeWithContentDescription("Оформление").performClick()
        awaitState(6_000) { ui.onAllNodesWithText("Стиль интерфейса").fetchSemanticsNodes().isNotEmpty() }
        settle(18, 100)
        capture("appearance")

        // 10. Spotify style theme
        ui.onNodeWithTag("style-spotify").performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(10_000) { model.look.value.mode == "spotify" && ui.onAllNodesWithText("Для тебя").fetchSemanticsNodes().isNotEmpty() }
        settle(24, 120)
        setPositionAndCapture("spotify", 88_000L, 222_000L)
    }
}
