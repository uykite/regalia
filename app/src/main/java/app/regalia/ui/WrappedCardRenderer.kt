package app.regalia.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.toArgb
import app.regalia.domain.ListeningSummary

internal fun renderWrappedCardBitmap(
    summary: ListeningSummary,
    periodLabel: String,
    topMoodLabel: String,
    topTrackCover: Bitmap?,
    palette: AuraPalette,
    widthPx: Int = 1080,
    heightPx: Int = 1350
): Bitmap {
    val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = widthPx.toFloat()
    val h = heightPx.toFloat()
    val s = w / 1080f

    // Base dark Bento canvas
    canvas.drawColor(AndroidColor.parseColor("#0B0D12"))

    // Ambient aura glow
    val glow1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            w * 0.16f, h * 0.14f, w * 0.90f,
            intArrayOf(palette.primary.copy(alpha = 0.42f).toArgb(), AndroidColor.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
    }
    val glow2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            w * 0.88f, h * 0.80f, w * 0.85f,
            intArrayOf(palette.accent.copy(alpha = 0.28f).toArgb(), AndroidColor.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, w, h, glow1)
    canvas.drawRect(0f, 0f, w, h, glow2)

    val tileBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#14171F") }
    val tileStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * s
        color = AndroidColor.argb(30, 255, 255, 255)
    }
    val accentColor = palette.accent.toArgb()

    fun drawTile(rect: RectF, radius: Float = 36f * s) {
        canvas.drawRoundRect(rect, radius, radius, tileBg)
        canvas.drawRoundRect(rect, radius, radius, tileStroke)
    }

    val padX = 64f * s
    val contentW = w - padX * 2f

    // Eyebrow
    val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        textSize = 24f * s
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        letterSpacing = 0.18f
    }
    canvas.drawText("REGALIA WRAPPED · ${periodLabel.uppercase()}", padX, 112f * s, eyebrowPaint)

    // Hero time tile
    val heroRect = RectF(padX, 146f * s, w - padX, 390f * s)
    drawTile(heroRect, 42f * s)
    val hrs = summary.totalMinutes / 60L
    val mins = summary.totalMinutes % 60L
    val timeText = if (hrs > 0) "${hrs}ч ${mins}м" else "${mins} мин"
    val heroNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#F4F6FA")
        textSize = 104f * s
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    canvas.drawText(timeText, heroRect.left + 42f * s, heroRect.top + 136f * s, heroNumPaint)

    val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#9BA3B4")
        textSize = 28f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    canvas.drawText(
        "${summary.totalPlays} plays  ·  ${summary.uniqueArtists} artists  ·  ${summary.streakDays}d streak",
        heroRect.left + 42f * s,
        heroRect.bottom - 42f * s,
        metaPaint
    )

    // #1 Track spotlight tile
    val trackRect = RectF(padX, 424f * s, w - padX, 646f * s)
    drawTile(trackRect, 42f * s)
    val coverSize = 154f * s
    val coverRect = RectF(trackRect.left + 34f * s, trackRect.top + 34f * s, trackRect.left + 34f * s + coverSize, trackRect.top + 34f * s + coverSize)
    val clip = Path().apply { addRoundRect(coverRect, 26f * s, 26f * s, Path.Direction.CW) }
    canvas.save()
    canvas.clipPath(clip)
    if (topTrackCover != null && !topTrackCover.isRecycled && topTrackCover.width > 0 && topTrackCover.height > 0) {
        val side = minOf(topTrackCover.width, topTrackCover.height)
        val sx = (topTrackCover.width - side) / 2
        val sy = (topTrackCover.height - side) / 2
        canvas.drawBitmap(
            topTrackCover,
            Rect(sx, sy, sx + side, sy + side),
            coverRect,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
    } else {
        val grad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                coverRect.left, coverRect.top, coverRect.right, coverRect.bottom,
                palette.primary.toArgb(), palette.secondary.toArgb(), Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(coverRect, grad)
    }
    canvas.restore()

    val topTrack = summary.topTracks.firstOrNull()
    val txLeft = coverRect.right + 30f * s
    val txWidth = (trackRect.right - 34f * s - txLeft).toInt().coerceAtLeast(100)
    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        textSize = 22f * s
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        letterSpacing = 0.14f
    }
    canvas.drawText("#1 TRACK", txLeft, trackRect.top + 66f * s, labelPaint)

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 40f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    val titleLayout = StaticLayout.Builder.obtain(topTrack?.first?.title ?: "—", 0, (topTrack?.first?.title ?: "—").length, titlePaint, txWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(2)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()
    canvas.save()
    canvas.translate(txLeft, trackRect.top + 84f * s)
    titleLayout.draw(canvas)
    canvas.restore()

    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#9BA3B4")
        textSize = 28f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    val subText = if (topTrack != null) "${topTrack.first.artist} · ${topTrack.second}×" else "Regalia"
    canvas.drawText(
        TextUtils.ellipsize(subText, subPaint, txWidth.toFloat(), TextUtils.TruncateAt.END).toString(),
        txLeft,
        trackRect.bottom - 38f * s,
        subPaint
    )

    // Top 3 Artists tile
    val artistsRect = RectF(padX, 680f * s, w - padX, 948f * s)
    drawTile(artistsRect, 42f * s)
    canvas.drawText("TOP ARTISTS", artistsRect.left + 38f * s, artistsRect.top + 56f * s, labelPaint)
    val rankPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        textSize = 30f * s
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    val artistNamePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 34f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    val artistCountPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#8E95A5")
        textSize = 26f * s
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    val top3 = summary.topArtists.take(3)
    top3.forEachIndexed { idx, artist ->
        val y = artistsRect.top + (116f + idx * 62f) * s
        canvas.drawText("0${idx + 1}", artistsRect.left + 38f * s, y, rankPaint)
        val clipped = TextUtils.ellipsize(artist.name, artistNamePaint, contentW - 220f * s, TextUtils.TruncateAt.END).toString()
        canvas.drawText(clipped, artistsRect.left + 104f * s, y, artistNamePaint)
        canvas.drawText("${artist.plays}×", artistsRect.right - 38f * s, y, artistCountPaint)
    }

    // Bottom split row: Mood/BPM + 14-day sparkline
    val gap = 24f * s
    val halfW = (contentW - gap) / 2f
    val leftRect = RectF(padX, 982f * s, padX + halfW, 1184f * s)
    val rightRect = RectF(leftRect.right + gap, 982f * s, w - padX, 1184f * s)
    drawTile(leftRect, 36f * s)
    drawTile(rightRect, 36f * s)

    canvas.drawText("MOOD & BPM", leftRect.left + 32f * s, leftRect.top + 52f * s, labelPaint)
    val moodPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 36f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    canvas.drawText(
        TextUtils.ellipsize(topMoodLabel.ifBlank { "—" }, moodPaint, halfW - 64f * s, TextUtils.TruncateAt.END).toString(),
        leftRect.left + 32f * s, leftRect.top + 112f * s, moodPaint
    )
    val bpmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#9BA3B4")
        textSize = 26f * s
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    canvas.drawText(if (summary.avgBpm > 0) "${summary.avgBpm} BPM avg" else "— BPM", leftRect.left + 32f * s, leftRect.bottom - 34f * s, bpmPaint)

    canvas.drawText("14 DAYS", rightRect.left + 32f * s, rightRect.top + 52f * s, labelPaint)
    val daily = summary.dailyCounts
    val maxDay = (daily.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
    val barAreaL = rightRect.left + 32f * s
    val barAreaW = halfW - 64f * s
    val barAreaB = rightRect.bottom - 32f * s
    val barAreaH = 88f * s
    val count = daily.size.coerceAtLeast(1)
    val bGap = 6f * s
    val bW = ((barAreaW - bGap * (count - 1)) / count).coerceAtLeast(6f * s)
    val barActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
    val barIdlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(40, 255, 255, 255) }
    daily.forEachIndexed { i, (_, c) ->
        val bh = if (c > 0) maxOf(10f * s, (c.toFloat() / maxDay) * barAreaH) else 6f * s
        val x = barAreaL + i * (bW + bGap)
        canvas.drawRoundRect(
            RectF(x, barAreaB - bh, x + bW, barAreaB),
            bW / 2f, bW / 2f,
            if (c > 0) barActivePaint else barIdlePaint
        )
    }

    // Footer brand
    val footerY = 1272f * s
    val badgeRect = RectF(padX, footerY - 22f * s, padX + 44f * s, footerY + 22f * s)
    canvas.drawRoundRect(badgeRect, 12f * s, 12f * s, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor })
    val monoR = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#0B0D12")
        textSize = 26f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("R", badgeRect.centerX(), badgeRect.centerY() - (monoR.descent() + monoR.ascent()) / 2f, monoR)
    val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#8E95A5")
        textSize = 24f * s
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.24f
    }
    canvas.drawText("REGALIA", badgeRect.right + 18f * s, footerY - (brandPaint.descent() + brandPaint.ascent()) / 2f, brandPaint)

    return bmp
}
