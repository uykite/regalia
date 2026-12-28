package app.regalia.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle

abstract class BaseRegaliaWidgetProvider(internal val kind: WidgetKind) : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        RegaliaWidgetUpdater.updateKindWidgets(context, kind, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val snap = RegaliaWidgetUpdater.readSnapshot(context)
        val cfg = WidgetConfigStore.get(context, appWidgetId, kind)
        val cover = WidgetDiskCache.loadBitmap(context, snap.art, fallbackCurrent = true)
        appWidgetManager.updateAppWidget(
            appWidgetId,
            RegaliaWidgetUpdater.buildViewsForKind(context, kind, newOptions, snap, cfg, cover)
        )
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetConfigStore.delete(context, appWidgetIds)
    }
}

class RegaliaPlayerWidget : BaseRegaliaWidgetProvider(WidgetKind.PLAYER)
class RegaliaVinylWidget : BaseRegaliaWidgetProvider(WidgetKind.VINYL)
class RegaliaPosterWidget : BaseRegaliaWidgetProvider(WidgetKind.POSTER)
class RegaliaDeckWidget : BaseRegaliaWidgetProvider(WidgetKind.DECK)
class RegaliaAuraWidget : BaseRegaliaWidgetProvider(WidgetKind.AURA)
class RegaliaMoodsWidget : BaseRegaliaWidgetProvider(WidgetKind.MOODS)
class RegaliaShelfWidget : BaseRegaliaWidgetProvider(WidgetKind.SHELF)
class RegaliaStatsWidget : BaseRegaliaWidgetProvider(WidgetKind.STATS)

class WidgetPinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val kindId = intent.getStringExtra(EXTRA_WIDGET_KIND)
        val kind = WidgetKind.fromId(kindId)
        WidgetConfigStore.bindPendingToWidget(context, appWidgetId, kind)
        RegaliaWidgetUpdater.updateSingleWidget(context, appWidgetId)
    }
}
