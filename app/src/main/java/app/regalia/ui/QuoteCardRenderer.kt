package app.regalia.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import app.regalia.domain.Track
import java.io.File
import java.io.FileOutputStream

enum class QuoteCardStyle {
    COVER_GRADIENT,
    BENTO_DARK,
    MINIMAL_LIGHT
}

internal fun renderQuoteCardBitmap(
    song: Track,
    lines: List<String>,
    style: QuoteCardStyle,
    cover: Bitmap?,
    palette: AuraPalette,
    widthPx: Int = 1080,
    heightPx: Int = 1350
): Bitmap {
    val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = widthPx.toFloat()
    val h = heightPx.toFloat()
    val scale = w / 1080f

    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = 2f * scale
    }

    val titleColor: Int
    val subtitleColor: Int
    val quoteTextColor: Int
    val accentGlyphColor: Int
    val footerColor: Int
    val dividerColor: Int

    val cardRect = RectF(72f * scale, 96f * scale, w - 72f * scale, h - 96f * scale)
    val cardRadius = 48f * scale

    when (style) {
        QuoteCardStyle.COVER_GRADIENT -> {
            val top = lerp(Color(0xFF0E1018), palette.bgTop, 0.85f).toArgb()
            val mid = lerp(Color(0xFF141824), palette.primary, 0.56f).toArgb()
            val bottom = lerp(Color(0xFF090B12), palette.bgBottom, 0.90f).toArgb()
            bgPaint.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(top, mid, bottom),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.20f, h * 0.16f, w * 0.85f,
                    intArrayOf(palette.accent.copy(alpha = 0.34f).toArgb(), AndroidColor.TRANSPARENT),
                    null, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w, h, glowPaint)

            cardPaint.color = AndroidColor.argb(58, 12, 14, 22)
            canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardPaint)
            borderPaint.color = AndroidColor.argb(68, 255, 255, 255)
            canvas.drawRoundRect(cardRect, cardRadius, cardRadius, borderPaint)

            titleColor = AndroidColor.WHITE
            subtitleColor = AndroidColor.argb(205, 255, 255, 255)
            quoteTextColor = AndroidColor.WHITE
            accentGlyphColor = palette.accent.toArgb()
            footerColor = AndroidColor.argb(195, 255, 255, 255)
            dividerColor = AndroidColor.argb(54, 255, 255, 255)
        }
        QuoteCardStyle.BENTO_DARK -> {
            bgPaint.color = AndroidColor.parseColor("#0B0D12")
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.84f, h * 0.18f, w * 0.72f,
                    intArrayOf(palette.primary.copy(alpha = 0.32f).toArgb(), AndroidColor.TRANSPARENT),
                    null, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w, h, orbPaint)

            cardPaint.color = AndroidColor.parseColor("#14171F")
            canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardPaint)
            borderPaint.color = AndroidColor.argb(28, 255, 255, 255)
            canvas.drawRoundRect(cardRect, cardRadius, cardRadius, borderPaint)

            titleColor = AndroidColor.parseColor("#F4F6FA")
            subtitleColor = AndroidColor.parseColor("#8E95A5")
            quoteTextColor = AndroidColor.parseColor("#F4F6FA")
            accentGlyphColor = palette.accent.toArgb()
            footerColor = AndroidColor.parseColor("#8E95A5")
            dividerColor = AndroidColor.argb(28, 255, 255, 255)
        }
        QuoteCardStyle.MINIMAL_LIGHT -> {
            bgPaint.color = AndroidColor.parseColor("#F5F6F9")
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            cardPaint.color = AndroidColor.WHITE
            canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardPaint)
            borderPaint.color = AndroidColor.argb(24, 0, 0, 0)
            canvas.drawRoundRect(cardRect, cardRadius, cardRadius, borderPaint)

            // Crisp accent bar at top left of the card
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.primary.toArgb() }
            canvas.drawRoundRect(
                RectF(cardRect.left + 64f * scale, cardRect.top, cardRect.left + 196f * scale, cardRect.top + 8f * scale),
                4f * scale, 4f * scale, barPaint
            )

            titleColor = AndroidColor.parseColor("#111318")
            subtitleColor = AndroidColor.parseColor("#646975")
            quoteTextColor = AndroidColor.parseColor("#111318")
            accentGlyphColor = palette.primary.toArgb()
            footerColor = AndroidColor.parseColor("#646975")
            dividerColor = AndroidColor.argb(24, 0, 0, 0)
        }
    }

    val padX = 64f * scale
    val innerLeft = cardRect.left + padX
    val innerRight = cardRect.right - padX
    val innerWidth = (innerRight - innerLeft).toInt().coerceAtLeast(100)

    // Header: cover artwork (132×132) + track title + artist
    val coverSize = 132f * scale
    val coverRect = RectF(innerLeft, cardRect.top + 64f * scale, innerLeft + coverSize, cardRect.top + 64f * scale + coverSize)
    val coverCorner = 24f * scale
    drawCoverArtwork(canvas, cover, coverRect, coverCorner, palette, scale)

    val textLeft = coverRect.right + 30f * scale
    val headerTextWidth = (innerRight - textLeft).toInt().coerceAtLeast(80)

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = titleColor
        textSize = 40f * scale
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    val titleLayout = StaticLayout.Builder.obtain(song.title, 0, song.title.length, titlePaint, headerTextWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(2)
        .setEllipsize(TextUtils.TruncateAt.END)
        .setLineSpacing(4f * scale, 1.0f)
        .build()

    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = subtitleColor
        textSize = 30f * scale
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    val artistLayout = StaticLayout.Builder.obtain(song.artist, 0, song.artist.length, artistPaint, headerTextWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(1)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()

    val headerBlockH = titleLayout.height + 8f * scale + artistLayout.height
    val headerTextTop = coverRect.centerY() - headerBlockH / 2f
    canvas.save()
    canvas.translate(textLeft, headerTextTop)
    titleLayout.draw(canvas)
    canvas.translate(0f, titleLayout.height + 8f * scale)
    artistLayout.draw(canvas)
    canvas.restore()

    // Footer bounds
    val footerLineY = cardRect.bottom - 122f * scale
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dividerColor
        strokeWidth = 1.5f * scale
    }
    canvas.drawLine(innerLeft, footerLineY, innerRight, footerLineY, linePaint)

    // Body: stylized quote glyph + auto-sized 1..4 lyric lines
    val bodyTop = coverRect.bottom + 56f * scale
    val bodyBottom = footerLineY - 56f * scale
    val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentGlyphColor
        textSize = 132f * scale
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    val glyphBaseline = bodyTop + 82f * scale
    canvas.drawText("“", innerLeft - 6f * scale, glyphBaseline, glyphPaint)

    val textAreaTop = bodyTop + 96f * scale
    val maxBodyHeight = (bodyBottom - textAreaTop).coerceAtLeast(100f)
    val quoteText = lines.map { it.trim() }.filter { it.isNotEmpty() }.take(4).joinToString("\n")
        .ifEmpty { song.title }

    var quoteSizePx = 62f * scale
    val minQuoteSizePx = 36f * scale
    lateinit var quoteLayout: StaticLayout
    while (true) {
        val qp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = quoteTextColor
            textSize = quoteSizePx
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        quoteLayout = StaticLayout.Builder.obtain(quoteText, 0, quoteText.length, qp, innerWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(14f * scale, 1.05f)
            .build()
        if (quoteLayout.height <= maxBodyHeight || quoteSizePx <= minQuoteSizePx) break
        quoteSizePx = (quoteSizePx - 3f * scale).coerceAtLeast(minQuoteSizePx)
    }

    val centeredY = textAreaTop + ((maxBodyHeight - quoteLayout.height) * 0.42f).coerceAtLeast(0f)
    canvas.save()
    canvas.clipRect(innerLeft, textAreaTop - 8f * scale, innerRight, bodyBottom + 12f * scale)
    canvas.translate(innerLeft, centeredY)
    quoteLayout.draw(canvas)
    canvas.restore()

    // Footer brand mark + REGALIA
    val footerCenterY = (footerLineY + cardRect.bottom) / 2f
    val badgeSize = 44f * scale
    val badgeRect = RectF(innerLeft, footerCenterY - badgeSize / 2f, innerLeft + badgeSize, footerCenterY + badgeSize / 2f)
    val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentGlyphColor }
    canvas.drawRoundRect(badgeRect, 12f * scale, 12f * scale, badgePaint)
    val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (Color(accentGlyphColor).red * 0.299f + Color(accentGlyphColor).green * 0.587f + Color(accentGlyphColor).blue * 0.114f > 0.6f) {
            AndroidColor.parseColor("#0B0D12")
        } else AndroidColor.WHITE
        textSize = 26f * scale
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val monoOffset = (monoPaint.descent() + monoPaint.ascent()) / 2f
    canvas.drawText("R", badgeRect.centerX(), badgeRect.centerY() - monoOffset, monoPaint)

    val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = footerColor
        textSize = 24f * scale
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.24f
    }
    val brandOffset = (brandPaint.descent() + brandPaint.ascent()) / 2f
    canvas.drawText("REGALIA", badgeRect.right + 18f * scale, footerCenterY - brandOffset, brandPaint)

    return bmp
}

