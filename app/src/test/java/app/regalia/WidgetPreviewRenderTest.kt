package app.regalia

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import app.regalia.widget.*
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w412dp-h892dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetPreviewRenderTest {

    private fun renderToFile(
        context: Context,
        name: String,
        kind: WidgetKind,
        widthDp: Int,
        heightDp: Int,
        snap: WidgetSnapshot,
        config: WidgetConfig,
        cover: Bitmap
    ) {
        val density = context.resources.displayMetrics.density
        val wPx = (widthDp * density).toInt()
        val hPx = (heightDp * density).toInt()
        val padPx = (20 * density).toInt()
        val opts = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
        }
        val rv = RegaliaWidgetUpdater.buildViewsForKind(context, kind, opts, snap, config, cover)
        val host = FrameLayout(context)
        val child = rv.apply(context, host)
        host.addView(child, FrameLayout.LayoutParams(wPx, hPx))
        host.measure(
            View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
        )
        host.layout(0, 0, wPx, hPx)

        val outW = wPx + padPx * 2
        val outH = hPx + padPx * 2
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, outW.toFloat(), outH.toFloat(),
                intArrayOf(
                    Color.parseColor("#0F172A"),
                    Color.parseColor("#1E1B4B"),
                    Color.parseColor("#0C4A6E")
                ),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), bg)
        canvas.save()
        canvas.translate(padPx.toFloat(), padPx.toFloat())
        host.draw(canvas)
        canvas.restore()

        val dir = File("build/screenshots/widgets").apply { mkdirs() }
        val file = File(dir, "$name.png")
        file.outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        assertTrue("Expected rendered PNG $file", file.exists() && file.length() > 1024L)
    }

    @Test fun renderAllEightWidgetsAndStyleShowcase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cover = createDemoCoverBitmap(320)
        val snap = ensurePreviewSnapshot(WidgetSnapshot(art = "demo://midnight"))
        val autoCfg = WidgetConfig(style = WidgetThemeStyle.AUTO_COVER, showWaveform = true, showLyrics = true)

        renderToFile(context, "01_player_compact", WidgetKind.PLAYER, 340, 74, snap, autoCfg, cover)
        renderToFile(context, "01_player_large", WidgetKind.PLAYER, 340, 152, snap, autoCfg, cover)
        renderToFile(context, "02_vinyl", WidgetKind.VINYL, 176, 176, snap, autoCfg.copy(deckSkin = DeckSkin.VINYL), cover)
        renderToFile(context, "02_cd", WidgetKind.VINYL, 176, 176, snap, autoCfg.copy(deckSkin = DeckSkin.CD), cover)
        renderToFile(context, "02_cassette", WidgetKind.VINYL, 176, 176, snap, autoCfg.copy(deckSkin = DeckSkin.CASSETTE), cover)
        renderToFile(context, "03_poster", WidgetKind.POSTER, 240, 240, snap, autoCfg, cover)
        renderToFile(context, "04_deck_queue", WidgetKind.DECK, 340, 260, snap, autoCfg, cover)
        renderToFile(context, "05_aura", WidgetKind.AURA, 176, 176, snap, autoCfg, cover)
        renderToFile(context, "06_moods", WidgetKind.MOODS, 340, 148, snap, autoCfg, cover)
        renderToFile(context, "07_shelf", WidgetKind.SHELF, 340, 160, snap, autoCfg, cover)
        renderToFile(context, "08_stats", WidgetKind.STATS, 340, 148, snap, autoCfg, cover)

        // Style showcase variants
        renderToFile(context, "style_bento_light", WidgetKind.PLAYER, 340, 152, snap, autoCfg.copy(style = WidgetThemeStyle.BENTO_LIGHT), cover)
        renderToFile(context, "style_bento_dark", WidgetKind.DECK, 340, 260, snap, autoCfg.copy(style = WidgetThemeStyle.BENTO_DARK), cover)
        renderToFile(context, "style_glass", WidgetKind.STATS, 340, 148, snap, autoCfg.copy(style = WidgetThemeStyle.GLASS, opacity = 78), cover)
    }
}
