package app.regalia.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import app.regalia.R
import app.regalia.domain.*
import app.regalia.playback.Now

internal sealed interface Overlay {
    data class Menu(val song: Track, val mix: String? = null, val index: Int = -1) : Overlay
    data class Choose(val song: Track) : Overlay
    data class Versions(val song: Track) : Overlay
    data class Edit(val mix: Mix? = null, val song: Track? = null) : Overlay
    data class Delete(val mix: Mix) : Overlay
    data class Remove(val song: Track) : Overlay
    data object Import : Overlay
    data object Lyrics : Overlay
    data object Queue : Overlay
    data object Timer : Overlay
    data object Eq : Overlay
    data object YoutubeLogin : Overlay
}

internal class Actions(val go: (String) -> Unit, val back: () -> Unit, val expand: (Boolean) -> Unit,
                       val overlay: (Overlay?) -> Unit, val download: (List<Track>) -> Unit)

internal val LocalBottom = compositionLocalOf { 0.dp }
@Composable fun Regalia(model: MusicViewModel) {
    val context = LocalContext.current
    val nav = rememberNavController()
    var full by rememberSaveable { mutableStateOf(false) }
    var layer by remember { mutableStateOf<Overlay?>(null) }
    val screen by nav.currentBackStackEntryAsState()
    LaunchedEffect(screen) {
        val entry = screen ?: return@LaunchedEffect
        if (entry.destination.route != "remote") model.cancelRemoteLoad()
    }
    val now by model.player.now.collectAsStateWithLifecycle()
    val messages = remember { SnackbarHostState() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var asked by rememberSaveable { mutableStateOf(false) }
    val actions = remember(nav,context) {
        Actions(go={ route ->
            if (route in listOf("home","search","library")) {
                nav.navigate(route) {
                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            } else nav.navigate(route) { launchSingleTop = true }
        },back={ nav.popBackStack() },expand={ full=it },overlay={ layer=it },download={
            if (!asked && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                asked = true
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            model.download(it)
        })
    }
    val latestNow by rememberUpdatedState(now)
    LaunchedEffect(model) {
        model.messages.collect { res ->
            messages.currentSnackbarData?.dismiss()
            val song=latestNow.track
            val ytLogin=res==R.string.yt_bot_error || res==R.string.yt_age_error
            val choose=res==R.string.alternate_error && song!=null
            val actionLabel=when {
                ytLogin -> context.getString(R.string.yt_sign_in)
                choose -> context.getString(R.string.choose_version)
                else -> null
            }
            val result=messages.showSnackbar(context.getString(res),
                actionLabel=actionLabel,
                duration=if(choose || ytLogin) SnackbarDuration.Long else SnackbarDuration.Short)
            if(result==SnackbarResult.ActionPerformed) {
                if(ytLogin) layer=Overlay.YoutubeLogin
                else if(song!=null && latestNow.track?.id==song.id) layer=Overlay.Versions(song)
            }
        }
    }
    LaunchedEffect(now.track) {
        if (now.track == null) {
            full = false
            if (layer in listOf(Overlay.Queue,Overlay.Timer,Overlay.Lyrics)) layer = null
        }
    }
    val stored by model.look.collectAsStateWithLifecycle()
    ThemeProvider(stored) {
        val view=androidx.compose.ui.platform.LocalView.current
        val light=Ink.luminance()>.5f
        SideEffect {
            (context as? android.app.Activity)?.window?.let { window ->
                val controller=androidx.core.view.WindowCompat.getInsetsController(window,view)
                controller.isAppearanceLightStatusBars=light
                controller.isAppearanceLightNavigationBars=light
            }
        }
        CompositionLocalProvider(LocalVM provides model, LocalActions provides actions) {
            BoxWithConstraints(Modifier.fillMaxSize().background(Ink)) {
                ArtBackground(now.track,false)
                val route = screen?.destination?.route ?: "home"
                val keyboard=route=="search" && WindowInsets.ime.getBottom(LocalDensity.current)>0
                val editing = route=="appearance"
                if (!full && !editing && (route=="search" || stored.mode=="wave"))
                    EdgeLighting(route=="search" || route=="library")
                val mainPage=route in listOf("home","search","library")
                val rail=mainPage && stored.mode=="wave" && maxWidth>=980.dp
                val dock=mainPage && !rail
                val inset=if (rail) 177.dp else 0.dp
                val bottom = if(keyboard) 0.dp else (if(dock) 80.dp else 12.dp) + (if(now.track!=null && !editing) 81.dp else 0.dp)
                CompositionLocalProvider(LocalBottom provides bottom,LocalRail provides rail,LocalCoverObscured provides full) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).imePadding()) {
                        if (rail) DesktopRail(route,Modifier.width(inset).fillMaxHeight())
                        NavHost(nav,"home",Modifier.fillMaxSize().padding(start=inset),enterTransition={
                                if(stored.motion) fadeIn(tween(235,45)) + slideInHorizontally(tween(290)) { it/17 } else EnterTransition.None
                            }, exitTransition={ if(stored.motion) fadeOut(tween(140)) else ExitTransition.None },
                            popEnterTransition={ if(stored.motion) fadeIn(tween(210)) + slideInHorizontally(tween(235)) { -it/23 } else EnterTransition.None },
                            popExitTransition={ if(stored.motion) fadeOut(tween(150)) + slideOutHorizontally(tween(200)) { it/15 } else ExitTransition.None }) {
                            composable("home") { Home() }
                            composable("appearance") { Box(Modifier.statusBarsPadding()) { AppearanceScreen() } }
                            composable("search") { Box(Modifier.statusBarsPadding()) { Search() } }
                            composable("library") { Box(Modifier.statusBarsPadding()) { LibraryScreen() } }
                            composable("settings") { Box(Modifier.statusBarsPadding()) { SettingsScreen() } }
                            composable("remote") { Box(Modifier.statusBarsPadding()) { Detail("remote") } }
                            composable("mood/{id}") { MoodDetail(it.arguments?.getString("id").orEmpty()) }
                            composable("list/{key}") {
                                Box(Modifier.statusBarsPadding()) { Detail(it.arguments?.getString("key").orEmpty()) }
                            }
                        }
                        if (!editing && !keyboard && (dock || now.track != null)) {
                            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start=inset)
                                .background(Brush.verticalGradient(0f to Color.Transparent,.32f to Ink.copy(if(stored.floating) .69f else .96f),.78f to Ink))
                                .padding(horizontal=14.dp).padding(top=14.dp,bottom=10.dp),
                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(9.dp)) {
                                if (now.track != null) Mini(now)
                                if (dock) Dock(route)
                            }
                        }
                    }
                }
                AnimatedVisibility(full && now.track != null,
                    enter=if(stored.motion) slideInVertically(spring(dampingRatio=.91f,stiffness=260f)) { it } + fadeIn(tween(180)) else EnterTransition.None,
                    exit=if(stored.motion) slideOutVertically(tween(250,easing=FastOutLinearInEasing)) { it } + fadeOut(tween(215)) else ExitTransition.None) {
                    now.track?.let { song ->
                        PlayerSurface(song,now)
                    }
                }
                BackHandler(full && layer == null) { full=false }
                SnackbarHost(messages,Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                    .padding(bottom=if (full) 14.dp else if (dock) 85.dp else 12.dp).imePadding()) { msg ->
                    Box(Modifier.padding(horizontal=20.dp,vertical=10.dp).glass(22.dp,Panel.copy(.98f))
                        .padding(horizontal=19.dp,vertical=13.dp)) {
                        Column {
                            Label(msg.visuals.message,14,White,FontWeight.Medium,3)
                            msg.visuals.actionLabel?.let { label ->
                                TextButton(onClick=msg::performAction) { Label(label,14,Lilac,FontWeight.Bold) }
                            }
                        }
                    }
                }
                layer?.let { Sheets(it) }
            }
        }
    }
}

