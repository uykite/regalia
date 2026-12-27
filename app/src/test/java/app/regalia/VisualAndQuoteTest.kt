package app.regalia

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.Look
import app.regalia.data.parseLook
import app.regalia.domain.Track
import app.regalia.domain.json
import app.regalia.playback.AudioLevels
import app.regalia.ui.AuraPalette
import app.regalia.ui.QuoteCardStyle
import app.regalia.ui.liveAuraEnergy
import app.regalia.ui.renderQuoteCardBitmap
import app.regalia.ui.saveQuoteCardPng
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualAndQuoteTest {

    private val sampleTrack = Track(
        id = "sc:42",
        title = "Midnight Echoes Over The City Lights",
        artist = "Regalia Ensemble",
        url = "https://soundcloud.com/test/midnight",
        duration = 210_000L
    )

    private val samplePalette = AuraPalette(
        primary = Color(0xFF3A7DFF),
        secondary = Color(0xFF7B4DFF),
        accent = Color(0xFF7AB8FF),
        bgTop = Color(0xFF101C3A),
        bgMid = Color(0xFF0D1429),
        bgBottom = Color(0xFF070A12)
    )

    @Test fun liveAuraEnergyUsesRealtimeBassWhenPlayingAndFallsBackSafely() {
        val hot = AudioLevels(rms = 0.6f, bass = 0.9f, mid = 0.4f, treble = 0.3f)
        // Paused always returns idle floor
        assertEquals(0.08f, liveAuraEnergy(false, true, hot, 0.7f), 1e-5f)
        // Active DSP with visualizer on uses bass*0.65 + rms*0.35
        val expected = (0.9f * 0.65f + 0.6f * 0.35f).coerceIn(0.12f, 1.0f)
        assertEquals(expected, liveAuraEnergy(true, true, hot, 0.2f), 1e-5f)
        // Visualizer disabled uses fallback waveform sample
        assertEquals(0.42f, liveAuraEnergy(true, false, hot, 0.42f), 1e-5f)
        // ZERO DSP levels falls back to waveform sample
        assertEquals(0.35f, liveAuraEnergy(true, true, AudioLevels.ZERO, 0.35f), 1e-5f)
    }

    @Test fun quoteCardRendererCreatesDistinctNonBlankBitmapsForAllStyles() {
        val cover = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            val c = Canvas(this)
            c.drawColor(android.graphics.Color.rgb(40, 120, 250))
        }
        val lines = listOf(
            "Ночной город светит тысячей огней и не спит до рассвета",
            "Мы едем сквозь неон навстречу новому дню и тишине",
            "Звук заполняет воздух мягким тёплым басом",
            "И эта ночь останется в памяти навсегда"
        )

        val rendered = QuoteCardStyle.entries.map { style ->
            val bmp = renderQuoteCardBitmap(
                song = sampleTrack,
                lines = lines,
                style = style,
                cover = if (style == QuoteCardStyle.BENTO_DARK) null else cover,
                palette = samplePalette
            )
            assertEquals(1080, bmp.width)
            assertEquals(1350, bmp.height)
            assertEquals(Bitmap.Config.ARGB_8888, bmp.config)

            val cornerPixel = bmp.getPixel(10, 10)
            val cardPixel = bmp.getPixel(540, 675)
            // Verify bitmap has varied pixels (not blank/solid)
            val unique = hashSetOf<Int>()
            for (y in 0 until bmp.height step 45) {
                for (x in 0 until bmp.width step 45) {
                    unique.add(bmp.getPixel(x, y))
                }
            }
            assertTrue("Style $style rendered too few distinct colors: ${unique.size}", unique.size > 4)
            bmp.recycle()
            style to (cornerPixel to cardPixel)
        }.toMap()

        // Different styles must have distinct outer background colors
        assertNotEquals(
            rendered[QuoteCardStyle.COVER_GRADIENT]!!.first,
            rendered[QuoteCardStyle.MINIMAL_LIGHT]!!.first
        )
        assertNotEquals(
            rendered[QuoteCardStyle.BENTO_DARK]!!.first,
            rendered[QuoteCardStyle.MINIMAL_LIGHT]!!.first
        )
        cover.recycle()
    }

    @Test fun saveQuoteCardPngWritesValidPngFileAndPrunesOldFiles() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val quotesDir = File(context.cacheDir, "quotes").apply { deleteRecursively(); mkdirs() }
        // Seed 12 stale files to verify pruning down to 10
        for (i in 0 until 12) {
            File(quotesDir, "old-$i.png").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(1_000L + i * 100L)
            }
        }
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.BLUE)
        val saved = saveQuoteCardPng(context, bmp)
        bmp.recycle()

        assertTrue(saved.exists())
        val bytes = saved.readBytes()
        assertTrue("PNG must be non-empty", bytes.size > 8)
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])

        val remaining = quotesDir.listFiles()?.filter { it.name.endsWith(".png") }.orEmpty()
        assertTrue("Expected pruning to <= 10 PNGs, got ${remaining.size}", remaining.size <= 10)
    }

    @Test fun legacyLookJsonDefaultsVisualizerAndSpectrumEnabled() {
        val base = Look().style("bento").checked()
        val legacyJson = json.encodeToString(base)
            .replace(",\"visualizer\":true", "")
            .replace(",\"spectrum\":true", "")
        val parsed = parseLook(legacyJson)
        assertTrue(parsed.visualizer)
        assertTrue(parsed.spectrum)

        val disabled = base.copy(visualizer = false, spectrum = false)
        val roundTrip = parseLook(json.encodeToString(disabled))
        assertFalse(roundTrip.visualizer)
        assertFalse(roundTrip.spectrum)
    }
}
