package app.regalia.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import app.regalia.R
import app.regalia.domain.Track
import app.regalia.domain.highResArtworkUrl
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Size as CoilSize
import kotlinx.coroutines.*
import kotlin.math.*

internal val LocalVM = staticCompositionLocalOf<MusicViewModel> { error("Missing view model") }
internal val LocalActions = staticCompositionLocalOf<Actions> { error("Missing navigation") }
internal val vm @Composable get() = LocalVM.current
internal val actions @Composable get() = LocalActions.current
@Composable internal fun Modifier.glass(radius: Dp = 22.dp, fill: Color = White.copy(.059f)) =
    this.clip(RoundedCornerShape(radius)).background(fill).border(1.dp,Edge,RoundedCornerShape(radius))

@Composable internal fun Label(value: String, size: Int = 15, color: Color = White,
                              weight: FontWeight = FontWeight.Normal, lines: Int = 1,
                              modifier: Modifier = Modifier) {
    Text(value,modifier,color,size.sp,fontFamily=uiFont,fontWeight=weight,maxLines=lines,overflow=TextOverflow.Ellipsis,
        lineHeight=(size * 1.31f).sp, letterSpacing=(if(size > 20) -.81 else -.18).sp)
}
@Composable internal fun Glyph(icon: ImageVector, label: Int, tint: Color = White, size: Dp = 23.dp,
                              modifier: Modifier = Modifier) =
    Icon(LineIcons.resolve(icon),stringResource(label),modifier.size(size),tint=tint)

@Composable internal fun Action(icon: ImageVector, label: Int, tint: Color = White, size: Dp = 23.dp,
                               modifier: Modifier = Modifier, click: () -> Unit) {
    val interaction=remember { MutableInteractionSource() }
    IconButton(onClick=click,modifier=modifier.pressScale(interaction),interactionSource=interaction) {
        if (look.motion) androidx.compose.animation.Crossfade(icon,animationSpec=tween(145),label="icon") {
            Glyph(it,label,tint,size)
        } else Glyph(icon,label,tint,size)
    }
}

@Composable internal fun TitleBar(title: String, back: Boolean = false, onBack: (() -> Unit)? = null, right: @Composable RowScope.() -> Unit = {}) {
    val nav = actions
    val glassChrome = look.mode != "spotify"
    val bento = look.mode == "bento"
    Row(Modifier.fillMaxWidth().padding(start = if (back && !glassChrome) 6.dp else 16.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (back) {
            if (bento) {
                BentoIconButton(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, size = 38.dp, shape = 12.dp) { onBack?.invoke() ?: nav.back() }
                Spacer(Modifier.width(12.dp))
            } else if (glassChrome) {
                DeckButton(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, size = 38.dp, shape = 13.dp) { onBack?.invoke() ?: nav.back() }
                Spacer(Modifier.width(12.dp))
            } else {
                Action(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back) { onBack?.invoke() ?: nav.back() }
            }
        }
        if (bento) BentoHeading(title, if (back) 24 else 26, if (back) FontWeight.Bold else FontWeight.ExtraBold,
            lines = 1, modifier = Modifier.weight(1f))
        else Label(title, if (back) 24 else 27, weight = if (back) FontWeight.Bold else FontWeight.ExtraBold,
            modifier = Modifier.weight(1f))
        right()
    }
}
@Composable internal fun Section(title: String, more: (() -> Unit)? = null) {
    val bento = look.mode == "bento"
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (bento) BentoHeading(title, 20, FontWeight.ExtraBold, lines = 2, modifier = Modifier.weight(1f))
        else Label(title, 20, weight = FontWeight.ExtraBold, modifier = Modifier.weight(1f), lines = 2)
        if (more != null) Box(Modifier.clip(CircleShape)
            .background(if (bento) Panel else White.copy(.065f))
            .border(1.dp, if (bento) bentoHairline() else Edge, CircleShape)
            .clickable(onClick = more)
            .padding(horizontal = 11.dp, vertical = 5.dp)) {
            Label(stringResource(R.string.see_all), 12, White.copy(.84f), FontWeight.SemiBold)
        }
    }
}

