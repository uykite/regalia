package app.regalia.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.Line
import app.regalia.domain.Track
import app.regalia.domain.clock
import app.regalia.domain.lyricIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FullscreenLyricsOverlay(onClose: () -> Unit) {
    val model = vm
    val nav = actions
    val style = look
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val now by model.player.now.collectAsStateWithLifecycle()
    val song = now.track ?: return
    val words by model.words.collectAsStateWithLifecycle()
    val pos by model.player.position.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    val liked = lib.likes.any { it.id == song.id }
    val lyrics = words.lyrics

    LaunchedEffect(song.id) { model.lyrics(song) }

    val auraVisuals = rememberAuraVisuals(song, null)
    val palette = auraVisuals.palette
    val colorAnim = tween<Color>(if (style.motion) 720 else 0, easing = FastOutSlowInEasing)
    val bgTop by animateColorAsState(lerp(Color(0xFF0A0C12), palette.bgTop, 0.72f), colorAnim, label = "lyrTop")
    val bgBottom by animateColorAsState(lerp(Color(0xFF080A0F), palette.bgBottom, 0.85f), colorAnim, label = "lyrBot")
    val accentColor by animateColorAsState(palette.accent, colorAnim, label = "lyrAccent")

    val displayLines = remember(lyrics) {
        when {
            lyrics == null -> emptyList()
            lyrics.lines.isNotEmpty() -> lyrics.lines
            lyrics.plain.isNotBlank() -> lyrics.plain.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { Line(-1L, it) }
            else -> emptyList()
        }
    }
    val isSynced = lyrics?.lines?.isNotEmpty() == true

    var selecting by remember(song.id) { mutableStateOf(false) }
    var selectedIndices by remember(song.id) { mutableStateOf(emptySet<Int>()) }
    var showCardDialog by remember(song.id) { mutableStateOf(false) }

    BackHandler(enabled = true) {
        when {
            showCardDialog -> showCardDialog = false
            selecting -> {
                selecting = false
                selectedIndices = emptySet()
            }
            else -> onClose()
        }
    }

    fun toggleLine(index: Int) {
        if (index in selectedIndices) {
            val next = selectedIndices - index
            selectedIndices = next
            if (next.isEmpty()) selecting = false
        } else if (selectedIndices.size >= 4) {
            model.notify(R.string.quote_max_lines)
        } else {
            selectedIndices = selectedIndices + index
        }
    }

    Box(Modifier.fillMaxSize().background(bgBottom)) {
        // Dynamic cover-matched gradient backdrop
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0f to bgTop,
                    0.48f to lerp(bgTop, bgBottom, 0.52f),
                    1f to bgBottom
                )
            )
        )
        // Blurred artwork atmosphere
        auraVisuals.coverArt?.let { img ->
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { scaleX = 1.24f; scaleY = 1.24f }
                    .then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(64.dp) else Modifier)
                    .alpha(0.28f)
            )
        }
        // Legibility scrim ensuring AAA contrast for white lyrics
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(0.42f),
                    0.35f to Color.Black.copy(0.28f),
                    0.75f to Color.Black.copy(0.42f),
                    1f to Color.Black.copy(0.68f)
                )
            )
        )

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { nav.openArtist(song, song) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Cover(song, Modifier.size(42.dp), 10.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            color = Color.White,
                            fontFamily = uiFont,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = song.artist,
                            color = Color.White.copy(0.72f),
                            fontFamily = uiFont,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (displayLines.isNotEmpty()) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (selecting) accentColor.copy(0.28f) else Color.White.copy(0.10f))
                            .border(
                                1.dp,
                                if (selecting) accentColor.copy(0.72f) else Color.White.copy(0.14f),
                                CircleShape
                            )
                            .clickable {
                                if (selecting) {
                                    selecting = false
                                    selectedIndices = emptySet()
                                } else {
                                    selecting = true
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.FormatQuote,
                            contentDescription = stringResource(R.string.share_quote),
                            tint = if (selecting) accentColor else Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(0.10f))
                        .border(1.dp, Color.White.copy(0.14f), CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.close),
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            // Selection mode banner
            if (selecting) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accentColor.copy(0.20f))
                        .border(1.dp, accentColor.copy(0.45f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.FormatQuote, null, Modifier.size(18.dp), tint = accentColor)
                    Text(
                        stringResource(R.string.select_quote_lines, selectedIndices.size),
                        color = Color.White,
                        fontFamily = uiFont,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                    )
                    Text(
                        stringResource(R.string.cancel),
                        color = Color.White.copy(0.85f),
                        fontFamily = uiFont,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                selecting = false
                                selectedIndices = emptySet()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Main lyrics content
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    words.error -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Rounded.CloudOff, null, Modifier.size(36.dp), tint = Color.White.copy(0.65f))
                            Text(
                                stringResource(R.string.network_error),
                                color = Color.White.copy(0.85f),
                                fontFamily = uiFont,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Pill(stringResource(R.string.retry), true) { model.lyrics(song, true) }
                        }
                    }
                    lyrics == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                    displayLines.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Lyrics, null, Modifier.size(40.dp), tint = Color.White.copy(0.55f))
                            Text(
                                stringResource(R.string.no_lyrics),
                                color = Color.White.copy(0.80f),
                                fontFamily = uiFont,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    else -> {
                        val listState = rememberLazyListState()
                        val isDragged by listState.interactionSource.collectIsDraggedAsState()
                        var userScrolledRecently by remember { mutableStateOf(false) }
                        LaunchedEffect(isDragged) {
                            if (isDragged) {
                                userScrolledRecently = true
                            } else if (userScrolledRecently) {
                                delay(2600)
                                userScrolledRecently = false
                            }
                        }

                        val active = if (isSynced) lyricIndex(displayLines, pos.elapsed) else -1
                        LaunchedEffect(active, selecting, userScrolledRecently) {
                            if (isSynced && active >= 0 && !selecting && !userScrolledRecently) {
                                listState.animateScrollToItem((active - 2).coerceAtLeast(0))
                            }
                        }

                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!selecting) {
                                item(key = "quote_hint") {
                                    Text(
                                        text = stringResource(R.string.quote_long_press_hint),
                                        color = Color.White.copy(0.45f),
                                        fontFamily = uiFont,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    )
                                }
                            }
                            itemsIndexed(displayLines) { index, line ->
                                val isCurrent = isSynced && index == active
                                val isPast = isSynced && index < active
                                val isSelected = index in selectedIndices

                                val targetColor = when {
                                    selecting && isSelected -> Color.White
                                    selecting -> Color.White.copy(0.48f)
                                    !isSynced -> Color.White.copy(0.92f)
                                    isCurrent -> Color.White
                                    isPast -> Color.White.copy(0.38f)
                                    else -> Color.White.copy(0.64f)
                                }
                                val lineColor by animateColorAsState(
                                    targetColor,
                                    if (style.motion) tween(220) else snap(),
                                    label = "lyrColor$index"
                                )
                                val targetScale = if (isCurrent && !selecting) 1.0f else 0.96f
                                val scale by animateFloatAsState(
                                    targetScale,
                                    if (style.motion) tween(240, easing = FastOutSlowInEasing) else snap(),
                                    label = "lyrScale$index"
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            scaleX = scale
                                            scaleY = scale
                                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                                        }
                                        .clip(RoundedCornerShape(16.dp))
                                        .then(
                                            when {
                                                selecting && isSelected -> Modifier
                                                    .background(accentColor.copy(0.24f))
                                                    .border(1.5.dp, accentColor.copy(0.75f), RoundedCornerShape(16.dp))
                                                isCurrent && !selecting -> Modifier
                                                    .background(Color.White.copy(0.08f))
                                                else -> Modifier
                                            }
                                        )
                                        .combinedClickable(
                                            onClick = {
                                                if (selecting) toggleLine(index)
                                                else if (isSynced && line.time >= 0L) model.player.seek(line.time)
                                            },
                                            onLongClick = {
                                                if (!selecting) {
                                                    selecting = true
                                                    selectedIndices = setOf(index)
                                                } else {
                                                    toggleLine(index)
                                                }
                                            }
                                        )
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = line.words,
                                        color = lineColor,
                                        fontFamily = uiFont,
                                        fontSize = if (isCurrent && !selecting) 25.sp else 21.sp,
                                        lineHeight = if (isCurrent && !selecting) 33.sp else 29.sp,
                                        fontWeight = if (isCurrent && !selecting) FontWeight.ExtraBold else FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (selecting && isSelected) {
                                        Spacer(Modifier.width(10.dp))
                                        Icon(
                                            Icons.Rounded.CheckCircle,
                                            null,
                                            tint = accentColor,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                            item(key = "bottom_spacer") {
                                Spacer(Modifier.height(72.dp))
                            }
                        }
                    }
                }
            }

            // Bottom area: either Create Card action or sleek translucent mini-player controls
            if (selecting) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    val enabled = selectedIndices.isNotEmpty()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (enabled) accentColor else Color.White.copy(0.14f))
                            .clickable(enabled = enabled) { showCardDialog = true },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        val fg = if (enabled) accentColor.contrast() else Color.White.copy(0.45f)
                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(20.dp), tint = fg)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.create_quote_card, selectedIndices.size),
                            color = fg,
                            fontFamily = uiFont,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.White.copy(0.10f))
                        .border(1.dp, Color.White.copy(0.14f), RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val length = pos.duration.coerceAtLeast(1L)
                    val progress = (pos.elapsed.toFloat() / length).coerceIn(0f, 1f)
                    Slider(
                        value = progress,
                        onValueChange = { frac -> model.player.seek((frac * length).toLong()) },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(0.24f)
                        ),
                        modifier = Modifier.fillMaxWidth().height(20.dp)
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            clock(pos.elapsed),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = Color.White.copy(0.75f)
                        )
                        Text(
                            clock(pos.duration),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = Color.White.copy(0.60f)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(onClick = { model.like(song) }) {
                            Icon(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = stringResource(if (liked) R.string.unlike else R.string.like),
                                tint = if (liked) accentColor else Color.White.copy(0.85f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            IconButton(onClick = { model.player.previous() }) {
                                Icon(
                                    Icons.Rounded.SkipPrevious,
                                    contentDescription = stringResource(R.string.previous),
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                            Box(
                                Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                                    .clickable { model.player.toggle() },
                                contentAlignment = Alignment.Center
                            ) {
                                if (now.buffering) {
                                    CircularProgressIndicator(Modifier.size(24.dp), color = Color.Black, strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(if (now.playing) R.string.pause else R.string.play),
                                        tint = Color(0xFF0B0D12),
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                            IconButton(onClick = { model.player.next() }) {
                                Icon(
                                    Icons.Rounded.SkipNext,
                                    contentDescription = stringResource(R.string.next),
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                        IconButton(
                            enabled = displayLines.isNotEmpty(),
                            onClick = { selecting = true }
                        ) {
                            Icon(
                                Icons.Rounded.FormatQuote,
                                contentDescription = stringResource(R.string.share_quote),
                                tint = if (displayLines.isNotEmpty()) Color.White.copy(0.85f) else Color.White.copy(0.30f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCardDialog) {
        val chosenLines = selectedIndices.sorted().mapNotNull { displayLines.getOrNull(it)?.words }
        val coverBmp = remember(auraVisuals.coverArt) {
            runCatching { auraVisuals.coverArt?.asAndroidBitmap() }.getOrNull()
        }
        QuoteCardDialog(
            song = song,
            lines = chosenLines,
            cover = coverBmp,
            palette = palette,
            onDismiss = { showCardDialog = false },
            onShare = { bmp ->
                scope.launch {
                    val file = withContext(Dispatchers.IO) { saveQuoteCardPng(context, bmp) }
                    shareQuoteCard(context, file, song)
                }
            },
            onSave = { bmp ->
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { saveQuoteCardToGallery(context, bmp, song) }
                    model.notify(if (ok) R.string.quote_saved else R.string.quote_save_failed)
                }
            }
        )
    }
}

@Composable
private fun QuoteCardDialog(
    song: Track,
    lines: List<String>,
    cover: Bitmap?,
    palette: AuraPalette,
    onDismiss: () -> Unit,
    onShare: (Bitmap) -> Unit,
    onSave: (Bitmap) -> Unit
) {
    var cardStyle by remember { mutableStateOf(QuoteCardStyle.COVER_GRADIENT) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(song.id, lines, cardStyle, cover, palette) {
        preview = withContext(Dispatchers.Default) {
            renderQuoteCardBitmap(
                song = song,
                lines = lines,
                style = cardStyle,
                cover = cover,
                palette = palette
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(0.84f))
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(18.dp)
        ) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.quote_card_title),
                        color = Color.White,
                        fontFamily = uiFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = Color.White)
                    }
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = preview
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.quote_card_title),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxHeight()
                                .aspectRatio(1080f / 1350f, matchHeightConstraintsFirst = true)
                                .clip(RoundedCornerShape(22.dp))
                                .border(1.dp, Color.White.copy(0.16f), RoundedCornerShape(22.dp))
                        )
                    } else {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    val styles = listOf(
                        QuoteCardStyle.COVER_GRADIENT to R.string.quote_style_gradient,
                        QuoteCardStyle.BENTO_DARK to R.string.quote_style_bento,
                        QuoteCardStyle.MINIMAL_LIGHT to R.string.quote_style_light
                    )
                    styles.forEach { (st, resId) ->
                        val selected = cardStyle == st
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(if (selected) Color.White else Color.White.copy(0.12f))
                                .border(1.dp, Color.White.copy(if (selected) 0f else 0.22f), CircleShape)
                                .clickable { cardStyle = st }
                                .padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Text(
                                stringResource(resId),
                                color = if (selected) Color(0xFF0B0D12) else Color.White,
                                fontFamily = uiFont,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(0.14f))
                            .border(1.dp, Color.White.copy(0.20f), RoundedCornerShape(16.dp))
                            .clickable(enabled = preview != null) { preview?.let(onSave) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.Download, null, Modifier.size(19.dp), tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.save_image),
                            color = Color.White,
                            fontFamily = uiFont,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .clickable(enabled = preview != null) { preview?.let(onShare) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.IosShare, null, Modifier.size(19.dp), tint = Color(0xFF0B0D12))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.share_action),
                            color = Color(0xFF0B0D12),
                            fontFamily = uiFont,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
