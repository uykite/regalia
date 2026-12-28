package app.regalia

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import app.regalia.domain.TrackMood
import app.regalia.domain.json
import app.regalia.widget.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetSuiteTest {

    @Test fun allEightWidgetKindsBuildForAllStylesAndBreakpoints() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cover = createDemoCoverBitmap(180)
        val snap = ensurePreviewSnapshot(WidgetSnapshot())

        for (style in WidgetThemeStyle.entries) {
            val cfg = WidgetConfig(style = style, showWaveform = true, showLyrics = true, deckSkin = DeckSkin.VINYL)
            for (kind in WidgetKind.entries) {
                val opts = Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 200)
                }
                val rv = RegaliaWidgetUpdater.buildViewsForKind(context, kind, opts, snap, cfg, cover)
                assertNotNull("RemoteViews null for $kind / $style", rv)
                assertTrue("Invalid layoutId for $kind", rv.layoutId != 0)
            }
        }

        // Player size breakpoints
        val mini = RegaliaWidgetUpdater.buildPlayerViews(
            context,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 140)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64)
            },
            snap, cover
        )
        assertEquals(R.layout.widget_player_mini, mini.layoutId)

        val compact = RegaliaWidgetUpdater.buildPlayerViews(
            context,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64)
            },
            snap, cover
        )
        assertEquals(R.layout.widget_player_compact, compact.layoutId)

        val large = RegaliaWidgetUpdater.buildPlayerViews(
            context,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130)
            },
            snap, cover
        )
        assertEquals(R.layout.widget_player_large, large.layoutId)

        val tall = RegaliaWidgetUpdater.buildPlayerViews(
            context,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 210)
            },
            snap, cover
        )
        assertEquals(R.layout.widget_player_tall, tall.layoutId)
    }

    @Test fun configStoreRoundTripsAndDeletesAndBindsPending() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cfg = WidgetConfig(
            style = WidgetThemeStyle.GLASS,
            opacity = 72,
            cornerRadiusDp = 28,
            showWaveform = false,
            showLyrics = true,
            deckSkin = DeckSkin.CASSETTE,
            shelfSource = ShelfSource.REPLAY_MIX,
            statsPeriod = WidgetStatsPeriod.DAYS_30
        )
        WidgetConfigStore.save(context, 42, cfg)
        assertEquals(cfg, WidgetConfigStore.get(context, 42))

        WidgetConfigStore.setPending(context, WidgetKind.VINYL, cfg.copy(deckSkin = DeckSkin.CD))
        val bound = WidgetConfigStore.bindPendingToWidget(context, 99, WidgetKind.VINYL)
        assertEquals(DeckSkin.CD, bound.deckSkin)
        assertEquals(DeckSkin.CD, WidgetConfigStore.get(context, 99).deckSkin)
        assertNull(WidgetConfigStore.getPending(context, WidgetKind.VINYL))

        WidgetConfigStore.delete(context, intArrayOf(42, 99))
        assertFalse(WidgetConfigStore.hasConfig(context, 42))
        assertFalse(WidgetConfigStore.hasConfig(context, 99))
    }

    @Test fun snapshotSerializesAndDiskCachePersistsAcrossMemoryClear() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = ensurePreviewSnapshot(WidgetSnapshot(art = "https://i1.sndcdn.com/artworks-test.jpg"))
        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<WidgetSnapshot>(encoded)
        assertEquals(original, decoded)

        val bmp = createDemoCoverBitmap(200)
        WidgetDiskCache.putBitmap(context, original.art, bmp, isCurrent = true)
        WidgetDiskCache.clearMemory()

        val loaded = WidgetDiskCache.loadBitmap(context, original.art)
        assertNotNull(loaded)
        assertTrue(loaded!!.width > 0 && loaded.height > 0)

        val fallback = WidgetDiskCache.loadCurrentFallback(context)
        assertNotNull(fallback)
    }

    @Test fun artRendererGeneratesAllSkinsMoodsWaveformAndChart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cover = createDemoCoverBitmap(200)
        val snap = ensurePreviewSnapshot(WidgetSnapshot())
        val cfg = WidgetConfig(style = WidgetThemeStyle.AUTO_COVER)
        val pal = WidgetArtRenderer.resolvePalette(context, cfg, cover, snap)

        for (skin in DeckSkin.entries) {
            val bmp = WidgetArtRenderer.renderDeckArtwork(skin, cover, pal, 220, true, 35f, "Midnight", "Kaito")
            assertEquals(220, bmp.width)
            assertEquals(220, bmp.height)
        }
        for (mood in TrackMood.entries) {
            val aura = WidgetArtRenderer.renderAuraBackground(240, 240, mood.id, cover, pal, cfg, 32f)
            assertEquals(240, aura.width)
            assertEquals(240, aura.height)
        }
        val wave = WidgetArtRenderer.renderWaveformBitmap(List(44) { 0.5f }, 0.4f, 260, 28, pal.accent, pal.muted)
        assertEquals(260, wave.width)
        val chart = WidgetArtRenderer.renderStatsChartBitmap(List(14) { it + 1 }, 240, 120, pal.accent, pal.muted)
        assertEquals(240, chart.width)
    }
}