@Composable internal fun Pill(text: String, selected: Boolean = false, icon: ImageVector? = null,
                             modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bento = look.mode == "bento"
    val accent = Lilac
    val fg = if (selected) AccentDark else White
    val shape = CircleShape
    val bgModifier = when {
        selected && bento -> Modifier
            .background(accent, shape)
            .border(1.dp, accent, shape)
        bento -> Modifier
            .background(Panel, shape)
            .border(1.dp, bentoHairline(), shape)
        selected -> Modifier
            .background(Brush.verticalGradient(listOf(lerp(accent, Color.White, .12f), accent)), shape)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(.36f), Color.White.copy(.08f))), shape)
        else -> {
            val fill by animateColorAsState(White.copy(.075f), label = "pill")
            Modifier
                .background(fill, shape)
                .border(1.dp, Brush.verticalGradient(listOf(White.copy(.14f), White.copy(.05f))), shape)
        }
    }
    Row(modifier.clip(shape).then(bgModifier).pressClick(.96f, onClick)
        .padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = fg); Spacer(Modifier.width(6.dp)) }
        Label(text, 13, fg, FontWeight.SemiBold)
    }
}

@Composable internal fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val accent = Lilac
    val track by animateColorAsState(
        when {
            !enabled -> White.copy(.04f)
            checked -> accent
            else -> White.copy(.11f)
        }, tween(if (look.motion) 190 else 0), label = "switchTrack"
    )
    val rim by animateColorAsState(
        when {
            !enabled -> Edge
            checked -> lerp(accent, Color.White, .28f).copy(.65f)
            else -> White.copy(.16f)
        }, tween(if (look.motion) 190 else 0), label = "switchRim"
    )
    val thumbOffset by animateDpAsState(
        if (checked) 19.dp else 0.dp,
        if (look.motion) spring(dampingRatio = .72f, stiffness = 520f) else snap(),
        label = "switchThumb"
    )
    val thumbColor = if (checked) accent.contrast() else White.copy(if (enabled) .88f else .38f)
    Box(
        modifier
            .size(44.dp, 25.dp)
            .clip(CircleShape)
            .background(track)
            .border(1.dp, rim, CircleShape)
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
            }
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .offset(x = thumbOffset)
                .size(19.dp)
                .shadow(if (enabled) 2.dp else 0.dp, CircleShape)
                .background(thumbColor, CircleShape)
        )
    }
}

@Composable internal fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true
) {
    val accent = Lilac
    val trackBg = White.copy(.14f)
    val light = Ink.luminance() > .5f
    val thumbFill = if (light) Color.White else lerp(Ink, Color.White, .96f)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val currentRatio = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestRange by rememberUpdatedState(valueRange)
    val latestSteps by rememberUpdatedState(steps)
    fun map(rawRatio: Float): Float {
        val clamped = rawRatio.coerceIn(0f, 1f)
        val range = latestRange
        val v = range.start + clamped * (range.endInclusive - range.start)
        val s = latestSteps
        if (s <= 0) return v
        val total = s + 1
        val stepIndex = ((clamped * total) + 0.5f).toInt().coerceIn(0, total)
        return range.start + (stepIndex.toFloat() / total) * (range.endInclusive - range.start)
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val pad = 10.dp.toPx()
                    val usable = (size.width - pad * 2).coerceAtLeast(1f)
                    latestOnChange(map((down.position.x - pad) / usable))
                    do {
                        val event = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        event.consume()
                        latestOnChange(map((event.position.x - pad) / usable))
                    } while (event.pressed)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = 10.dp.toPx()
            val cy = size.height / 2f
            val trackH = 5.dp.toPx()
            val startX = pad
            val endX = size.width - pad
            val usable = (endX - startX).coerceAtLeast(1f)
            val thumbX = startX + currentRatio * usable
            drawRoundRect(
                color = trackBg,
                topLeft = Offset(startX, cy - trackH / 2f),
                size = Size(usable, trackH),
                cornerRadius = CornerRadius(trackH / 2f)
            )
            val activeBrush = Brush.horizontalGradient(
                listOf(lerp(accent, Color.White, .14f), accent),
                startX = startX,
                endX = thumbX.coerceAtLeast(startX + 1f)
            )
            drawRoundRect(
                brush = activeBrush,
                topLeft = Offset(startX, cy - trackH / 2f),
                size = Size((thumbX - startX).coerceAtLeast(0f), trackH),
                cornerRadius = CornerRadius(trackH / 2f),
                alpha = if (enabled) 1f else .4f
            )
            if (enabled) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(accent.copy(.34f), Color.Transparent),
                        center = Offset(thumbX, cy),
                        radius = 15.dp.toPx()
                    ),
                    radius = 15.dp.toPx(),
                    center = Offset(thumbX, cy)
                )
            }
            drawCircle(thumbFill, 8.5.dp.toPx(), Offset(thumbX, cy))
            drawCircle(accent.copy(if (enabled) .85f else .35f), 8.5.dp.toPx(), Offset(thumbX, cy), style = Stroke(2.dp.toPx()))
        }
    }
}

