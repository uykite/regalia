package app.regalia.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.util.LruCache
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import app.regalia.domain.TrackMood
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal data class WidgetPalette(
    val bgStart: Int,
    val bgEnd: Int,
    val glowPrimary: Int,
    val glowAccent: Int,
    val surfaceOverlay: Int,
    val border: Int,
    val fg: Int,
    val muted: Int,
    val accent: Int,
    val isLight: Boolean
)

internal object WidgetArtRenderer {
    private val paletteCache = LruCache<String, IntArray>(24)

    fun dpToPx(context: Context, dp: Float): Int =
        (dp * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    fun parseColorSafe(hex: String, fallback: Int): Int =
        runCatching { Color.parseColor(hex) }.getOrDefault(fallback)

    private fun extractCoverColors(cacheKey: String, cover: Bitmap?): IntArray? {
        if (cover == null || cover.isRecycled) return null
        if (cacheKey.isNotBlank()) {
            paletteCache.get(cacheKey)?.let { return it }
        }
        val colors = runCatching {
            val pal = Palette.from(cover).maximumColorCount(12).generate()
            val dominant = pal.getDominantColor(Color.parseColor("#142B6F"))
            val vibrant = pal.getVibrantColor(pal.getLightVibrantColor(Color.parseColor("#0066FF")))
            val dark = pal.getDarkVibrantColor(pal.getDarkMutedColor(ColorUtils.blendARGB(dominant, Color.BLACK, 0.72f)))
            intArrayOf(dominant, vibrant, dark)
        }.getOrNull() ?: return null
        if (cacheKey.isNotBlank()) paletteCache.put(cacheKey, colors)
        return colors
    }

    fun moodColors(moodId: String): Triple<Int, Int, Int> = when (TrackMood.fromId(moodId)) {
        TrackMood.AGGRESSIVE -> Triple(Color.parseColor("#2A0810"), Color.parseColor("#8A1526"), Color.parseColor("#FF453A"))
        TrackMood.ENERGETIC -> Triple(Color.parseColor("#071530"), Color.parseColor("#0B4BB3"), Color.parseColor("#00B4FF"))
        TrackMood.HAPPY -> Triple(Color.parseColor("#2A1508"), Color.parseColor("#B8501A"), Color.parseColor("#FF9F0A"))
        TrackMood.CALM -> Triple(Color.parseColor("#07201E"), Color.parseColor("#13615A"), Color.parseColor("#34D399"))
        TrackMood.SAD -> Triple(Color.parseColor("#12132B"), Color.parseColor("#333178"), Color.parseColor("#7C83FF"))
        TrackMood.NIGHT -> Triple(Color.parseColor("#09091A"), Color.parseColor("#2B1B54"), Color.parseColor("#9B6BFF"))
        null -> Triple(Color.parseColor("#0B132B"), Color.parseColor("#142B6F"), Color.parseColor("#0066FF"))
    }

    fun resolvePalette(
        context: Context,
        config: WidgetConfig,
        coverBitmap: Bitmap?,
        snap: WidgetSnapshot
    ): WidgetPalette {
        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val fallbackAccent = parseColorSafe(snap.appAccentHex, Color.parseColor("#0066FF"))

        return when (config.style) {
            WidgetThemeStyle.AUTO_COVER -> {
                val extracted = extractCoverColors(snap.art, coverBitmap)
                if (extracted != null) {
                    val dominant = extracted[0]
                    val vibrant = extracted[1]
                    val dark = extracted[2]
                    val bgStart = ColorUtils.blendARGB(dark, Color.parseColor("#0A0D14"), 0.56f)
                    val bgEnd = ColorUtils.blendARGB(dominant, Color.parseColor("#0E1320"), 0.68f)
                    val accent = if (ColorUtils.calculateLuminance(vibrant) < 0.18) {
                        ColorUtils.blendARGB(vibrant, Color.WHITE, 0.45f)
                    } else {
                        vibrant
                    }
                    WidgetPalette(
                        bgStart = bgStart,
                        bgEnd = bgEnd,
                        glowPrimary = vibrant,
                        glowAccent = ColorUtils.blendARGB(dominant, accent, 0.5f),
                        surfaceOverlay = Color.argb(46, 255, 255, 255),
                        border = Color.argb(44, 255, 255, 255),
                        fg = Color.parseColor("#F5F7FC"),
                        muted = Color.parseColor("#B6C0D4"),
                        accent = accent,
                        isLight = false
                    )
                } else {
                    WidgetPalette(
                        bgStart = Color.parseColor("#0B132B"),
                        bgEnd = Color.parseColor("#10214D"),
                        glowPrimary = Color.parseColor("#0066FF"),
                        glowAccent = Color.parseColor("#3B82F6"),
                        surfaceOverlay = Color.argb(38, 255, 255, 255),
                        border = Color.argb(40, 255, 255, 255),
                        fg = Color.parseColor("#F5F7FC"),
                        muted = Color.parseColor("#A5B4D1"),
                        accent = Color.parseColor("#0066FF"),
                        isLight = false
                    )
                }
            }

            WidgetThemeStyle.BENTO_DARK -> WidgetPalette(
                bgStart = Color.parseColor("#10131A"),
                bgEnd = Color.parseColor("#151924"),
                glowPrimary = Color.parseColor("#1E2840"),
                glowAccent = fallbackAccent,
                surfaceOverlay = Color.argb(26, 255, 255, 255),
                border = Color.argb(31, 255, 255, 255),
                fg = Color.parseColor("#FFFFFF"),
                muted = Color.parseColor("#9BA3B4"),
                accent = fallbackAccent,
                isLight = false
            )

            WidgetThemeStyle.BENTO_LIGHT -> WidgetPalette(
                bgStart = Color.parseColor("#F6F8FC"),
                bgEnd = Color.parseColor("#EDF1F9"),
                glowPrimary = Color.parseColor("#DCE6FA"),
                glowAccent = fallbackAccent,
                surfaceOverlay = Color.argb(18, 14, 17, 23),
                border = Color.argb(26, 14, 17, 23),
                fg = Color.parseColor("#0E1117"),
                muted = Color.parseColor("#5B6475"),
                accent = fallbackAccent,
                isLight = true
            )

            WidgetThemeStyle.GLASS -> WidgetPalette(
                bgStart = Color.argb(152, 22, 27, 42),
                bgEnd = Color.argb(122, 12, 16, 26),
                glowPrimary = Color.argb(120, 255, 255, 255),
                glowAccent = fallbackAccent,
                surfaceOverlay = Color.argb(56, 255, 255, 255),
                border = Color.argb(88, 255, 255, 255),
                fg = Color.parseColor("#FFFFFF"),
                muted = Color.parseColor("#D4DBE8"),
                accent = fallbackAccent,
                isLight = false
            )

            WidgetThemeStyle.MATERIAL_YOU -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val neutralBg = runCatching {
                        ContextCompat.getColor(
                            context,
                            if (isNight) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50
                        )
                    }.getOrDefault(if (isNight) Color.parseColor("#181C22") else Color.parseColor("#F4F6FA"))
                    val accent = runCatching {
                        ContextCompat.getColor(
                            context,
                            if (isNight) android.R.color.system_accent1_300 else android.R.color.system_accent1_600
                        )
                    }.getOrDefault(Color.parseColor("#0066FF"))
                    val surface2 = runCatching {
                        ContextCompat.getColor(
                            context,
                            if (isNight) android.R.color.system_neutral2_800 else android.R.color.system_neutral2_100
                        )
                    }.getOrDefault(if (isNight) Color.parseColor("#232833") else Color.parseColor("#E6EAF2"))
                    WidgetPalette(
                        bgStart = neutralBg,
                        bgEnd = surface2,
                        glowPrimary = accent,
                        glowAccent = surface2,
                        surfaceOverlay = if (isNight) Color.argb(30, 255, 255, 255) else Color.argb(20, 0, 0, 0),
                        border = if (isNight) Color.argb(38, 255, 255, 255) else Color.argb(28, 0, 0, 0),
                        fg = if (isNight) Color.parseColor("#F2F4F8") else Color.parseColor("#111318"),
                        muted = if (isNight) Color.parseColor("#A4ACB9") else Color.parseColor("#5A6272"),
                        accent = accent,
                        isLight = !isNight
                    )
                } else {
                    if (isNight) {
                        WidgetPalette(
                            bgStart = Color.parseColor("#10131A"),
                            bgEnd = Color.parseColor("#171C28"),
                            glowPrimary = fallbackAccent,
                            glowAccent = Color.parseColor("#273046"),
                            surfaceOverlay = Color.argb(28, 255, 255, 255),
                            border = Color.argb(32, 255, 255, 255),
                            fg = Color.parseColor("#FFFFFF"),
                            muted = Color.parseColor("#9BA3B4"),
                            accent = fallbackAccent,
                            isLight = false
                        )
                    } else {
                        WidgetPalette(
                            bgStart = Color.parseColor("#F6F8FC"),
                            bgEnd = Color.parseColor("#ECEFF6"),
                            glowPrimary = fallbackAccent,
                            glowAccent = Color.parseColor("#D9E2F5"),
                            surfaceOverlay = Color.argb(18, 14, 17, 23),
                            border = Color.argb(24, 14, 17, 23),
                            fg = Color.parseColor("#0E1117"),
                            muted = Color.parseColor("#5B6475"),
                            accent = fallbackAccent,
                            isLight = true
                        )
                    }
                }
            }

            WidgetThemeStyle.APP_THEME -> {
                val base = parseColorSafe(snap.appBgHex, if (snap.appLight) Color.parseColor("#F6F8FC") else Color.parseColor("#0B0D12"))
                val light = snap.appLight || ColorUtils.calculateLuminance(base) > 0.5
                val end = if (light) ColorUtils.blendARGB(base, fallbackAccent, 0.08f) else ColorUtils.blendARGB(base, fallbackAccent, 0.14f)
                WidgetPalette(
                    bgStart = base,
                    bgEnd = end,
                    glowPrimary = fallbackAccent,
                    glowAccent = if (light) ColorUtils.blendARGB(base, Color.WHITE, 0.5f) else ColorUtils.blendARGB(base, fallbackAccent, 0.35f),
                    surfaceOverlay = if (light) Color.argb(18, 0, 0, 0) else Color.argb(28, 255, 255, 255),
                    border = if (light) Color.argb(26, 0, 0, 0) else Color.argb(34, 255, 255, 255),
                    fg = if (light) Color.parseColor("#0E1117") else Color.parseColor("#F5F7FC"),
                    muted = if (light) Color.parseColor("#5B6475") else Color.parseColor("#A1A9BA"),
                    accent = fallbackAccent,
                    isLight = light
                )
            }
        }
    }

    fun renderCardBackground(
        widthPx: Int,
        heightPx: Int,
        palette: WidgetPalette,
        config: WidgetConfig,
        radiusPx: Float
    ): Bitmap {
        val w = widthPx.coerceAtLeast(32)
        val h = heightPx.coerceAtLeast(32)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(1f, 1f, w - 1f, h - 1f)
        val r = radiusPx.coerceIn(6f, min(w, h) * 0.48f)
        val clip = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }

        val alphaScale = (config.opacity.coerceIn(30, 100) / 100f)
        val baseStart = applyAlphaScale(palette.bgStart, alphaScale)
        val baseEnd = applyAlphaScale(palette.bgEnd, alphaScale)

        canvas.save()
        canvas.clipPath(clip)

        val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), baseStart, baseEnd, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(rect, gradPaint)

        val showMesh = config.style == WidgetThemeStyle.AUTO_COVER ||
            config.style == WidgetThemeStyle.APP_THEME ||
            config.style == WidgetThemeStyle.GLASS
        if (showMesh) {
            val g1Alpha = ((if (config.style == WidgetThemeStyle.GLASS) 46 else 92) * alphaScale).toInt().coerceIn(0, 255)
            val g2Alpha = ((if (config.style == WidgetThemeStyle.GLASS) 36 else 68) * alphaScale).toInt().coerceIn(0, 255)
            val orb1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.14f, h * 0.12f, maxOf(w, h) * 0.72f,
                    intArrayOf(ColorUtils.setAlphaComponent(palette.glowPrimary, g1Alpha), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP
                )
            }
            val orb2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.88f, h * 0.86f, maxOf(w, h) * 0.65f,
                    intArrayOf(ColorUtils.setAlphaComponent(palette.glowAccent, g2Alpha), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(rect, orb1)
            canvas.drawRect(rect, orb2)
        }

        if (config.style == WidgetThemeStyle.GLASS) {
            val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h * 0.55f,
                    Color.argb((66 * alphaScale).toInt(), 255, 255, 255),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(rect, sheen)
        }

        canvas.restore()

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = palette.border
        }
        canvas.drawRoundRect(rect, r, r, borderPaint)
        return bmp
    }

    fun renderRoundedCover(source: Bitmap, sizePx: Int, radiusPx: Float): Bitmap {
        val size = sizePx.coerceAtLeast(16)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val srcMin = min(source.width, source.height).coerceAtLeast(1)
        val sx = (source.width - srcMin) / 2
        val sy = (source.height - srcMin) / 2
        val cropped = if (source.width == srcMin && source.height == srcMin) source else {
            Bitmap.createBitmap(source, sx, sy, srcMin, srcMin)
        }
        val shader = BitmapShader(cropped, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val matrix = Matrix().apply {
            val s = size.toFloat() / srcMin.toFloat()
            setScale(s, s)
        }
        shader.setLocalMatrix(matrix)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = shader
        }
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = Color.argb(38, 255, 255, 255)
        }
        canvas.drawRoundRect(RectF(0.75f, 0.75f, size - 0.75f, size - 0.75f), radiusPx, radiusPx, border)
        if (cropped !== source) cropped.recycle()
        return out
    }

    fun renderFallbackCover(seed: String, sizePx: Int, radiusPx: Float): Bitmap {
        val size = sizePx.coerceAtLeast(32)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val clip = Path().apply { addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW) }
        val palettes = arrayOf(
            Triple("#0F172A", "#1D4ED8", "#38BDF8"),
            Triple("#1E1B4B", "#7C3AED", "#EC4899"),
            Triple("#064E3B", "#0D9488", "#34D399"),
            Triple("#3B0764", "#9333EA", "#60A5FA"),
            Triple("#431407", "#EA580C", "#FBBF24"),
            Triple("#18181B", "#3F3F46", "#A1A1AA")
        )
        val idx = (seed.hashCode() and 0x7FFFFFFF) % palettes.size
        val (c1, c2, c3) = palettes[idx]
        canvas.save()
        canvas.clipPath(clip)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                Color.parseColor(c1), Color.parseColor(c2), Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, bg)
        val orb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                size * 0.72f, size * 0.28f, size * 0.65f,
                intArrayOf(ColorUtils.setAlphaComponent(Color.parseColor(c3), 185), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, orb)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = size * 0.045f
            color = Color.argb(120, 255, 255, 255)
        }
        canvas.drawCircle(size * 0.5f, size * 0.5f, size * 0.24f, ring)
        canvas.restore()
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = Color.argb(44, 255, 255, 255)
        }
        canvas.drawRoundRect(RectF(0.75f, 0.75f, size - 0.75f, size - 0.75f), radiusPx, radiusPx, border)
        return out
    }

    fun renderDeckArtwork(
        skin: DeckSkin,
        cover: Bitmap?,
        palette: WidgetPalette,
        sizePx: Int,
        playing: Boolean,
        angleDeg: Float,
        title: String = "",
        artist: String = ""
    ): Bitmap {
        val size = sizePx.coerceAtLeast(96)
        return when (skin) {
            DeckSkin.VINYL -> renderVinyl(cover, palette, size, playing, angleDeg)
            DeckSkin.CD -> renderCd(cover, palette, size, angleDeg)
            DeckSkin.CASSETTE -> renderCassette(cover, palette, size, angleDeg, title, artist)
        }
    }

    private fun renderVinyl(
        cover: Bitmap?,
        palette: WidgetPalette,
        size: Int,
        playing: Boolean,
        angleDeg: Float
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size * 0.48f
        val cy = size * 0.52f
        val radius = size * 0.44f

        // Platter shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy + size * 0.02f, radius * 1.1f,
                intArrayOf(Color.argb(145, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0.7f, 1f), Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy + size * 0.02f, radius * 1.08f, shadowPaint)

        // Disc body
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111317")
        }
        canvas.drawCircle(cx, cy, radius, discPaint)

        // Subtle outer rim
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, size * 0.01f)
            color = Color.argb(60, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, radius - 1f, rimPaint)

        // Concentric vinyl grooves
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(0.7f, size * 0.004f)
            color = Color.argb(24, 255, 255, 255)
        }
        val grooveStart = radius * 0.44f
        val grooveStep = radius * 0.042f
        var gr = grooveStart
        while (gr < radius * 0.96f) {
            canvas.drawCircle(cx, cy, gr, groovePaint)
            gr += grooveStep
        }

        // Dual specular vinyl reflections
        val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(58, 255, 255, 255),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(46, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.12f, 0.25f, 0.50f, 0.62f, 1f)
            )
        }
        canvas.drawCircle(cx, cy, radius * 0.97f, sheenPaint)

        // Circular center album label
        val labelRadius = radius * 0.42f
        val labelClip = Path().apply { addCircle(cx, cy, labelRadius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(labelClip)
        if (cover != null && !cover.isRecycled) {
            val side = min(cover.width, cover.height)
            val sx = (cover.width - side) / 2
            val sy = (cover.height - side) / 2
            canvas.drawBitmap(
                cover,
                Rect(sx, sy, sx + side, sy + side),
                RectF(cx - labelRadius, cy - labelRadius, cx + labelRadius, cy + labelRadius),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            )
        } else {
            val grad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    cx - labelRadius, cy - labelRadius, cx + labelRadius, cy + labelRadius,
                    palette.accent, palette.glowPrimary, Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(cx, cy, labelRadius, grad)
        }
        canvas.restore()

        val labelRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, size * 0.01f)
            color = Color.argb(120, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, labelRadius, labelRing)

        // Spindle hole
        val holeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B0D12") }
        canvas.drawCircle(cx, cy, radius * 0.075f, holeBg)
        val holeDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(180, 220, 226, 238) }
        canvas.drawCircle(cx, cy, radius * 0.03f, holeDot)
        canvas.restore()

        // Sleek metallic tonearm (top-right pivot)
        val pivotX = size * 0.87f
        val pivotY = size * 0.14f
        val armAngleDeg = if (playing) 24f else 2f
        canvas.save()
        canvas.translate(pivotX, pivotY)
        canvas.rotate(armAngleDeg)
        val armLen = size * 0.48f
        val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D9E0EC")
            strokeWidth = maxOf(2.5f, size * 0.022f)
            strokeCap = Paint.Cap.ROUND
        }
        val armShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 0, 0, 0)
            strokeWidth = maxOf(3.5f, size * 0.026f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(2f, 3f, 2f, armLen + 3f, armShadow)
        canvas.drawLine(0f, 0f, 0f, armLen, armPaint)

        // Headshell cartridge
        val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A303E") }
        canvas.drawRoundRect(
            RectF(-size * 0.032f, armLen - size * 0.02f, size * 0.032f, armLen + size * 0.09f),
            4f, 4f, headPaint
        )
        val stylusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }
        canvas.drawCircle(0f, armLen + size * 0.07f, size * 0.015f, stylusPaint)
        canvas.restore()

        // Pivot housing
        val pivotBase = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#232936") }
        canvas.drawCircle(pivotX, pivotY, size * 0.068f, pivotBase)
        val pivotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, size * 0.01f)
            color = Color.parseColor("#CBD5E1")
        }
        canvas.drawCircle(pivotX, pivotY, size * 0.048f, pivotRing)

        return bmp
    }

    private fun renderCd(
        cover: Bitmap?,
        palette: WidgetPalette,
        size: Int,
        angleDeg: Float
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size * 0.5f
        val cy = size * 0.5f
        val radius = size * 0.45f

        // Jewel shadow
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy + size * 0.02f, radius * 1.08f,
                intArrayOf(Color.argb(120, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0.7f, 1f), Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy + size * 0.02f, radius * 1.08f, shadow)

        canvas.save()
        canvas.rotate(angleDeg, cx, cy)

        // Base cover blend clipped to disc
        val discClip = Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(discClip)
        val silverBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
        }
        canvas.drawCircle(cx, cy, radius, silverBase)

        if (cover != null && !cover.isRecycled) {
            val side = min(cover.width, cover.height)
            val sx = (cover.width - side) / 2
            val sy = (cover.height - side) / 2
            val covPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 195 }
            canvas.drawBitmap(
                cover,
                Rect(sx, sy, sx + side, sy + side),
                RectF(cx - radius, cy - radius, cx + radius, cy + radius),
                covPaint
            )
        } else {
            val grad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    palette.accent, Color.parseColor("#CBD5E1"), Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(cx, cy, radius, grad)
        }

        // Holographic rainbow sweep overlay
        val holoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.argb(115, 255, 255, 255),
                    Color.argb(72, 120, 220, 255),
                    Color.argb(72, 220, 140, 255),
                    Color.argb(40, 255, 255, 255),
                    Color.argb(72, 120, 255, 210),
                    Color.argb(72, 255, 210, 140),
                    Color.argb(115, 255, 255, 255)
                ),
                null
            )
        }
        canvas.drawCircle(cx, cy, radius, holoPaint)
        canvas.restore()

        // Outer disc rim
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(2f, size * 0.012f)
            color = Color.argb(165, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, radius - 1f, rim)

        // Polycarbonate inner hub ring
        val hubGlass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 226, 232, 240) }
        canvas.drawCircle(cx, cy, radius * 0.28f, hubGlass)
        val hubRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, size * 0.01f)
            color = Color.argb(180, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, radius * 0.28f, hubRing)
        val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0D1017") }
        canvas.drawCircle(cx, cy, radius * 0.13f, hole)
        canvas.restore()

        return bmp
    }

    private fun renderCassette(
        cover: Bitmap?,
        palette: WidgetPalette,
        size: Int,
        angleDeg: Float,
        title: String,
        artist: String
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = size.toFloat()
        val h = size.toFloat()

        val bodyRect = RectF(w * 0.05f, h * 0.17f, w * 0.95f, h * 0.83f)
        val bodyRadius = w * 0.07f

        // Drop shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 0, 0, 0) }
        canvas.drawRoundRect(
            RectF(bodyRect.left, bodyRect.top + h * 0.025f, bodyRect.right, bodyRect.bottom + h * 0.025f),
            bodyRadius, bodyRadius, shadowPaint
        )

        // Shell body
        val shellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                bodyRect.left, bodyRect.top, bodyRect.right, bodyRect.bottom,
                Color.parseColor("#232833"), Color.parseColor("#131720"), Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, shellPaint)
        val shellStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, w * 0.01f)
            color = Color.argb(72, 255, 255, 255)
        }
        canvas.drawRoundRect(bodyRect, bodyRadius, bodyRadius, shellStroke)

        // Corner screws
        val screwPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#64748B") }
        val sr = w * 0.022f
        val sxOff = w * 0.055f
        val syOff = h * 0.055f
        canvas.drawCircle(bodyRect.left + sxOff, bodyRect.top + syOff, sr, screwPaint)
        canvas.drawCircle(bodyRect.right - sxOff, bodyRect.top + syOff, sr, screwPaint)
        canvas.drawCircle(bodyRect.left + sxOff, bodyRect.bottom - syOff, sr, screwPaint)
        canvas.drawCircle(bodyRect.right - sxOff, bodyRect.bottom - syOff, sr, screwPaint)

        // Label sticker
        val labelRect = RectF(w * 0.13f, h * 0.25f, w * 0.87f, h * 0.67f)
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F4F6FA") }
        canvas.drawRoundRect(labelRect, w * 0.03f, w * 0.03f, labelPaint)

        // Accent top stripe
        val stripeRect = RectF(labelRect.left, labelRect.top, labelRect.right, labelRect.top + h * 0.11f)
        val stripeClip = Path().apply { addRoundRect(labelRect, w * 0.03f, w * 0.03f, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(stripeClip)
        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }
        canvas.drawRect(stripeRect, stripePaint)
        if (cover != null && !cover.isRecycled) {
            val side = min(cover.width, cover.height)
            val sx = (cover.width - side) / 2
            val sy = (cover.height - side) / 2
            val covPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 55 }
            canvas.drawBitmap(
                cover,
                Rect(sx, sy, sx + side, sy + side),
                labelRect,
                covPaint
            )
        }
        canvas.restore()

        // Label text
        val sidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = w * 0.055f
            isFakeBoldText = true
        }
        canvas.drawText("A  •  REGALIA", labelRect.left + w * 0.04f, labelRect.top + h * 0.075f, sidePaint)

        val labelLine = title.ifBlank { artist }.ifBlank { "TAPE MIX" }.take(18)
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = w * 0.048f
            isFakeBoldText = true
        }
        canvas.drawText(labelLine, labelRect.left + w * 0.04f, labelRect.top + h * 0.17f, titlePaint)

        // Clear tape window
        val winRect = RectF(w * 0.21f, h * 0.45f, w * 0.79f, h * 0.62f)
        val winPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#141923") }
        canvas.drawRoundRect(winRect, w * 0.025f, w * 0.025f, winPaint)

        // Rotating dual tape reels
        val reelR = h * 0.068f
        val leftCx = w * 0.34f
        val rightCx = w * 0.66f
        val reelCy = winRect.centerY()
        drawTapeReel(canvas, leftCx, reelCy, reelR, angleDeg)
        drawTapeReel(canvas, rightCx, reelCy, reelR, angleDeg)

        // Bottom trapezoid notch
        val notch = Path().apply {
            moveTo(w * 0.24f, bodyRect.bottom)
            lineTo(w * 0.30f, bodyRect.bottom - h * 0.11f)
            lineTo(w * 0.70f, bodyRect.bottom - h * 0.11f)
            lineTo(w * 0.76f, bodyRect.bottom)
            close()
        }
        val notchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0D1017") }
        canvas.drawPath(notch, notchPaint)
        return bmp
    }

    private fun drawTapeReel(canvas: Canvas, cx: Float, cy: Float, r: Float, angleDeg: Float) {
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        val spool = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3B2822") }
        canvas.drawCircle(cx, cy, r * 1.15f, spool)
        val hub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F1F5F9") }
        canvas.drawCircle(cx, cy, r * 0.85f, hub)
        val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#141923") }
        canvas.drawCircle(cx, cy, r * 0.48f, hole)
        val tooth = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F1F5F9")
            strokeWidth = maxOf(2f, r * 0.22f)
            strokeCap = Paint.Cap.ROUND
        }
        for (i in 0 until 6) {
            val rad = Math.toRadians(i * 60.0)
            val x1 = cx + (cos(rad) * r * 0.36f).toFloat()
            val y1 = cy + (sin(rad) * r * 0.36f).toFloat()
            val x2 = cx + (cos(rad) * r * 0.62f).toFloat()
            val y2 = cy + (sin(rad) * r * 0.62f).toFloat()
            canvas.drawLine(x1, y1, x2, y2, tooth)
        }
        canvas.restore()
    }

    fun renderPosterBackground(
        widthPx: Int,
        heightPx: Int,
        cover: Bitmap?,
        palette: WidgetPalette,
        config: WidgetConfig,
        radiusPx: Float
    ): Bitmap {
        val w = widthPx.coerceAtLeast(64)
        val h = heightPx.coerceAtLeast(64)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(1f, 1f, w - 1f, h - 1f)
        val r = radiusPx.coerceIn(6f, min(w, h) * 0.45f)
        val clip = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }

        canvas.save()
        canvas.clipPath(clip)

        if (cover != null && !cover.isRecycled) {
            val srcRatio = cover.width.toFloat() / cover.height.coerceAtLeast(1)
            val dstRatio = w.toFloat() / h.toFloat()
            val srcRect = if (srcRatio > dstRatio) {
                val cropW = (cover.height * dstRatio).toInt().coerceIn(1, cover.width)
                val sx = (cover.width - cropW) / 2
                Rect(sx, 0, sx + cropW, cover.height)
            } else {
                val cropH = (cover.width / dstRatio).toInt().coerceIn(1, cover.height)
                val sy = (cover.height - cropH) / 2
                Rect(0, sy, cover.width, sy + cropH)
            }
            canvas.drawBitmap(cover, srcRect, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val fallbackGrad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), palette.bgStart, palette.accent, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(rect, fallbackGrad)
        }

        // Subtle top vignette
        val topScrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.34f,
                Color.argb(120, 6, 8, 14), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, topScrim)

        // Multi-stop bottom scrim tinted by palette
        val deepTint = ColorUtils.blendARGB(palette.bgStart, Color.BLACK, 0.45f)
        val bottomScrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, h * 0.28f, 0f, h.toFloat(),
                intArrayOf(
                    Color.TRANSPARENT,
                    ColorUtils.setAlphaComponent(deepTint, 138),
                    ColorUtils.setAlphaComponent(deepTint, 232)
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, bottomScrim)
        canvas.restore()

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(60, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, r, r, border)
        return bmp
    }

    fun renderWaveformBitmap(
        bars: List<Float>,
        progress: Float,
        widthPx: Int,
        heightPx: Int,
        activeColor: Int,
        inactiveColor: Int
    ): Bitmap {
        val w = widthPx.coerceAtLeast(80)
        val h = heightPx.coerceAtLeast(18)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val count = 44
        val sourceBars = if (bars.size >= 8) {
            List(count) { i ->
                val idx = (i.toFloat() / (count - 1) * (bars.size - 1)).toInt().coerceIn(0, bars.lastIndex)
                bars[idx].coerceIn(0.10f, 1f)
            }
        } else {
            List(count) { i ->
                val wave = (sin(i * 0.58) * 0.35 + sin(i * 1.37) * 0.22 + 0.52).toFloat()
                wave.coerceIn(0.14f, 0.96f)
            }
        }

        val p = progress.coerceIn(0f, 1f)
        val step = w.toFloat() / count.toFloat()
        val barW = (step * 0.56f).coerceAtLeast(2.5f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val midY = h / 2f
        val maxBarH = h * 0.86f
        val splitIndex = (p * count).toInt()

        for (i in 0 until count) {
            val amp = sourceBars[i]
            val bh = (amp * maxBarH).coerceAtLeast(4f)
            val left = i * step + (step - barW) / 2f
            val top = midY - bh / 2f
            val barRect = RectF(left, top, left + barW, top + bh)
            paint.color = if (i <= splitIndex && p > 0.005f) activeColor else inactiveColor
            canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, paint)
        }

        if (p > 0.01f) {
            val px = (p * (w - barW)).coerceIn(0f, w - barW)
            val headGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColorUtils.setAlphaComponent(activeColor, 110)
            }
            canvas.drawRoundRect(RectF(px - 2f, 1f, px + barW + 2f, h - 1f), barW, barW, headGlow)
            val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawRoundRect(RectF(px, 2f, px + barW, h - 2f), barW / 2f, barW / 2f, head)
        }
        return bmp
    }

    fun renderAuraBackground(
        widthPx: Int,
        heightPx: Int,
        moodId: String,
        cover: Bitmap?,
        palette: WidgetPalette,
        config: WidgetConfig,
        radiusPx: Float
    ): Bitmap {
        val w = widthPx.coerceAtLeast(64)
        val h = heightPx.coerceAtLeast(64)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(1f, 1f, w - 1f, h - 1f)
        val r = radiusPx.coerceIn(6f, min(w, h) * 0.48f)
        val clip = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
        val alphaScale = (config.opacity.coerceIn(30, 100) / 100f)

        val (mDark, mMid, mBright) = if (moodId.isNotBlank()) {
            moodColors(moodId)
        } else if (config.style == WidgetThemeStyle.AUTO_COVER && cover != null && !cover.isRecycled) {
            Triple(palette.bgStart, palette.glowPrimary, palette.accent)
        } else {
            moodColors("")
        }

        canvas.save()
        canvas.clipPath(clip)

        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                applyAlphaScale(mDark, alphaScale),
                applyAlphaScale(ColorUtils.blendARGB(mMid, mDark, 0.35f), alphaScale),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, bg)

        val orb1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.80f, h * 0.24f, maxOf(w, h) * 0.78f,
                intArrayOf(ColorUtils.setAlphaComponent(mBright, (190 * alphaScale).toInt()), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        }
        val orb2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.20f, h * 0.86f, maxOf(w, h) * 0.68f,
                intArrayOf(ColorUtils.setAlphaComponent(mMid, (175 * alphaScale).toInt()), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, orb1)
        canvas.drawRect(rect, orb2)

        // Luminous orbital rings
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, min(w, h) * 0.008f)
            color = Color.argb((58 * alphaScale).toInt(), 255, 255, 255)
        }
        val ocx = w * 0.82f
        val ocy = h * 0.26f
        canvas.drawCircle(ocx, ocy, min(w, h) * 0.28f, ringPaint)
        ringPaint.color = Color.argb((36 * alphaScale).toInt(), 255, 255, 255)
        canvas.drawCircle(ocx, ocy, min(w, h) * 0.48f, ringPaint)
        ringPaint.color = Color.argb((22 * alphaScale).toInt(), 255, 255, 255)
        canvas.drawCircle(ocx, ocy, min(w, h) * 0.70f, ringPaint)

        canvas.restore()

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(66, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, r, r, border)
        return bmp
    }

    fun renderStatsChartBitmap(
        dailyCounts: List<Int>,
        widthPx: Int,
        heightPx: Int,
        accentColor: Int,
        mutedColor: Int
    ): Bitmap {
        val w = widthPx.coerceAtLeast(80)
        val h = heightPx.coerceAtLeast(36)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val padded = if (dailyCounts.size >= 14) dailyCounts.takeLast(14) else List(14 - dailyCounts.size) { 0 } + dailyCounts
        val maxVal = (padded.maxOrNull() ?: 0).coerceAtLeast(1)
        val topPad = h * 0.14f
        val bottomPad = h * 0.12f
        val usableH = (h - topPad - bottomPad).coerceAtLeast(10f)
        val step = w.toFloat() / padded.size.toFloat()
        val barW = (step * 0.50f).coerceAtLeast(3f)

        val peakIdx = padded.indexOfLast { it == maxVal && maxVal > 0 }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val points = ArrayList<Pair<Float, Float>>(padded.size)

        for (i in padded.indices) {
            val v = padded[i].coerceAtLeast(0)
            val norm = v.toFloat() / maxVal.toFloat()
            val bh = if (v == 0) 4f else (norm * usableH).coerceAtLeast(6f)
            val cx = i * step + step / 2f
            val left = cx - barW / 2f
            val top = h - bottomPad - bh
            barPaint.color = when {
                i == padded.lastIndex && v > 0 -> accentColor
                i == peakIdx && v > 0 -> ColorUtils.setAlphaComponent(accentColor, 215)
                v > 0 -> ColorUtils.setAlphaComponent(accentColor, 110)
                else -> ColorUtils.setAlphaComponent(mutedColor, 55)
            }
            canvas.drawRoundRect(RectF(left, top, left + barW, h - bottomPad), barW / 2f, barW / 2f, barPaint)
            points.add(cx to top)
        }

        if (points.size >= 2) {
            val linePath = Path().apply {
                moveTo(points[0].first, points[0].second)
                for (i in 1 until points.size) {
                    val prev = points[i - 1]
                    val cur = points[i]
                    val mx = (prev.first + cur.first) / 2f
                    cubicTo(mx, prev.second, mx, cur.second, cur.first, cur.second)
                }
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.6f
                strokeCap = Paint.Cap.ROUND
                color = ColorUtils.setAlphaComponent(accentColor, 235)
            }
            canvas.drawPath(linePath, linePaint)
        }

        val last = points.lastOrNull()
        if (last != null) {
            val dotGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColorUtils.setAlphaComponent(accentColor, 95) }
            canvas.drawCircle(last.first, last.second, 6.5f, dotGlow)
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawCircle(last.first, last.second, 3.2f, dot)
        }
        return bmp
    }

    private fun applyAlphaScale(color: Int, scale: Float): Int {
        val baseA = Color.alpha(color)
        val outA = (baseA * scale).toInt().coerceIn(0, 255)
        return ColorUtils.setAlphaComponent(color, outA)
    }
}