@Composable private fun Dock(route: String) {
    val nav = actions
    val style = look
    if (!style.floating) {
        Row(Modifier.fillMaxWidth().padding(top=3.dp),verticalAlignment=Alignment.CenterVertically) {
            style.nav.filter { style.visible("nav",it) }.forEach { dest ->
                val selected = route==dest
                val label = stringResource(when(dest) { "home" -> R.string.home; "search" -> R.string.search; else -> R.string.library })
                val tint = if(selected) White else Quiet
                Column(Modifier.weight(1f).heightIn(min=47.dp).semantics {
                    contentDescription=label
                    this.selected=selected
                }.clickable { if (!selected) nav.go(dest) },horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.Center) {
                    if (dest=="library") LibraryMark(tint) else Icon(if(dest=="home") LineIcons.home else LineIcons.search,
                        null,Modifier.size(26.dp),tint=tint)
                    if (style.labels) Label(label,11,tint,FontWeight.Medium,modifier=Modifier.padding(top=3.dp))
                }
            }
        }
        return
    }
    val wave=style.mode=="wave"
    val dockAccent=Lilac
    val lit=style.lightStrength()
    val casing=if(wave) Modifier.shadow(16.dp,CircleShape).background(Panel.copy(.83f),CircleShape).frost(36.dp,true)
        else Modifier.glass(36.dp,Panel.copy(.96f))
    Row(Modifier.widthIn(max=354.dp).fillMaxWidth(.94f).then(casing)
        .padding(horizontal=7.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        listOf(Triple("home",Icons.Outlined.Home,R.string.home),Triple("search",Icons.Outlined.Search,R.string.search),
            Triple("library",Icons.Outlined.LibraryMusic,R.string.library)).filter { style.visible("nav",it.first) }.sortedBy { style.nav.indexOf(it.first) }.forEach { (dest,icon,res) ->
            val selected = route == dest
            val color by animateColorAsState(if(selected) White else Quiet,label="tab")
            val bg by animateColorAsState(if(selected && wave) Lilac.copy(.13f) else if(selected) White.copy(.115f) else Color.Transparent,label="highlight")
            val label = stringResource(res)
            val tabWeight by animateFloatAsState(if(selected && style.labels) 1.72f else 1f,
                tween(if(style.motion) 265 else 0),label="dock width")
            Row(Modifier.weight(tabWeight).height(48.dp).clip(CircleShape).background(bg)
                .then(if(wave && selected) Modifier.drawBehind {
                    val p=Offset(center.x,size.height*1.12f)
                    drawRect(Brush.radialGradient(listOf(dockAccent.copy(.34f*lit),dockAccent.copy(0f)),p,size.width*.60f))
                }.border(1.dp,Brush.verticalGradient(listOf(Lilac.copy(.48f),Lilac.copy(.13f))),CircleShape) else Modifier)
                .semantics { contentDescription=label; this.selected=selected }
                .clickable { if (!selected) nav.go(dest) },
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                val iconColor=if(wave && selected) lerp(Lilac,White,.17f) else color
                if (dest=="library") LibraryMark(iconColor)
                else Icon(LineIcons.resolve(icon),null,Modifier.size(23.dp),tint=iconColor)
                androidx.compose.animation.AnimatedVisibility(selected && style.labels,
                    enter=expandHorizontally(tween(if(style.motion) 210 else 0)) + fadeIn(tween(if(style.motion) 170 else 0)),
                    exit=shrinkHorizontally(tween(if(style.motion) 160 else 0)) + fadeOut(tween(if(style.motion) 90 else 0))) {
                    Label(label,13,color,FontWeight.Bold,modifier=Modifier.padding(start=7.dp))
                }
            }
        }
    }
}

@Composable private fun LibraryMark(tint: Color) {
    Icon(LineIcons.library,null,Modifier.size(24.dp),tint=tint)
}

@Composable private fun Mini(now: Now) {
    val song = now.track ?: return
    val model = vm
    val nav = actions
    val style = look
    val trackTint = androidx.compose.ui.graphics.lerp(Panel,Lilac,if(style.mode=="spotify") .13f else .045f)
    val color = Lilac
    val edge = Edge
    val gesture=Modifier.playerDrag(song.id,mini=true)
    if (style.mode=="wave") { DesktopMini(song,now,gesture); return }
    Box(Modifier.fillMaxWidth().glass(if(style.mode=="spotify") 7.dp else radius,trackTint.copy(style.miniOpacity/100f))
        .clickable { nav.expand(true) }.then(gesture)) {
        Row(Modifier.fillMaxWidth().padding(9.dp),verticalAlignment=Alignment.CenterVertically) {
            Cover(song,Modifier.size(43.dp),radius)
            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                Label(song.title,15,weight=FontWeight.SemiBold)
                Label(song.artist,13,Quiet)
            }
            Row(Modifier.widthIn(max=170.dp).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                style.mini.filter { style.visible("mini",it) }.forEach { key -> PlayerAction(key,song,now) }
            }
        }
        val state = model.player.position.collectAsStateWithLifecycle()
        Canvas(Modifier.align(Alignment.BottomCenter).padding(horizontal=16.dp).fillMaxWidth().height(2.dp)) {
            val p = state.value
            drawRect(edge)
            drawRect(color,size=size.copy(width=size.width * (p.elapsed / p.duration.coerceAtLeast(1).toFloat()).coerceIn(0f,1f)))
        }
    }
}

@Composable internal fun PlayButton(now: Now, size: Dp) {
    val player = vm.player
    val color = if(look.mode=="spotify") White else Lilac
    val buttonTint = if(look.accent=="#FF5500" && look.mode=="wave") Color.White else color.contrast()
    Box(Modifier.size(size).clip(CircleShape).background(color)
        .pressClick { player.toggle() },contentAlignment=Alignment.Center) {
        if (now.buffering) CircularProgressIndicator(Modifier.fillMaxSize(.52f),color=buttonTint,strokeWidth=2.dp)
        else Glyph(if(now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            if(now.playing) R.string.pause else R.string.play,buttonTint,size * .61f)
    }
}
