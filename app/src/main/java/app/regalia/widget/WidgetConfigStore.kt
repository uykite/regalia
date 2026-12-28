package app.regalia.widget

import android.content.Context
import app.regalia.domain.json
import kotlinx.serialization.encodeToString

internal object WidgetConfigStore {
    private const val PREFS = "regalia_widget_configs"
    private const val KEY_PREFIX = "cfg_"
    private const val PENDING_PREFIX = "pending_"

    fun get(context: Context, appWidgetId: Int, fallbackKind: WidgetKind? = null): WidgetConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("$KEY_PREFIX$appWidgetId", null)
        if (raw != null) {
            runCatching { json.decodeFromString<WidgetConfig>(raw).clamped() }
                .getOrNull()
                ?.let { return it }
        }
        if (fallbackKind != null) {
            return getPending(context, fallbackKind) ?: WidgetConfig()
        }
        return WidgetConfig()
    }

    fun save(context: Context, appWidgetId: Int, config: WidgetConfig) {
        val encoded = json.encodeToString(config.clamped())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_PREFIX$appWidgetId", encoded)
            .apply()
    }

    fun delete(context: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (id in appWidgetIds) editor.remove("$KEY_PREFIX$id")
        editor.apply()
    }

    fun setPending(context: Context, kind: WidgetKind, config: WidgetConfig) {
        val encoded = json.encodeToString(config.clamped())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("$PENDING_PREFIX${kind.id}", encoded)
            .apply()
    }

    fun getPending(context: Context, kind: WidgetKind): WidgetConfig? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("$PENDING_PREFIX${kind.id}", null) ?: return null
        return runCatching { json.decodeFromString<WidgetConfig>(raw).clamped() }.getOrNull()
    }

    fun consumePending(context: Context, kind: WidgetKind): WidgetConfig {
        val pending = getPending(context, kind)
        if (pending != null) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove("$PENDING_PREFIX${kind.id}")
                .apply()
            return pending
        }
        return WidgetConfig()
    }

    fun bindPendingToWidget(context: Context, appWidgetId: Int, kind: WidgetKind): WidgetConfig {
        val cfg = consumePending(context, kind)
        save(context, appWidgetId, cfg)
        return cfg
    }

    fun hasConfig(context: Context, appWidgetId: Int): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains("$KEY_PREFIX$appWidgetId")
}