@Composable internal fun GlassDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
    dismissLabel: String? = stringResource(R.string.cancel),
    onDismissAction: () -> Unit = onDismiss,
    content: (@Composable ColumnScope.() -> Unit)? = null
) {
    val bento = look.mode == "bento"
    val light = Ink.luminance() > .5f
    val base = if (light) Panel.copy(.96f) else lerp(Ink, Panel, .86f).copy(.96f)
    val cardMod = if (bento) {
        Modifier.bentoSurface(24.dp, elevation = 14.dp, fill = Panel)
    } else {
        Modifier.shadow(if (light) 12.dp else 28.dp, RoundedCornerShape(24.dp))
            .frost(24.dp, base = base)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .widthIn(max = 420.dp)
                .then(cardMod)
                .padding(horizontal = 22.dp, vertical = 20.dp)
        ) {
            Column(Modifier.fillMaxWidth()) {
                Label(title, 20, White, FontWeight.Bold, lines = 3)
                if (content != null) {
                    Spacer(Modifier.height(14.dp))
                    content()
                }
                Spacer(Modifier.height(20.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (dismissLabel != null) {
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(White.copy(.06f))
                                .border(1.dp, Edge, CircleShape)
                                .clickable(onClick = onDismissAction)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Label(dismissLabel, 14, White.copy(.85f), FontWeight.SemiBold)
                        }
                    }
                    val confirmColor = if (destructive) Pink else Lilac
                    val confirmFg = confirmColor.contrast()
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .alpha(if (confirmEnabled) 1f else .42f)
                            .background(
                                Brush.verticalGradient(listOf(lerp(confirmColor, Color.White, .10f), confirmColor)),
                                CircleShape
                            )
                            .border(1.dp, Color.White.copy(.24f), CircleShape)
                            .clickable(enabled = confirmEnabled, onClick = onConfirm)
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Label(confirmLabel, 14, confirmFg, FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable internal fun SettingsSection(title: Int, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(title),
            fontFamily = uiFont,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = Quiet.copy(0.86f),
            letterSpacing = 0.15.sp,
            modifier = Modifier.padding(start = 14.dp, bottom = 7.dp, top = 4.dp)
        )
        Column(
            Modifier.fillMaxWidth().frost(18.dp, base = lerp(Ink, Panel, .55f)),
            content = body
        )
    }
}

@Composable internal fun RowDivider(start: Dp = 62.dp) {
    HorizontalDivider(Modifier.padding(start = start, end = 16.dp), color = Edge)
}

@Composable internal fun StatusBadge(text: String, active: Boolean) {
    val accent = Lilac
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (active) accent.copy(0.16f) else White.copy(0.06f))
            .border(1.dp, if (active) accent.copy(0.42f) else Edge, CircleShape)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Label(text, 11, if (active) accent else Quiet, FontWeight.SemiBold, lines = 1)
    }
}

@Composable internal fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    if (look.mode == "bento") {
        BentoSegmentedControl(options, selectedIndex, modifier, onSelect)
        return
    }
    val accent = Lilac
    val count = options.size.coerceAtLeast(1)
    val safeIndex = selectedIndex.coerceIn(0, count - 1)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(White.copy(0.055f))
            .border(1.dp, Edge, RoundedCornerShape(14.dp))
            .padding(4.dp)
    ) {
        val segWidth = maxWidth / count
        val indicatorOffset by animateDpAsState(
            targetValue = segWidth * safeIndex,
            animationSpec = if (look.motion) snappySpring() else snap(),
            label = "segThumb"
        )
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .offset(x = indicatorOffset)
                    .width(segWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.verticalGradient(listOf(lerp(accent, Color.White, 0.12f), accent)))
                    .border(1.dp, Color.White.copy(0.28f), RoundedCornerShape(10.dp))
            )
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEachIndexed { i, label ->
                val selected = i == safeIndex
                val fg by animateColorAsState(
                    if (selected) accent.contrast() else White.copy(0.80f),
                    tween(if (look.motion) 180 else 0),
                    label = "segFg"
                )
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics { this.selected = selected; role = Role.RadioButton }
                        .pressClick(0.95f) { onSelect(i) }
                        .padding(vertical = 9.dp, horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Label(label, 13, fg, if (selected) FontWeight.Bold else FontWeight.Medium, lines = 1)
                }
            }
        }
    }
}

