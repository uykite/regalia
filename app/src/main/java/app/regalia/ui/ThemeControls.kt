package app.regalia.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import app.regalia.R
import app.regalia.data.*
import coil.compose.AsyncImage
import kotlin.math.roundToInt

@Composable internal fun PanelGroup(title: Int, icon: ImageVector, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 7.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, null, Modifier.size(14.dp), tint = Quiet.copy(0.82f))
            Text(
                stringResource(title),
                fontFamily = uiFont,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Quiet.copy(0.86f),
                letterSpacing = 0.15.sp,
                maxLines = 2
            )
        }
        Column(
            Modifier.fillMaxWidth().frost(18.dp, base = lerp(Ink, Panel, .55f)).padding(vertical = 4.dp),
            content = body
        )
    }
}

@Composable internal fun EditorHint(text: Int) {
    Label(stringResource(text),13,Quiet,lines=5,modifier=Modifier.padding(horizontal=16.dp,vertical=11.dp))
}

@Composable internal fun ToggleRow(text: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!checked) }.padding(horizontal=16.dp,vertical=11.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Label(text,15,lines=2,modifier=Modifier.weight(1f).padding(end=12.dp))
        GlassSwitch(checked,change)
    }
}

@Composable internal fun TuneRow(label: Int, value: Int, range: IntRange, unit: String="%", update: (Int) -> Unit) {
    Column(Modifier.padding(horizontal=16.dp).padding(top=12.dp,bottom=4.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Label(stringResource(label),14,White,FontWeight.Medium,lines=2,modifier=Modifier.weight(1f))
            Text("$value$unit",fontFamily=FontFamily.Monospace,fontSize=12.sp,color=Lilac,fontWeight=FontWeight.Bold)
        }
        Spacer(Modifier.height(2.dp))
        GlassSlider(value.toFloat(),{ update(it.roundToInt()) },valueRange=range.first.toFloat()..range.last.toFloat(),
            steps=if(range.last-range.first<=8) range.last-range.first-1 else 0)
    }
}

