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
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import app.regalia.R
import app.regalia.data.UpdatePhase
import app.regalia.domain.*
import app.regalia.playback.Now

internal sealed interface Overlay {
    data class Menu(val song: Track, val mix: String? = null, val index: Int = -1) : Overlay
    data class Choose(val song: Track) : Overlay
    data class Versions(val song: Track) : Overlay
    data class Edit(val mix: Mix? = null, val song: Track? = null) : Overlay
    data class Delete(val mix: Mix, val fromDetail: Boolean = false) : Overlay
    data class Remove(val song: Track) : Overlay
    data object Import : Overlay
    data object Lyrics : Overlay
    data object Queue : Overlay
    data object Timer : Overlay
    data object Eq : Overlay
    data object YoutubeLogin : Overlay
    data object SpotifyLogin : Overlay
    data object WaveDislikes : Overlay
    data class SpotifyManualMatch(val entry: UnmatchedTrack) : Overlay
    data object SmartRuleEditor : Overlay
    data object DjRequest : Overlay
}

internal class Actions(val go: (String) -> Unit, val back: () -> Unit, val expand: (Boolean) -> Unit,
                       val overlay: (Overlay?) -> Unit, val download: (List<Track>) -> Unit,
                       val openArtist: (Track, Track?) -> Unit = { _, _ -> })