@Composable internal fun MenuLine(icon: ImageVector, text: String, sub: String? = null,
                                 tint: Color = Lilac, end: @Composable () -> Unit = {}, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=onClick).padding(horizontal=14.dp,vertical=12.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(0.13f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(19.dp), tint = tint)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Label(text, 15, weight = FontWeight.Medium, lines = 2)
            if (sub != null) Label(sub, 12, Quiet, lines = 3, modifier = Modifier.padding(top = 2.dp))
        }
        end()
    }
}

@Composable internal fun Notice(icon: ImageVector, title: Int, detail: Int? = null, retry: (() -> Unit)? = null) {
    if (look.mode == "bento") {
        BentoEmptyState(icon, title, detail, if (retry != null) R.string.retry else null, retry)
        return
    }
    val accent = Lilac
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).frost(22.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(54.dp)
                    .background(Brush.radialGradient(listOf(accent.copy(.22f), accent.copy(.06f))), CircleShape)
                    .border(1.dp, accent.copy(.32f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(26.dp), tint = accent)
            }
            Text(
                stringResource(title), color = White, fontFamily = uiFont, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                lineHeight = 21.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (detail != null) Text(
                stringResource(detail), color = Quiet, fontFamily = uiFont, fontSize = 13.sp,
                lineHeight = 19.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (retry != null) Pill(stringResource(R.string.retry), true, Icons.Rounded.Refresh, onClick = retry)
        }
    }
}
@Composable internal fun Loading() = Box(Modifier.fillMaxWidth().padding(32.dp),contentAlignment=Alignment.Center) {
    CircularProgressIndicator(Modifier.size(25.dp),color=Lilac,strokeWidth=2.5.dp)
}

@Composable internal fun Cover(url: String, mod: Modifier, radius: Dp = 13.dp, key: String = url) {
    val color = remember(key) { Color.hsl((key.hashCode().toLong().absoluteValue % 360).toFloat(),.43f,.34f) }
    val upgraded = remember(url) { highResArtworkUrl(url) }
    var useFallback by remember(url) { mutableStateOf(false) }
    val activeUrl = if (useFallback || upgraded.isBlank()) url else upgraded
    val context = LocalContext.current
    Box(mod.clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(color,Panel))),
        contentAlignment=Alignment.Center) {
        Icon(Icons.Rounded.GraphicEq,null,Modifier.fillMaxSize(.45f),tint=Color.White.copy(.45f))
        if (activeUrl.isNotBlank()) {
            val request = remember(context, activeUrl) {
                ImageRequest.Builder(context)
                    .data(activeUrl)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                onError = {
                    if (!useFallback && upgraded != url && url.isNotBlank()) {
                        useFallback = true
                    }
                }
            )
        }
    }
}
@Composable internal fun Cover(song: Track, mod: Modifier, radius: Dp = 13.dp) = Cover(song.art,mod,radius,song.id)

private data class Artwork(val color: Color, val second: Color, val blurred: ImageBitmap? = null)
private val DefaultArt = Artwork(Color(0xFF203864),Color(0xFF21263C))