@Composable internal fun LiveThemeMiniPhone(
    draft: Look,
    page: Int,
    onPageChange: (Int) -> Unit,
    onFromCover: () -> Unit,
    onExpand: () -> Unit
) {
    val current by vm.player.now.collectAsState()
    val bars = remember { app.regalia.domain.waveform(emptyList(), "preview", 28) }
    val sample = current.track ?: mixLead("daily")
    val cover = sample?.art?.takeIf { it.isNotBlank() }
    val tabs = listOf(R.string.theme_preview_home, R.string.theme_preview_player, R.string.theme_preview_library)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                tabs.forEachIndexed { idx, res ->
                    val active = page == idx
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(if (active) Lilac.copy(.18f) else White.copy(.06f))
                            .border(1.dp, if (active) Lilac.copy(.55f) else Edge, CircleShape)
                            .clickable { onPageChange(idx) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Label(
                            stringResource(res),
                            11,
                            if (active) White else Quiet,
                            if (active) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(White.copy(.07f))
                    .border(1.dp, Edge, CircleShape)
                    .clickable(onClick = onFromCover)
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(13.dp), tint = Lilac)
                    Label(stringResource(R.string.theme_from_cover), 11, White, FontWeight.SemiBold)
                }
            }
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(White.copy(.07f))
                    .border(1.dp, Edge, CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.preview), onClick = onExpand),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.OpenInFull,
                    stringResource(R.string.preview),
                    Modifier.size(14.dp),
                    tint = White
                )
            }
        }

        ThemeProvider(draft) {
            val corner = draft.corners.coerceIn(4, 24).dp
            val isLight = Ink.luminance() > 0.5f
            val borderTint = if (isLight) Color.Black.copy(0.10f) else Color.White.copy(0.14f)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Ink)
                    .border(1.dp, borderTint, RoundedCornerShape(18.dp))
                    .clickable(onClickLabel = stringResource(R.string.preview), onClick = onExpand)
            ) {
                if (draft.walls.isNotEmpty()) {
                    Wallpaper(draft)
                } else if (draft.artColors && cover != null) {
                    AsyncImage(
                        cover,
                        null,
                        Modifier.matchParentSize().alpha(0.24f),
                        contentScale = ContentScale.Crop
                    )
                    Box(
                        Modifier.matchParentSize().background(
                            Brush.verticalGradient(
                                listOf(Ink.copy(0.55f), Ink.copy(0.86f))
                            )
                        )
                    )
                }
                when (page) {
                    0 -> {
                        Column(
                            Modifier.fillMaxSize().padding(11.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Label(draft.profile, 13, White, FontWeight.ExtraBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(16.dp).clip(CircleShape).background(Panel).border(1.dp, borderTint, CircleShape))
                                    Box(Modifier.size(16.dp).clip(CircleShape).background(Lilac))
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth().weight(1f).padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Box(
                                    Modifier.weight(1.35f).fillMaxHeight()
                                        .clip(RoundedCornerShape(corner))
                                        .background(Brush.linearGradient(listOf(Lilac.copy(0.85f), Panel)))
                                        .border(1.dp, borderTint, RoundedCornerShape(corner))
                                        .padding(8.dp)
                                ) {
                                    Column(Modifier.align(Alignment.BottomStart)) {
                                        Label(sample?.title ?: stringResource(R.string.daily), 11, Color.White, FontWeight.Bold)
                                        Label(sample?.artist ?: "Regalia", 9, Color.White.copy(0.8f))
                                    }
                                }
                                Column(
                                    Modifier.weight(1f).fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        Modifier.weight(1f).fillMaxWidth()
                                            .clip(RoundedCornerShape(corner * 0.7f))
                                            .background(Panel)
                                            .border(1.dp, borderTint, RoundedCornerShape(corner * 0.7f))
                                            .padding(horizontal = 8.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Label(stringResource(R.string.my_wave), 10, White, FontWeight.SemiBold)
                                    }
                                    Box(
                                        Modifier.weight(1f).fillMaxWidth()
                                            .clip(RoundedCornerShape(corner * 0.7f))
                                            .background(Panel)
                                            .border(1.dp, borderTint, RoundedCornerShape(corner * 0.7f))
                                            .padding(horizontal = 8.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Label(stringResource(R.string.likes), 10, Quiet, FontWeight.SemiBold)
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(if (draft.floating) 20.dp else 8.dp))
                                    .background(Panel.copy(draft.miniOpacity / 100f))
                                    .border(1.dp, borderTint, RoundedCornerShape(if (draft.floating) 20.dp else 8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    MixArtwork(sample, Modifier.size(20.dp), (corner * 0.35f).coerceAtLeast(4.dp))
                                    Label(sample?.title ?: stringResource(R.string.daily), 10, White, FontWeight.SemiBold)
                                }
                                Box(Modifier.size(18.dp).clip(CircleShape).background(Lilac), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(12.dp), tint = AccentDark)
                                }
                            }
                        }
                    }
                    1 -> {
                        val fg = Lilac
                        val bg = White.copy(.30f)
                        Row(
                            Modifier.fillMaxSize().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            MixArtwork(
                                sample,
                                Modifier.size((86 * draft.coverSize / 100).dp).alpha(draft.coverOpacity / 100f),
                                corner
                            )
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Label(sample?.title ?: stringResource(R.string.daily), 14, White, FontWeight.Bold)
                                Label(sample?.artist ?: draft.profile, 11, Quiet)
                                Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                                    bars.forEachIndexed { idx, amt ->
                                        val x = (idx + .5f) * size.width / bars.size
                                        val y = amt * size.height * .45f
                                        drawLine(
                                            if (idx < 14) fg else bg,
                                            androidx.compose.ui.geometry.Offset(x, size.height / 2 - y),
                                            androidx.compose.ui.geometry.Offset(x, size.height / 2 + y),
                                            2.dp.toPx(), StrokeCap.Round
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Rounded.SkipPrevious, null, Modifier.size(18.dp), tint = Quiet)
                                    Box(Modifier.size(30.dp).clip(CircleShape).background(Lilac), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Rounded.Pause, null, Modifier.size(18.dp), tint = AccentDark)
                                    }
                                    Icon(Icons.Rounded.SkipNext, null, Modifier.size(18.dp), tint = Quiet)
                                }
                            }
                        }
                    }
                    else -> {
                        Column(
                            Modifier.fillMaxSize().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Label(stringResource(R.string.your_library), 14, White, FontWeight.ExtraBold)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(R.string.likes, R.string.stats_title, R.string.local_music).forEach { lbl ->
                                    Column(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(corner * 0.7f))
                                            .background(Panel)
                                            .border(1.dp, borderTint, RoundedCornerShape(corner * 0.7f))
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(Modifier.size(18.dp).clip(RoundedCornerShape(6.dp)).background(Lilac.copy(0.22f)))
                                        Label(stringResource(lbl), 10, White, FontWeight.SemiBold)
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(corner * 0.7f))
                                    .background(Panel)
                                    .border(1.dp, borderTint, RoundedCornerShape(corner * 0.7f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                MixArtwork(sample, Modifier.size(28.dp), (corner * 0.4f).coerceAtLeast(4.dp))
                                Column(Modifier.weight(1f)) {
                                    Label(stringResource(R.string.smart_playlists), 11, White, FontWeight.Bold)
                                    Label(stringResource(R.string.smart_fast), 9, Quiet)
                                }
                                Box(Modifier.size(8.dp).clip(CircleShape).background(Lilac))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun StyleCard(item: Look, selected: Boolean, modifier: Modifier, change: () -> Unit) {
    val tint=item.accent.rgb()
    Column(modifier.clip(RoundedCornerShape(13.dp)).background(Panel)
        .border(if(selected) 2.dp else 1.dp,if(selected) Lilac else Edge,RoundedCornerShape(13.dp))
        .clickable(onClick=change).padding(5.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(79.dp).clip(RoundedCornerShape(8.dp)).background(item.background.rgb())) {
            when(item.mode) {
                "spotify" -> Column(Modifier.padding(6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(9.dp).background(Color(0xFFB49BCB),CircleShape))
                        Box(Modifier.size(20.dp,9.dp).background(tint,CircleShape))
                    }
                    moods.chunked(2).forEach { pair ->
                        Row(horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                            pair.forEach {
                                Row(Modifier.weight(1f).background(item.card.rgb(),RoundedCornerShape(2.dp))) {
                                    MixArtwork(mixLead(it.id),Modifier.size(14.dp),2.dp)
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                        moods.take(3).forEach { MixArtwork(mixLead(it.id),Modifier.weight(1f).aspectRatio(1f),2.dp) }
                    }
                }
                "wave" -> Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                    MixArtwork(mixLead("daily"),Modifier.size(39.dp),6.dp)
                    Box(Modifier.padding(vertical=4.dp).size(48.dp,2.dp).background(tint,CircleShape))
                    Icon(Icons.Rounded.PlayArrow,null,Modifier.size(16.dp).background(tint,CircleShape).padding(2.dp),tint=Color.White)
                }
                "bento" -> Column(Modifier.fillMaxSize().background(Color(0xFFF5F6F9)).padding(6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.weight(1.15f).fillMaxHeight().background(tint,RoundedCornerShape(5.dp)))
                        Column(Modifier.weight(1f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.weight(1f).fillMaxWidth().background(Color.White,RoundedCornerShape(5.dp))
                                .border(1.dp,Color.Black.copy(.08f),RoundedCornerShape(5.dp)))
                            Box(Modifier.weight(1f).fillMaxWidth().background(tint.copy(.18f),RoundedCornerShape(5.dp))
                                .border(1.dp,tint.copy(.32f),RoundedCornerShape(5.dp)))
                        }
                    }
                    Box(Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(.62f).height(9.dp)
                        .background(Color.White,CircleShape)
                        .border(1.dp,Color.Black.copy(.08f),CircleShape))
                }
                else -> {
                    MixArtwork(mixLead("daily"),Modifier.matchParentSize(),0.dp)
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.7f)))))
                    Icon(Icons.Rounded.PlayArrow,null,Modifier.align(Alignment.BottomEnd).padding(7.dp).size(19.dp)
                        .background(tint,CircleShape).padding(3.dp),tint=Color.Black)
                }
            }
        }
        Label(item.name,12,if(selected) White else Quiet,FontWeight.SemiBold,modifier=Modifier.padding(vertical=6.dp))
    }
}

@Composable internal fun ThemeStyle(d: Look, update: (Look) -> Unit) {
    var edit by rememberSaveable { mutableIntStateOf(-1) }
    PanelGroup(R.string.app_style,Icons.Rounded.DashboardCustomize) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
            listOf(presets[3],presets[1],presets[0],presets[2]).chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    row.forEach { s ->
                        StyleCard(s,s.mode==d.mode,Modifier.weight(1f).testTag("style-"+s.mode)) { if(s.mode!=d.mode) update(d.style(s.mode)) }
                    }
                }
            }
        }
        if (d.mode == "bento") {
            HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = Edge)
            Box(Modifier.testTag("bento-tactile-toggle")) {
                ToggleRow(stringResource(R.string.bento_tactile), d.tactile) { update(d.copy(tactile = it)) }
            }
            EditorHint(R.string.bento_tactile_info)
        }
    }
    PanelGroup(R.string.colors,Icons.Rounded.Palette) {
        Label(stringResource(R.string.scheme),14,modifier=Modifier.padding(horizontal=14.dp,vertical=12.dp))
        Row(Modifier.padding(horizontal=11.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            listOf("dark" to R.string.dark,"light" to R.string.light,"system" to R.string.edit_auto).forEach { (id,res) ->
                val selected=id==d.scheme
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Panel)
                    .border(if(selected) 2.dp else 1.dp,if(selected) Lilac else Edge,RoundedCornerShape(12.dp))
                    .clickable { if (!selected) update(d.switchScheme(id)) }.padding(5.dp),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    val dark=Color(0xFF0A0A0C)
                    val light=Color(0xFFEDEDF0)
                    val scheme=when(id) { "dark" -> listOf(dark,dark); "light" -> listOf(light,light); else -> listOf(dark,light) }
                    Row(Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(7.dp))
                        .background(Brush.linearGradient(.49f to scheme[0],.51f to scheme[1])).padding(5.dp)) {
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                            repeat(3) { Box(Modifier.fillMaxWidth(.8f).height(3.dp).background(if(it==0) Lilac else Color.Gray,CircleShape)) }
                        }
                        Column(Modifier.weight(2.4f).padding(start=5.dp)) {
                            Box(Modifier.fillMaxWidth(.7f).height(4.dp).background(Color.Gray,CircleShape))
                            Box(Modifier.padding(top=5.dp).fillMaxWidth().height(15.dp).background(Color.Gray.copy(.24f),RoundedCornerShape(4.dp)))
                        }
                    }
                    Label(stringResource(res),12,modifier=Modifier.padding(vertical=5.dp))
                }
            }
        }
        Label(stringResource(R.string.theme),14,modifier=Modifier.padding(horizontal=14.dp,vertical=12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=11.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            presets.sortedByDescending { it.mode==d.mode && it in presets.take(4) }.forEach { p ->
                val active=p.accent.equals(d.accent,true) && p.background.equals(d.background,true) && p.card==d.card
                Column(Modifier.width(90.dp).clip(RoundedCornerShape(12.dp)).background(Panel)
                    .border(if(active) 2.dp else 1.dp,if(active) Lilac else Edge,RoundedCornerShape(12.dp))
                    .clickable { update(d.colors(p)) }.padding(5.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Column(Modifier.fillMaxWidth().height(43.dp).clip(RoundedCornerShape(8.dp))
                        .background(p.background.rgb(),RoundedCornerShape(8.dp))
                        .border(1.dp,Edge,RoundedCornerShape(8.dp)).padding(6.dp),
                        verticalArrangement=Arrangement.SpaceBetween) {
                        Box(Modifier.size(13.dp).background(p.accent.rgb(),CircleShape))
                        Box(Modifier.fillMaxWidth().height(11.dp).background(p.card.rgb(),RoundedCornerShape(4.dp))
                            .border(1.dp,if(p.card.rgb().luminance()>.5f) Color.Black.copy(.08f) else Color.White.copy(.06f),RoundedCornerShape(4.dp)))
                    }
                    Label(p.name,12,modifier=Modifier.padding(vertical=5.dp))
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical=14.dp),color=Edge)
        val fields=listOf(R.string.accent to d.accent,R.string.background to d.background,R.string.surface_color to d.card,
            R.string.foreground to d.foreground,R.string.secondary_text to d.secondary)
        fields.forEachIndexed { i,(res,hex) ->
            val expanded = edit == i
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { edit = if (expanded) -1 else i }
                        .padding(horizontal=16.dp,vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically
                ) {
                    Box(Modifier.size(27.dp).background(hex.rgb(),CircleShape).border(1.dp,White.copy(.2f),CircleShape))
                    Label(stringResource(res),15,modifier=Modifier.weight(1f).padding(horizontal=12.dp))
                    Label(hex.uppercase(),13,if (expanded) Lilac else Quiet,FontWeight.Medium)
                    Icon(
                        if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        null, Modifier.padding(start=5.dp).size(19.dp), tint=if (expanded) Lilac else Quiet
                    )
                }
                if (expanded) {
                    InlineColorEditor(hex) { nextHex ->
                        val custom = if (i != 0 && d.scheme == "system") d.copy(scheme = "dark") else d
                        update(
                            when (i) {
                                0 -> custom.copy(accent = nextHex)
                                1 -> custom.copy(background = nextHex)
                                2 -> custom.copy(card = nextHex)
                                3 -> custom.copy(foreground = nextHex)
                                else -> custom.copy(secondary = nextHex)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable private fun InlineColorEditor(initial: String, onChange: (String) -> Unit) {
    var hex by remember(initial) { mutableStateOf(initial.drop(1).uppercase()) }
    val color = if (hex.length == 6) ("#$hex").rgb() else initial.rgb()
    val shades = listOf(
        "0066FF", "FF5500", "1ED760", "FF365F", "FF85C2", "BE67FF", "7AA2FF", "08CEE0",
        "F8C955", "FFFFFF", "B3B3B3", "56565C", "292929", "14171F", "0B0D12", "000000"
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(bottom = 12.dp)
            .frost(14.dp, base = Ink.copy(0.45f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            shades.forEach { swatch ->
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(("#$swatch").rgb())
                        .border(if (hex == swatch) 2.dp else 1.dp, if (hex == swatch) White else Edge, CircleShape)
                        .clickable {
                            hex = swatch
                            onChange("#$swatch")
                        }
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.width(108.dp).frost(10.dp, base = Ink.copy(.55f)).padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("#", fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Quiet, fontWeight = FontWeight.Bold)
                BasicTextField(
                    hex,
                    { text ->
                        val cleaned = text.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                        hex = cleaned
                        if (cleaned.length == 6) onChange("#$cleaned")
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = White, fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    cursorBrush = SolidColor(Lilac),
                    modifier = Modifier.weight(1f).padding(start = 2.dp)
                )
            }
            Column(Modifier.weight(1f)) {
                listOf("R", "G", "B").forEachIndexed { chIdx, channel ->
                    val components = listOf(color.red, color.green, color.blue).map { (it * 255).roundToInt() }.toMutableList()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(26.dp)) {
                        Text(channel, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Quiet, fontWeight = FontWeight.Bold, modifier = Modifier.width(14.dp))
                        GlassSlider(
                            components[chIdx].toFloat(),
                            { value ->
                                components[chIdx] = value.roundToInt().coerceIn(0, 255)
                                val nextHex = components.joinToString("") { it.toString(16).padStart(2, '0') }.uppercase()
                                hex = nextHex
                                onChange("#$nextHex")
                            },
                            Modifier.weight(1f),
                            valueRange = 0f..255f
                        )
                    }
                }
            }
        }
    }
}

@Composable private fun ColorDialog(title: Int, initial: String, cancel: () -> Unit, done: (String) -> Unit) {
    var hex by rememberSaveable { mutableStateOf(initial.drop(1).uppercase()) }
    val color=if(hex.length==6) ("#"+hex).rgb() else initial.rgb()
    val shades = listOf("0066FF","FF5500","1ED760","FF365F","FF85C2","BE67FF","7AA2FF","08CEE0","F8C955",
        "FFFFFF","B3B3B3","56565C","292929","121212","09090C","000000")
    GlassDialog(
        title = stringResource(title),
        onDismiss = cancel,
        confirmLabel = stringResource(R.string.apply_palette),
        confirmEnabled = hex.length == 6,
        onConfirm = { done("#" + hex) }
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                shades.forEach { swatch ->
                    Box(Modifier.size(32.dp).clip(CircleShape).background(("#"+swatch).rgb())
                        .border(if(hex==swatch) 2.dp else 1.dp,if(hex==swatch) White else Edge,CircleShape)
                        .clickable { hex=swatch })
                }
            }
            Row(Modifier.padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(color,RoundedCornerShape(14.dp)).border(1.dp,White.copy(.22f),RoundedCornerShape(14.dp)))
                Row(
                    Modifier.weight(1f).padding(start=12.dp).frost(14.dp,base=Ink.copy(.5f))
                        .padding(horizontal=14.dp,vertical=12.dp),
                    verticalAlignment=Alignment.CenterVertically
                ) {
                    Text("#",fontFamily=FontFamily.Monospace,fontSize=15.sp,color=Quiet,fontWeight=FontWeight.Bold)
                    BasicTextField(
                        hex,
                        { text -> hex = text.uppercase().filter { it in "0123456789ABCDEF" }.take(6) },
                        singleLine = true,
                        textStyle = TextStyle(color = White, fontFamily = FontFamily.Monospace, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        cursorBrush = SolidColor(Lilac),
                        modifier = Modifier.weight(1f).padding(start = 4.dp)
                    )
                }
            }
            listOf("R","G","B").forEachIndexed { i,channel ->
                val components=listOf(color.red,color.green,color.blue).map { (it*255).roundToInt() }.toMutableList()
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(channel,fontFamily=FontFamily.Monospace,fontSize=13.sp,color=White,fontWeight=FontWeight.Bold,modifier=Modifier.width(20.dp))
                    GlassSlider(components[i].toFloat(),{ value ->
                        components[i]=value.roundToInt()
                        hex=components.joinToString("") { it.toString(16).padStart(2,'0') }.uppercase()
                    },Modifier.weight(1f),valueRange=0f..255f)
                    Text(components[i].toString(),fontFamily=FontFamily.Monospace,fontSize=12.sp,color=Quiet,
                        modifier=Modifier.width(34.dp).padding(start=6.dp))
                }
            }
        }
    }
}
