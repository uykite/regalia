package app.regalia.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Random

// Motion presets inspired by easing.dev (Expo/Swift ease-out & crisp low-bounce spring)
internal val BentoEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
internal fun <T> bentoSpring() = spring<T>(dampingRatio = 0.82f, stiffness = 540f)

@Composable internal fun Modifier.staggerReveal(index: Int): Modifier {
    if (!look.motion) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index.coerceIn(0, 6) * 45L)
        progress.animateTo(1f, tween(250, easing = BentoEaseOut))
    }
    return graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * 14.dp.toPx()
    }
}

@Composable internal fun bentoHairline(selected: Boolean = false): Color = when {
    selected -> Lilac.copy(alpha = 0.55f)
    Ink.luminance() > 0.5f -> Color.Black.copy(alpha = 0.08f)
    else -> Color.White.copy(alpha = 0.09f)
}

@Composable internal fun Modifier.bentoSurface(
    corner: Dp = cardRadius,
    selected: Boolean = false,
    elevation: Dp = 0.dp,
    fill: Color = Panel
): Modifier {
    val shape = RoundedCornerShape(corner)
    val light = Ink.luminance() > 0.5f
    val elevated = if (elevation > 0.dp) {
        this.shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = Color.Black.copy(if (light) 0.08f else 0.32f),
            spotColor = Color.Black.copy(if (light) 0.12f else 0.42f)
        )
    } else this
    return elevated
        .clip(shape)
        .background(fill)
        .border(1.dp, bentoHairline(selected), shape)
}

@Composable internal fun Modifier.edgeFade(fadeWidth: Dp = 18.dp): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val w = size.width
            if (w <= 0f) return@drawWithContent
            val fraction = (fadeWidth.toPx() / w).coerceIn(0f, 0.25f)
            if (fraction <= 0f) return@drawWithContent
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    fraction to Color.Black,
                    (1f - fraction) to Color.Black,
                    1f to Color.Transparent
                ),
                blendMode = BlendMode.DstIn
            )
        }

private val bentoGrainShader: ShaderBrush by lazy {
    val size = 64
    val random = Random(42L)
    val pixels = IntArray(size * size)
    for (i in pixels.indices) {
        val v = if (random.nextBoolean()) 255 else 0
        val a = 7 + random.nextInt(6)
        pixels[i] = android.graphics.Color.argb(a, v, v, v)
    }
    val bmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

@Composable internal fun BentoBackdrop(primary: Color, secondary: Color, phase: Float, full: Boolean) {
    val style = look
    val light = Ink.luminance() > 0.5f
    val accent = Lilac
    Box(Modifier.fillMaxSize().background(Ink)) {
        Wallpaper(style)
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (style.artColors) {
                val baseAlpha = when {
                    full && light -> 0.20f
                    full -> 0.28f
                    light -> 0.11f
                    else -> 0.18f
                }
                val warmTint = if (light) Color(0xFFFFD8C2) else Color(0xFF4F46E5)
                val drift = phase * 0.18f
                drawRect(
                    Brush.radialGradient(
                        listOf(primary.copy(alpha = baseAlpha * 1.15f), Color.Transparent),
                        center = Offset(w * (0.18f + drift), h * 0.10f),
                        radius = w * 0.95f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(secondary.copy(alpha = baseAlpha), Color.Transparent),
                        center = Offset(w * (0.88f - drift * 0.7f), h * (if (full) 0.42f else 0.22f)),
                        radius = w * 0.85f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(accent.copy(alpha = baseAlpha * 0.62f), Color.Transparent),
                        center = Offset(w * 0.52f, h * (if (full) 0.78f else 0.04f)),
                        radius = w * 0.78f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(warmTint.copy(alpha = baseAlpha * (if (light) 0.85f else 0.45f)), Color.Transparent),
                        center = Offset(w * 0.92f, h * 0.88f),
                        radius = w * 0.75f
                    )
                )
            }
            if (!full) {
                val spacing = 22.dp.toPx()
                val dotRadius = 1.dp.toPx()
                val dotColor = if (light) Color.Black.copy(alpha = 0.045f) else Color.White.copy(alpha = 0.055f)
                var y = spacing * 0.5f
                while (y < h) {
                    var x = spacing * 0.5f
                    while (x < w) {
                        drawCircle(dotColor, radius = dotRadius, center = Offset(x, y))
                        x += spacing
                    }
                    y += spacing
                }
            }
            drawRect(bentoGrainShader, alpha = if (light) 0.45f else 0.35f)
        }
    }
}

@Composable internal fun BentoHeading(
    text: String,
    size: Int = 20,
    weight: FontWeight = FontWeight.Bold,
    lines: Int = 2,
    color: Color = White,
    textAlign: TextAlign = TextAlign.Start,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontFamily = uiFont,
        fontSize = size.sp,
        fontWeight = weight,
        lineHeight = (size * 1.24f).sp,
        letterSpacing = if (size >= 22) (-0.75).sp else (-0.25).sp,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        style = TextStyle(lineBreak = LineBreak.Heading)
    )
}