internal val LocalBottom = compositionLocalOf { 0.dp }
@Composable fun Regalia(model: MusicViewModel) {
    val context = LocalContext.current
    val nav = rememberNavController()
    var full by rememberSaveable { mutableStateOf(false) }
    var layer by remember { mutableStateOf<Overlay?>(null) }
    var activeTab by rememberSaveable { mutableStateOf("home") }
    // Restore the composed tabs together with the selection, including their scroll and filter state.
    var visitedTabs by rememberSaveable { mutableStateOf(listOf("home")) }
    val screen by nav.currentBackStackEntryAsState()
    LaunchedEffect(screen) {
        val entry = screen ?: return@LaunchedEffect
        if (entry.destination.route == "remote") model.resumeRemoteLoad() else model.cancelRemoteLoad()
    }
    val now by model.player.now.collectAsStateWithLifecycle()
    val updateState by model.updateState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context, model) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> model.player.uiActive.value = true
                Lifecycle.Event.ON_RESUME -> {
                    model.player.uiActive.value = true
                    model.resumePendingInstallIfPermitted(context)
                }
                Lifecycle.Event.ON_STOP -> model.player.uiActive.value = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            model.player.uiActive.value = false
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    val messages = remember { SnackbarHostState() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var asked by rememberSaveable { mutableStateOf(false) }
    val actions = remember(nav,context) {
        Actions(go={ route ->
            if (route in listOf("home","search","library")) {
                activeTab = route
                if (route !in visitedTabs) visitedTabs = visitedTabs + route
                if (nav.currentDestination?.route != "tabs") {
                    nav.popBackStack("tabs", inclusive = false)
                }
            } else nav.navigate(route) { launchSingleTop = true }
        },back={ if (nav.previousBackStackEntry != null) nav.popBackStack() },expand={ full=it },overlay={ layer=it },download={
            if (!asked && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                asked = true
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            model.download(it)
        },openArtist={ song, focusTrack ->
            layer = null
            full = false
            val onRemote = nav.currentDestination?.route == "remote"
            model.openTrackArtist(song, focusTrack = focusTrack, push = onRemote)
            nav.navigate("remote") { launchSingleTop = true }
        })
    }
    val latestNow by rememberUpdatedState(now)
    val latestFull by rememberUpdatedState(full)
    LaunchedEffect(model) {
        model.messages.collect { res ->
            if (latestFull && (res == R.string.alternate_error || res == R.string.play_error ||
                    res == R.string.yt_bot_error || res == R.string.yt_age_error)
            ) {
                return@collect
            }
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
    LaunchedEffect(model) {
        model.navCommands.collect { cmd ->
            layer = null
            when (cmd) {
                MusicViewModel.NavCommand.ExpandPlayer -> full = true
                MusicViewModel.NavCommand.OpenRemote -> {
                    full = false
                    nav.navigate("remote") { launchSingleTop = true }
                }
                MusicViewModel.NavCommand.OpenSpotifyImport -> {
                    full = false
                    nav.navigate("spotify_import") { launchSingleTop = true }
                }
                MusicViewModel.NavCommand.OpenWave -> {
                    full = false
                    nav.navigate("wave") { launchSingleTop = true }
                }
                MusicViewModel.NavCommand.OpenDj -> {
                    full = false
                    nav.navigate("dj") { launchSingleTop = true }
                }
                MusicViewModel.NavCommand.OpenStats -> {
                    full = false
                    nav.navigate("stats") { launchSingleTop = true }
                }
                MusicViewModel.NavCommand.OpenWidgets -> {
                    full = false
                    nav.navigate("widgets") { launchSingleTop = true }
                }
            }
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
                ArtBackground(now.track, false, playing = now.playing && !full)
                val navRoute = screen?.destination?.route ?: "tabs"
                val route = if (navRoute == "tabs") activeTab else navRoute
                val keyboard=route=="search" && WindowInsets.ime.getBottom(LocalDensity.current)>0
                val editing = route=="appearance" || route=="wave" || route=="dj"
                if (!full && !editing && stored.mode != "bento" && (route=="search" || stored.mode=="wave"))
                    EdgeLighting(route=="search" || route=="library")
                val mainPage=navRoute=="tabs"
                val rail=mainPage && stored.mode=="wave" && maxWidth>=980.dp
                val dock=mainPage && !rail
                val inset=if (rail) 177.dp else 0.dp
                val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val bottom = if(keyboard) 0.dp else navBarBottom + (if(dock) 80.dp else 12.dp) + (if(now.track!=null && !editing) 81.dp else 0.dp)
                val fluid = EmphasizedEasing
                val pushBg = Ink.copy(if (stored.walls.isEmpty()) 0.94f else 0.72f)
                CompositionLocalProvider(LocalBottom provides bottom,LocalRail provides rail,LocalCoverObscured provides full) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()) {
                        if (rail) DesktopRail(route,Modifier.width(inset).fillMaxHeight())
                        NavHost(nav,"tabs",Modifier.fillMaxSize().padding(start=inset),
                            enterTransition={
                                if(!stored.motion) EnterTransition.None
                                else if(targetState.destination.route == "wave" || targetState.destination.route == "dj")
                                    slideInVertically(tween(380, easing = fluid)) { it } + fadeIn(tween(240))
                                else
                                    slideInHorizontally(tween(360, easing = fluid)) { it } + fadeIn(tween(200))
                            },
                            exitTransition={
                                if(!stored.motion) ExitTransition.None
                                else if(targetState.destination.route == "wave" || targetState.destination.route == "dj")
                                    scaleOut(tween(380, easing = fluid), 0.94f) + fadeOut(tween(320))
                                else
                                    slideOutHorizontally(tween(360, easing = fluid)) { -it / 4 } + fadeOut(tween(320))
                            },
                            popEnterTransition={
                                if(!stored.motion) EnterTransition.None
                                else if(initialState.destination.route == "wave" || initialState.destination.route == "dj")
                                    scaleIn(tween(360, easing = fluid), 0.94f) + fadeIn(tween(300))
                                else
                                    slideInHorizontally(tween(340, easing = fluid)) { -it / 4 } + fadeIn(tween(280))
                            },
                            popExitTransition={
                                if(!stored.motion) ExitTransition.None
                                else if(initialState.destination.route == "wave" || initialState.destination.route == "dj")
                                    slideOutVertically(tween(340, easing = fluid)) { it } + fadeOut(tween(260))
                                else
                                    slideOutHorizontally(tween(340, easing = fluid)) { it } + fadeOut(tween(220))
                            }) {
                            composable("tabs") {
                                BackHandler(enabled = activeTab != "home") { activeTab = "home" }
                                Box(Modifier.fillMaxSize()) {
                                    visitedTabs.forEach { tab ->
                                        key(tab) {
                                            val selected = tab == activeTab
                                            val tabAlpha by animateFloatAsState(
                                                targetValue = if (selected) 1f else 0f,
                                                animationSpec = if (stored.motion) tween(230, easing = FastOutSlowInEasing) else snap(),
                                                label = "tabAlpha-$tab"
                                            )
                                            CompositionLocalProvider(LocalCoverObscured provides (full || !selected || navRoute != "tabs")) {
                                                Box(
                                                    Modifier.fillMaxSize()
                                                        .zIndex(if (selected) 1f else 0f)
                                                        .graphicsLayer { alpha = tabAlpha }
                                                        .then(if (!selected) Modifier.clearAndSetSemantics {} else Modifier)
                                                ) {
                                                    when (tab) {
                                                        "home" -> Home()
                                                        "search" -> Box(Modifier.statusBarsPadding()) { Search() }
                                                        "library" -> Box(Modifier.statusBarsPadding()) { LibraryScreen() }
                                                    }
                                                    if (!selected) {
                                                        Box(
                                                            Modifier.matchParentSize()
                                                                .clickable(
                                                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                                                    indication = null
                                                                ) {}
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            composable("wave") { MyWaveScreen() }
                            composable("dj") { DjScreen() }
                            composable("appearance") { Box(Modifier.fillMaxSize().background(pushBg).statusBarsPadding()) { AppearanceScreen() } }
                            composable("widgets") { Box(Modifier.fillMaxSize().background(pushBg).statusBarsPadding()) { WidgetStudioScreen() } }
                            composable("settings") { Box(Modifier.fillMaxSize().background(pushBg).statusBarsPadding()) { SettingsScreen() } }
                            composable("stats") { Box(Modifier.fillMaxSize().background(pushBg).statusBarsPadding()) { StatsScreen() } }
                            composable("spotify_import") { Box(Modifier.fillMaxSize().background(pushBg).statusBarsPadding()) { SpotifyImportScreen() } }
                            composable("remote") { Box(Modifier.fillMaxSize().background(pushBg)) { Detail("remote") } }
                            composable("mood/{id}") { Box(Modifier.fillMaxSize().background(pushBg)) { MoodDetail(it.arguments?.getString("id").orEmpty()) } }
                            composable("list/{key}") { Box(Modifier.fillMaxSize().background(pushBg)) { Detail(it.arguments?.getString("key").orEmpty()) } }
                        }
                        if (!editing && !keyboard && (dock || now.track != null)) {
                            val tactileBottom = stored.isTactileBento
                            val bottomVeil = if (tactileBottom) {
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.34f to Ink.copy(0.92f),
                                    0.78f to Ink.copy(0.98f),
                                    1f to Ink
                                )
                            } else {
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    .40f to Ink.copy(if (stored.floating) .74f else .96f),
                                    .85f to Ink
                                )
                            }
                            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start=inset)
                                .background(bottomVeil)
                                .navigationBarsPadding()
                                .padding(horizontal=14.dp).padding(top=if(tactileBottom) 26.dp else 18.dp,bottom=10.dp),
                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(9.dp)) {
                                AnimatedVisibility(
                                    visible = now.track != null,
                                    enter = if (stored.motion) slideInVertically(smoothSpring()) { it / 2 } + fadeIn(tween(220)) else EnterTransition.None,
                                    exit = if (stored.motion) slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(150)) else ExitTransition.None
                                ) {
                                    now.track?.let { Mini(now) }
                                }
                                if (dock) Dock(route)
                            }
                        }
                    }
                }
                AnimatedVisibility(full && now.track != null,
                    enter=if(stored.motion) slideInVertically(tween(380, easing = EmphasizedEasing)) { it } + fadeIn(tween(220)) else EnterTransition.None,
                    exit=if(stored.motion) slideOutVertically(tween(320, easing = EmphasizedEasing)) { it } + fadeOut(tween(220)) else ExitTransition.None) {
                    now.track?.let { song ->
                        PlayerSurface(song,now)
                    }
                }
                AnimatedVisibility(
                    visible = layer == Overlay.Lyrics && now.track != null,
                    enter = if (stored.motion) slideInVertically(tween(360, easing = EmphasizedEasing)) { it } + fadeIn(tween(220)) else EnterTransition.None,
                    exit = if (stored.motion) slideOutVertically(tween(300, easing = EmphasizedEasing)) { it } + fadeOut(tween(200)) else ExitTransition.None
                ) {
                    FullscreenLyricsOverlay(onClose = { layer = null })
                }
                BackHandler(full && layer == null) { full=false }
                SnackbarHost(messages,Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                    .padding(bottom=if (full || layer == Overlay.Lyrics) 14.dp else if (dock) 85.dp else 12.dp).imePadding()) { msg ->
                    val bentoToast = stored.mode == "bento"
                    val toastMod = if (bentoToast) Modifier.padding(horizontal=20.dp,vertical=10.dp).bentoSurface(18.dp,elevation=8.dp,fill=Panel)
                        else Modifier.padding(horizontal=20.dp,vertical=10.dp).glass(22.dp,Panel.copy(.98f))
                    Box(toastMod.padding(horizontal=19.dp,vertical=13.dp)) {
                        Column {
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                if (bentoToast) Box(Modifier.size(7.dp).clip(CircleShape).background(Lilac))
                                Label(msg.visuals.message,14,White,FontWeight.Medium,3)
                            }
                            msg.visuals.actionLabel?.let { label ->
                                TextButton(onClick=msg::performAction) { Label(label,14,Lilac,FontWeight.Bold) }
                            }
                        }
                    }
                }
                layer?.takeIf { it != Overlay.Lyrics }?.let { Sheets(it) }
                val readyRelease = updateState.release
                if (updateState.phase == UpdatePhase.READY && readyRelease != null &&
                    updateState.dismissedTag != readyRelease.tag
                ) {
                    GlassDialog(
                        title = stringResource(R.string.update_ready_title, readyRelease.version),
                        onDismiss = { model.dismissUpdatePrompt() },
                        confirmLabel = stringResource(R.string.update_install),
                        onConfirm = { model.installUpdate(context) },
                        dismissLabel = stringResource(R.string.update_later)
                    ) {
                        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                            Label(
                                readyRelease.notes.ifBlank { stringResource(R.string.update_ready_body) },
                                13,
                                Quiet,
                                lines = 40
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Dock(route: String) {
    val nav = actions
    val style = look
    val model = vm
    val waveRunning by model.waveActive.collectAsStateWithLifecycle()
    val orderedDests = remember(style.nav, style.hidden) {
        val visible = style.nav.filter { style.visible("nav", it) }.toMutableList()
        val homeIdx = visible.indexOf("home")
        if (homeIdx >= 0) visible.add(homeIdx + 1, "wave") else visible.add(0, "wave")
        visible.toList()
    }
    if (!style.floating) {
        Row(Modifier.fillMaxWidth().padding(top=3.dp),verticalAlignment=Alignment.CenterVertically) {
            orderedDests.forEach { dest ->
                val selected = route==dest
                val isWave = dest == "wave"
                val label = stringResource(when(dest) {
                    "home" -> R.string.home
                    "wave" -> R.string.my_wave
                    "search" -> R.string.search
                    else -> R.string.library
                })
                val tint = when {
                    selected -> White
                    isWave && waveRunning -> Lilac
                    else -> Quiet
                }
                val iconScale by animateFloatAsState(
                    if (selected) 1.08f else 1f,
                    if (style.motion) bouncySpring() else snap(),
                    label = "classicDockScale"
                )
                Column(Modifier.weight(1f).heightIn(min=47.dp).semantics {
                    contentDescription=label
                    this.selected=selected
                }.pressClick(.92f) { if (!selected) nav.go(dest) },horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.Center) {
                    Box(Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale }) {
                        when (dest) {
                            "library" -> LibraryMark(tint)
                            "wave" -> Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(25.dp), tint = tint)
                            else -> Icon(if(dest=="home") LineIcons.home else LineIcons.search,
                                null,Modifier.size(26.dp),tint=tint)
                        }
                    }
                    if (style.labels) Label(
                        if (isWave) stringResource(R.string.my_wave) else label,
                        10,
                        tint,
                        FontWeight.Medium,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            }
        }
        return
    }
    val wave=style.mode=="wave"
    val bento=style.mode=="bento"
    val tactile=style.isTactileBento
    val light=Ink.luminance()>.5f
    val dockAccent=Lilac
    val lit=style.lightStrength()
    val pulseInf = rememberInfiniteTransition(label = "dockWavePulse")
    val wavePulse = if (waveRunning && style.motion) {
        pulseInf.animateFloat(0.62f, 1f, infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "wp")
    } else remember { mutableFloatStateOf(1f) }
    val casing=when {
        tactile -> Modifier.bentoSurface(36.dp,elevation=12.dp,fill=Panel.copy(if (light) 0.92f else 0.90f))
        bento -> Modifier.bentoSurface(36.dp,elevation=10.dp,fill=Panel.copy(.95f))
        wave -> Modifier.shadow(16.dp,CircleShape).background(Panel.copy(.83f),CircleShape).frost(36.dp,true)
        else -> Modifier.glass(36.dp,Panel.copy(.96f))
    }
    Row(Modifier.widthIn(max=372.dp).fillMaxWidth(.95f).then(casing)
        .padding(horizontal=7.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        orderedDests.forEach { dest ->
            val icon = when (dest) {
                "home" -> Icons.Outlined.Home
                "wave" -> Icons.Rounded.AutoAwesome
                "search" -> Icons.Outlined.Search
                else -> Icons.Outlined.LibraryMusic
            }
            val res = when (dest) {
                "home" -> R.string.home
                "wave" -> R.string.my_wave
                "search" -> R.string.search
                else -> R.string.library
            }
            val isWave = dest == "wave"
            val selected = route == dest
            val color by animateColorAsState(
                when {
                    selected && bento -> Lilac
                    selected -> White
                    isWave && waveRunning -> Lilac.copy(wavePulse.value)
                    else -> Quiet
                },
                tween(if (style.motion) 200 else 0),
                label="tab"
            )
            val bg by animateColorAsState(
                when {
                    selected && bento -> Lilac.copy(if (light) .12f else .20f)
                    selected && wave -> Lilac.copy(.14f)
                    selected -> White.copy(.115f)
                    isWave && waveRunning -> Lilac.copy(.09f * wavePulse.value)
                    else -> Color.Transparent
                },
                tween(if (style.motion) 220 else 0),
                label="highlight"
            )
            val label = stringResource(res)
            val tabWeight by animateFloatAsState(
                if (selected && style.labels) 1.72f else 1f,
                if (style.motion) { if (bento) bentoSpring() else snappySpring() } else snap(),
                label="dock width"
            )
            val iconScale by animateFloatAsState(
                if (selected) 1.1f else 1f,
                if (style.motion) { if (bento) bentoSpring() else bouncySpring() } else snap(),
                label="dockIconScale"
            )
            Row(Modifier.weight(tabWeight).height(48.dp).clip(CircleShape).background(bg)
                .then(when {
                    bento && selected -> Modifier.border(1.dp,Lilac.copy(.35f),CircleShape)
                    wave && selected -> Modifier.drawBehind {
                        val p=Offset(center.x,size.height*1.12f)
                        drawRect(Brush.radialGradient(listOf(dockAccent.copy(.34f*lit),dockAccent.copy(0f)),p,size.width*.60f))
                    }.border(1.dp,Brush.verticalGradient(listOf(Lilac.copy(.48f),Lilac.copy(.13f))),CircleShape)
                    else -> Modifier
                })
                .semantics { contentDescription=label; this.selected=selected }
                .pressClick(.93f) { if (!selected) nav.go(dest) },
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                val iconColor = when {
                    bento && selected -> Lilac
                    wave && selected -> lerp(Lilac, White, .17f)
                    isWave && waveRunning -> Lilac.copy(wavePulse.value)
                    else -> color
                }
                Box(Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale }) {
                    when (dest) {
                        "library" -> LibraryMark(iconColor)
                        "wave" -> Icon(icon, null, Modifier.size(23.dp), tint = iconColor)
                        else -> Icon(LineIcons.resolve(icon), null, Modifier.size(23.dp), tint = iconColor)
                    }
                    if (tactile && isWave && waveRunning && !selected) {
                        BentoLedDot(
                            color = Lilac,
                            pulsing = true,
                            modifier = Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-4).dp)
                        )
                    }
                }
                androidx.compose.animation.AnimatedVisibility(selected && style.labels,
                    enter=expandHorizontally(if(style.motion) { if (bento) bentoSpring() else snappySpring() } else snap()) + fadeIn(tween(if(style.motion) 180 else 0)),
                    exit=shrinkHorizontally(tween(if(style.motion) 150 else 0)) + fadeOut(tween(if(style.motion) 90 else 0))) {
                    Label(label,12,color,FontWeight.Bold,modifier=Modifier.padding(start=6.dp))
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
    if (style.mode=="bento") { BentoMiniPlayer(song,now,gesture); return }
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
        .pressClick(.86f) { player.toggle() },contentAlignment=Alignment.Center) {
        if (now.buffering) CircularProgressIndicator(Modifier.fillMaxSize(.52f),color=buttonTint,strokeWidth=2.dp)
        else AnimatedContent(
            targetState = now.playing,
            transitionSpec = {
                (scaleIn(bouncySpring(), 0.65f) + fadeIn(tween(120)))
                    .togetherWith(scaleOut(tween(100), 0.7f) + fadeOut(tween(90)))
            },
            label = "playIcon"
        ) { playing ->
            Glyph(if(playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if(playing) R.string.pause else R.string.play,buttonTint,size * .61f)
        }
    }
}