// The pre-Android 12 path works on a bounded texture, preserving the original aspect ratio.
internal fun soften(bitmap: Bitmap, amount: Int = 50): ImageBitmap {
    val strength = amount.coerceIn(1,50)
    val ratio = (224f-strength*3.1f)/max(bitmap.width,bitmap.height)
    val width = (bitmap.width*ratio).roundToInt().coerceAtLeast(1)
    val height = (bitmap.height*ratio).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(bitmap,width,height,true).copy(Bitmap.Config.ARGB_8888,true)
    val radius = 1+strength/7
    val count = radius*2+1
    var pixels = IntArray(width*height)
    small.getPixels(pixels,0,width,0,0,width,height)
    repeat(4) { pass ->
        val old = pixels
        pixels = IntArray(old.size) { i ->
            var r = 0; var g = 0; var b = 0
            for (k in -radius..radius) {
                val x = (i % width + if (pass % 2 == 0) k else 0).coerceIn(0,width-1)
                val y = (i / width + if (pass % 2 == 1) k else 0).coerceIn(0,height-1)
                val p = old[y * width + x]
                r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255
            }
            android.graphics.Color.rgb(r/count,g/count,b/count)
        }
    }
    small.setPixels(pixels,0,width,0,0,width,height)
    return small.asImageBitmap()
}

@Composable internal fun ArtBackground(song: Track?, full: Boolean, playing: Boolean = false) {
    val context = LocalContext.current
    val style = look
    val accent = Lilac
    val art by produceState(DefaultArt,song?.art,style.artColors) {
        if (!style.artColors) { value=DefaultArt; return@produceState }
        val link = song?.art?.takeIf { it.isNotBlank() } ?: run { value = DefaultArt; return@produceState }
        val drawable = context.imageLoader.execute(ImageRequest.Builder(context).data(link)
            .size(144).allowHardware(false).build()).drawable ?: run { value=DefaultArt; return@produceState }
        value = withContext(Dispatchers.Default) {
            val bitmap = drawable.toBitmap()
            val p = Palette.from(bitmap).maximumColorCount(12).generate()
            val primary = Color(p.getDominantColor(DefaultArt.color.toArgb()))
            Artwork(primary,Color(p.getVibrantColor(p.getMutedColor(DefaultArt.second.toArgb()))),
                if (Build.VERSION.SDK_INT < 31) soften(bitmap) else null)
        }
    }
    val primary by animateColorAsState(art.color,tween(if(style.motion) 950 else 0),label="dominant")
    val secondary by animateColorAsState(art.second,tween(if(style.motion) 1150 else 0),label="secondary")
    val phase = if (style.motion && style.artColors && song != null && playing) {
        val motion = rememberInfiniteTransition(label="ambient")
        motion.animateFloat(0f,1f,infiniteRepeatable(tween(11000,easing=FastOutSlowInEasing),
            RepeatMode.Reverse),label="drift")
    } else remember { mutableFloatStateOf(.1f) }
    if (style.mode == "bento") {
        BentoBackdrop(if (song == null) accent else primary, secondary, { phase.value }, full)
        return
    }
    Box(Modifier.fillMaxSize().background(Ink)) {
        Wallpaper(style)
        if (!style.artColors || (song==null && style.mode!="art")) return@Box
        if (full && Build.VERSION.SDK_INT < 31) art.blurred?.let {
            Image(it,null,Modifier.matchParentSize().alpha(.26f),contentScale=ContentScale.Crop)
        }
        Canvas(Modifier.matchParentSize().then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(62.dp) else Modifier)) {
            val d = phase.value
            val h = size.height
            val w = size.width
            fun glow(color: Color, x: Float, y: Float, radius: Float, strength: Float) {
                drawRect(Brush.radialGradient(listOf(color.copy(alpha=strength),Color.Transparent),
                    center=Offset(x*w,y*h),radius=w*radius))
            }
            glow(if(song==null) accent else primary,.15f+d*.42f,.08f,1.05f,if(full) .48f else .14f)
            glow(secondary,.96f-d*.24f,if(full) .44f else .1f,.88f,if(full) .48f else .105f)
            if (full) glow(primary,.2f,.81f,.82f,.24f)
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(if(full) Ink.copy(.32f) else Color.Transparent,Ink.copy(if(full) .60f else if (style.walls.isNotEmpty()) .05f else .9f)))))
    }
}