@Composable internal fun BentoEyebrow(
    text: String,
    color: Color = Quiet,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontFamily = uiFont,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable internal fun BentoBadge(
    text: String,
    accent: Boolean = false,
    dot: Boolean = false,
    onImage: Boolean = false,
    modifier: Modifier = Modifier
) {
    val light = Ink.luminance() > 0.5f
    val bg = when {
        onImage -> Color.Black.copy(alpha = 0.52f)
        accent -> Lilac.copy(alpha = if (light) 0.12f else 0.20f)
        else -> if (light) Color.Black.copy(alpha = 0.055f) else Color.White.copy(alpha = 0.08f)
    }
    val fg = when {
        onImage -> Color.White
        accent -> Lilac
        else -> Quiet
    }
    val rim = when {
        onImage -> Color.White.copy(alpha = 0.18f)
        accent -> Lilac.copy(alpha = 0.35f)
        else -> bentoHairline()
    }
    val dotColor = when {
        onImage && accent -> Color(0xFF4ADE80)
        onImage -> Color.White
        else -> Lilac
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, rim, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dot) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        }
        Text(
            text = text,
            color = fg,
            fontFamily = uiFont,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable internal fun BentoChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg by animateColorAsState(
        if (selected) Lilac else Panel,
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoChipBg"
    )
    val fg by animateColorAsState(
        if (selected) AccentDark else White.copy(alpha = 0.86f),
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoChipFg"
    )
    val rim = if (selected) Lilac else bentoHairline()
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, rim, CircleShape)
            .pressClick(0.95f, onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontFamily = uiFont,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable internal fun BentoIconButton(
    icon: ImageVector,
    label: Int,
    active: Boolean = false,
    size: Dp = 38.dp,
    shape: Dp = 12.dp,
    onClick: () -> Unit
) {
    val light = Ink.luminance() > 0.5f
    val fill by animateColorAsState(
        if (active) Lilac.copy(alpha = if (light) 0.12f else 0.18f) else Panel,
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoBtnFill"
    )
    val tint by animateColorAsState(
        if (active) Lilac else White.copy(alpha = 0.90f),
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoBtnTint"
    )
    Box(
        modifier = Modifier
            .size(size)
            .bentoSurface(corner = shape, selected = active, fill = fill)
            .pressClick(0.92f, onClick),
        contentAlignment = Alignment.Center
    ) {
        Glyph(icon, label, tint, size * 0.52f)
    }
}

@Composable internal fun BentoSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    val light = Ink.luminance() > 0.5f
    val count = options.size.coerceAtLeast(1)
    val safeIndex = selectedIndex.coerceIn(0, count - 1)
    val trackFill = if (light) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.06f)
    val thumbFill = if (light) Panel else Lilac
    val selectedFg = if (light) White else AccentDark
    val idleFg = Quiet

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(trackFill)
            .border(1.dp, bentoHairline(), RoundedCornerShape(13.dp))
            .padding(3.dp)
    ) {
        val segWidth = maxWidth / count
        val offset by animateDpAsState(
            targetValue = segWidth * safeIndex,
            animationSpec = if (look.motion) bentoSpring() else snap(),
            label = "bentoSegThumb"
        )
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .offset(x = offset)
                    .width(segWidth)
                    .fillMaxHeight()
                    .bentoSurface(
                        corner = 10.dp,
                        selected = !light,
                        elevation = if (light) 2.dp else 0.dp,
                        fill = thumbFill
                    )
            )
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEachIndexed { i, label ->
                val isSelected = i == safeIndex
                val fg by animateColorAsState(
                    if (isSelected) selectedFg else idleFg,
                    tween(if (look.motion) 150 else 0, easing = BentoEaseOut),
                    label = "bentoSegFg"
                )
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics { this.selected = isSelected; role = Role.RadioButton }
                        .pressClick(0.96f) { onSelect(i) }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = fg,
                        fontFamily = uiFont,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable internal fun BentoSkeletonRow() {
    val light = Ink.luminance() > 0.5f
    val tone = if (light) Color.Black.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.08f)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(20.dp, 10.dp).background(tone, CircleShape))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(46.dp).background(tone, RoundedCornerShape(10.dp)))
        Column(
            Modifier.weight(1f).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.fillMaxWidth(0.68f).height(12.dp).background(tone, CircleShape))
            Box(Modifier.fillMaxWidth(0.42f).height(10.dp).background(tone, CircleShape))
        }
        Box(Modifier.size(28.dp, 10.dp).background(tone, CircleShape))
    }
}

@Composable internal fun BentoEmptyState(
    icon: ImageVector,
    title: Int,
    detail: Int? = null,
    actionLabel: Int? = null,
    onAction: (() -> Unit)? = null
) {
    val light = Ink.luminance() > 0.5f
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .bentoSurface(cardRadius, fill = Panel)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Lilac.copy(alpha = if (light) 0.10f else 0.16f))
                    .border(1.dp, Lilac.copy(alpha = 0.25f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(24.dp), tint = Lilac)
            }
            BentoHeading(
                text = stringResource(title),
                size = 16,
                weight = FontWeight.SemiBold,
                lines = 2,
                textAlign = TextAlign.Center
            )
            if (detail != null) {
                Text(
                    text = stringResource(detail),
                    color = Quiet,
                    fontFamily = uiFont,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                Pill(
                    text = stringResource(actionLabel),
                    selected = true,
                    icon = if (actionLabel == app.regalia.R.string.retry) Icons.Rounded.Refresh else null,
                    onClick = onAction
                )
            }
        }
    }
}