private fun drawCoverArtwork(
    canvas: Canvas,
    cover: Bitmap?,
    dst: RectF,
    corner: Float,
    palette: AuraPalette,
    scale: Float
) {
    val clipPath = Path().apply { addRoundRect(dst, corner, corner, Path.Direction.CW) }
    canvas.save()
    canvas.clipPath(clipPath)
    if (cover != null && !cover.isRecycled && cover.width > 0 && cover.height > 0) {
        val srcSize = minOf(cover.width, cover.height)
        val srcLeft = (cover.width - srcSize) / 2
        val srcTop = (cover.height - srcSize) / 2
        val srcRect = android.graphics.Rect(srcLeft, srcTop, srcLeft + srcSize, srcTop + srcSize)
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(cover, srcRect, dst, imgPaint)
    } else {
        val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                dst.left, dst.top, dst.right, dst.bottom,
                palette.primary.toArgb(), palette.secondary.toArgb(),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(dst, fallbackPaint)
        val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 54f * scale
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val offset = (notePaint.descent() + notePaint.ascent()) / 2f
        canvas.drawText("♪", dst.centerX(), dst.centerY() - offset, notePaint)
    }
    canvas.restore()

    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * scale
        color = AndroidColor.argb(46, 255, 255, 255)
    }
    canvas.drawRoundRect(dst, corner, corner, strokePaint)
}

internal fun saveQuoteCardPng(context: Context, bitmap: Bitmap): File {
    val dir = File(context.cacheDir, "quotes").apply { mkdirs() }
    val outFile = File(dir, "regalia-quote-${System.currentTimeMillis()}.png")
    FileOutputStream(outFile).use { stream ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
    }
    val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".png") }
        ?.sortedByDescending { it.lastModified() }
        .orEmpty()
    files.drop(10).forEach { runCatching { it.delete() } }
    return outFile
}

internal fun shareQuoteCard(context: Context, file: File, song: Track) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, "${song.title} — ${song.artist}")
        clipData = ClipData.newRawUri("Regalia Quote", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, song.title).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}

internal fun saveQuoteCardToGallery(context: Context, bitmap: Bitmap, song: Track): Boolean = runCatching {
    val safeName = song.title.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").take(32).ifBlank { "quote" }
    val fileName = "regalia_${safeName}_${System.currentTimeMillis()}.png"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Regalia")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    } else {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Regalia").apply { mkdirs() }
        val file = File(dir, fileName)
        FileOutputStream(file).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        true
    }
}.getOrDefault(false)
