package app.regalia.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.data.SPOTIFY_DESKTOP_UA
import app.regalia.data.SPOTIFY_MOBILE_UA
import app.regalia.data.SpotifyWebSession
import app.regalia.data.extractSpotifySessionFromHeaders
import app.regalia.data.hasSpotifyAuthCookies
import app.regalia.data.isSpotifyApiHost
import app.regalia.data.logSpotify
import app.regalia.data.spotifyAuthHookJs
import app.regalia.domain.ImportPhase
import app.regalia.domain.ImportPriority
import app.regalia.domain.ImportTarget
import app.regalia.domain.Source
import app.regalia.domain.SpotifyImportState
import app.regalia.domain.Track
import app.regalia.domain.UnmatchedTrack
import app.regalia.domain.cleanSpotifyTitle
import app.regalia.domain.clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Composable internal fun SpotifyStatusBanner(
    state: SpotifyImportState,
    onOpen: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).frost(16.dp, selected = state.active)
            .clickable(onClick = onOpen)
            .padding(start = 13.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (state.active) {
            CircularProgressIndicator(Modifier.size(20.dp), color = Lilac, strokeWidth = 2.dp)
        } else {
            Icon(
                if (state.phase == ImportPhase.DONE && state.unmatched.isEmpty()) Icons.Rounded.CheckCircle else Icons.Rounded.LibraryAdd,
                null,
                Modifier.size(20.dp),
                tint = Lilac
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
            val title = when (state.phase) {
                ImportPhase.FETCHING -> stringResource(R.string.spotify_fetching)
                ImportPhase.MATCHING -> stringResource(R.string.spotify_matching, state.processed, state.total)
                ImportPhase.DONE -> stringResource(R.string.spotify_import_banner_done, state.matched)
                ImportPhase.CANCELLED -> stringResource(R.string.spotify_cancelled)
                else -> stringResource(R.string.spotify_import_title)
            }
            Label(title, 13, White, FontWeight.SemiBold)
            val subtitle = when {
                state.active && state.currentLabel.isNotBlank() -> state.currentLabel
                state.unmatched.isNotEmpty() -> stringResource(R.string.spotify_stat_unmatched, state.unmatched.size)
                else -> ""
            }
            if (subtitle.isNotBlank()) {
                Label(subtitle, 11, Quiet, modifier = Modifier.padding(top = 2.dp))
            }
            if (state.phase == ImportPhase.MATCHING && state.total > 0) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (state.processed.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                    color = Lilac,
                    trackColor = White.copy(.12f)
                )
            }
        }
        if (state.active) {
            Action(Icons.Rounded.StopCircle, R.string.stop, Pink, size = 22.dp, click = onStop)
        } else {
            Action(Icons.Rounded.Close, R.string.close, Quiet, size = 19.dp, click = onDismiss)
        }
    }
}

@Composable internal fun SpotifyImportScreen() {
    val model = vm
    val nav = actions
    val context = LocalContext.current
    val state by model.spotifyState.collectAsStateWithLifecycle()
    val signedIn by model.spotifySignedIn.collectAsStateWithLifecycle()
    val profileName by model.spotifyProfile.collectAsStateWithLifecycle()
    val overview by model.spotifyOverview.collectAsStateWithLifecycle()

    val selected = remember { mutableStateMapOf<String, Boolean>() }
    var priority by remember { mutableStateOf(ImportPriority.YT_FIRST) }
    var pendingTargets by remember { mutableStateOf<List<ImportTarget>?>(null) }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingTargets?.let { targets ->
            pendingTargets = null
            model.startSpotifyImport(targets, priority)
        }
    }

    fun launchImport(targets: List<ImportTarget>) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingTargets = targets
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            model.startSpotifyImport(targets, priority)
        }
    }

    LaunchedEffect(signedIn, state.phase) {
        if (signedIn && state.phase == ImportPhase.IDLE) {
            model.loadSpotifyOverview()
        }
    }

    val likesLabel = stringResource(R.string.likes)

    Column(Modifier.fillMaxSize()) {
        TitleBar(stringResource(R.string.spotify_import_title), back = true) {
            if (signedIn && state.phase == ImportPhase.IDLE) {
                DeckButton(Icons.Rounded.Refresh, R.string.retry, size = 38.dp, shape = 13.dp) {
                    model.loadSpotifyOverview(force = true)
                }
                Spacer(Modifier.width(6.dp))
            }
            if (signedIn && !state.active) {
                DeckButton(Icons.AutoMirrored.Rounded.Logout, R.string.spotify_sign_out, size = 38.dp, shape = 13.dp) {
                    selected.clear()
                    model.signOutSpotify()
                }
            }
        }

        when {
            state.active -> SpotifyProgressView(state = state, onStop = { model.stopSpotifyImport() })
            state.phase in listOf(ImportPhase.DONE, ImportPhase.CANCELLED, ImportPhase.ERROR) -> {
                SpotifyReportView(
                    state = state,
                    onRetry = { model.retrySpotifyUnmatched() },
                    onNewImport = { model.dismissSpotifyReport() },
                    onSignIn = { nav.overlay(Overlay.SpotifyLogin) },
                    onFindManual = { entry -> nav.overlay(Overlay.SpotifyManualMatch(entry)) }
                )
            }
            !signedIn -> {
                Column(
                    Modifier.fillMaxSize().padding(bottom = LocalBottom.current + 24.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Notice(Icons.Rounded.LibraryMusic, R.string.spotify_sign_in_info)
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Pill(stringResource(R.string.spotify_sign_in), true, Icons.AutoMirrored.Rounded.Login) {
                            nav.overlay(Overlay.SpotifyLogin)
                        }
                    }
                }
            }
            overview.loading && overview.items.isEmpty() -> Loading()
            overview.error != null && overview.items.isEmpty() -> {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    Notice(Icons.Rounded.CloudOff, overview.error!!) {
                        if (overview.authExpired) nav.overlay(Overlay.SpotifyLogin)
                        else model.loadSpotifyOverview(force = true)
                    }
                    if (overview.authExpired) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Pill(stringResource(R.string.spotify_sign_in), true, Icons.AutoMirrored.Rounded.Login) {
                                nav.overlay(Overlay.SpotifyLogin)
                            }
                        }
                    }
                }
            }
            else -> {
                val items = overview.items
                val selectedItems = items.filter { selected[it.id] == true }
                val allSelected = items.isNotEmpty() && selectedItems.size == items.size
                Column(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = 16.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item("header") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                val connectedName = overview.profile?.displayName?.ifBlank { profileName } ?: profileName
                                Row(
                                    Modifier.fillMaxWidth().frost(16.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), tint = Lilac)
                                    Label(
                                        connectedName.ifBlank { stringResource(R.string.spotify_signed_in) },
                                        14,
                                        White,
                                        FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f).padding(start = 10.dp)
                                    )
                                    if (overview.loading) {
                                        CircularProgressIndicator(Modifier.size(16.dp), color = Lilac, strokeWidth = 2.dp)
                                    }
                                }
                                Label(stringResource(R.string.spotify_priority), 12, Quiet, FontWeight.SemiBold)
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(
                                        ImportPriority.YT_FIRST to R.string.spotify_yt_first,
                                        ImportPriority.SC_FIRST to R.string.spotify_sc_first,
                                        ImportPriority.YT_ONLY to R.string.spotify_yt_only,
                                        ImportPriority.SC_ONLY to R.string.spotify_sc_only
                                    ).forEach { (opt, labelRes) ->
                                        Pill(stringResource(labelRes), priority == opt) { priority = opt }
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Label(stringResource(R.string.playlists), 16, White, FontWeight.Bold)
                                    TextButton(onClick = {
                                        val next = !allSelected
                                        items.forEach { selected[it.id] = next }
                                    }) {
                                        Label(
                                            stringResource(if (allSelected) R.string.spotify_clear_selection else R.string.spotify_select_all),
                                            13,
                                            Lilac,
                                            FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        if (items.isEmpty()) {
                            item("empty") {
                                Notice(Icons.AutoMirrored.Rounded.QueueMusic, R.string.spotify_no_playlists)
                            }
                        }

                        items(items, key = { it.id }) { item ->
                            val checked = selected[item.id] == true
                            val title = if (item.isLiked) likesLabel else item.name
                            val sub = buildString {
                                if (!item.isLiked && item.owner.isNotBlank()) {
                                    append(item.owner)
                                    if (item.trackCount >= 0) append(" · ")
                                }
                                if (item.trackCount >= 0) {
                                    append(stringResource(R.string.count, item.trackCount))
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth()
                                    .frost(15.dp, selected = checked)
                                    .clickable { selected[item.id] = !checked }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (item.isLiked) {
                                    CollectionBadge(1, Modifier.size(46.dp), 12.dp)
                                } else {
                                    Cover(item.art, Modifier.size(46.dp), thumbRadius.coerceAtMost(10.dp), key = item.id)
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Label(title, 15, White, FontWeight.SemiBold)
                                    Label(sub, 12, Quiet, modifier = Modifier.padding(top = 2.dp))
                                }
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { selected[item.id] = it },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = Lilac,
                                        uncheckedColor = Quiet,
                                        checkmarkColor = Lilac.contrast()
                                    )
                                )
                            }
                        }
                    }

                    Box(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 8.dp, bottom = LocalBottom.current + 14.dp)
                    ) {
                        Pill(
                            text = stringResource(R.string.spotify_import_count, selectedItems.size),
                            selected = selectedItems.isNotEmpty(),
                            icon = Icons.Rounded.Download,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            if (selectedItems.isNotEmpty()) {
                                val targets = selectedItems.map {
                                    ImportTarget(
                                        id = it.id,
                                        name = if (it.isLiked) likesLabel else it.name,
                                        isLiked = it.isLiked
                                    )
                                }
                                launchImport(targets)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SpotifyProgressView(state: SpotifyImportState, onStop: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = LocalBottom.current + 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(Modifier.fillMaxWidth().frost(20.dp).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val heading = when (state.phase) {
                ImportPhase.FETCHING -> stringResource(R.string.spotify_fetching)
                else -> stringResource(R.string.spotify_matching, state.processed, state.total)
            }
            Label(heading, 18, White, FontWeight.Bold, lines = 2)
            if (state.phase == ImportPhase.MATCHING && state.total > 0) {
                LinearProgressIndicator(
                    progress = { (state.processed.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = Lilac,
                    trackColor = White.copy(.14f)
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = Lilac,
                    trackColor = White.copy(.14f)
                )
            }
            if (state.currentLabel.isNotBlank()) {
                Label(state.currentLabel, 13, Quiet, lines = 2)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatChip(stringResource(R.string.spotify_stat_matched, state.matched), Modifier.weight(1f))
                StatChip(stringResource(R.string.spotify_stat_unmatched, state.unmatched.size), Modifier.weight(1f))
                if (state.skipped > 0) {
                    StatChip(stringResource(R.string.spotify_stat_skipped, state.skipped), Modifier.weight(1f))
                }
            }
            Label(stringResource(R.string.spotify_bg_hint), 12, Quiet, lines = 2)
            Spacer(Modifier.height(2.dp))
            Box(
                Modifier.fillMaxWidth().clip(CircleShape)
                    .background(Pink.copy(.14f))
                    .clickable(onClick = onStop)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Label(stringResource(R.string.stop), 14, Pink, FontWeight.Bold)
            }
        }
    }
}

@Composable private fun StatChip(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.frost(12.dp).padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Label(text, 12, White, FontWeight.SemiBold, lines = 1)
    }
}

@Composable private fun SpotifyReportView(
    state: SpotifyImportState,
    onRetry: () -> Unit,
    onNewImport: () -> Unit,
    onSignIn: () -> Unit,
    onFindManual: (UnmatchedTrack) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            bottom = LocalBottom.current + 20.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item("summary") {
            Column(Modifier.fillMaxWidth().frost(20.dp).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val titleRes = when (state.phase) {
                    ImportPhase.DONE -> R.string.spotify_done
                    ImportPhase.CANCELLED -> R.string.spotify_cancelled
                    else -> if (state.authExpired) R.string.spotify_auth_expired else R.string.spotify_error
                }
                Label(stringResource(titleRes), 19, White, FontWeight.Bold, lines = 2)
                if (state.phase == ImportPhase.ERROR && state.errorDetail.isNotBlank() && !state.authExpired) {
                    Label(state.errorDetail, 12, Quiet, lines = 3)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatChip(stringResource(R.string.spotify_stat_matched, state.matched), Modifier.weight(1f))
                    StatChip(stringResource(R.string.spotify_stat_unmatched, state.unmatched.size), Modifier.weight(1f))
                }
                if (state.skipped > 0 || state.cached > 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.skipped > 0) StatChip(stringResource(R.string.spotify_stat_skipped, state.skipped), Modifier.weight(1f))
                        if (state.cached > 0) StatChip(stringResource(R.string.spotify_stat_cached, state.cached), Modifier.weight(1f))
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.authExpired) {
                        Pill(stringResource(R.string.spotify_sign_in), true, Icons.AutoMirrored.Rounded.Login, onClick = onSignIn)
                    }
                    if (state.unmatched.isNotEmpty()) {
                        Pill(stringResource(R.string.spotify_retry_unmatched), !state.authExpired, Icons.Rounded.Refresh, onClick = onRetry)
                    }
                    Pill(stringResource(R.string.spotify_new_import), state.unmatched.isEmpty() && !state.authExpired, Icons.Rounded.LibraryAdd, onClick = onNewImport)
                }
            }
        }

        if (state.unmatched.isEmpty() && state.phase == ImportPhase.DONE) {
            item("all-matched") {
                Notice(Icons.Rounded.CheckCircle, R.string.spotify_all_matched)
            }
        } else if (state.unmatched.isNotEmpty()) {
            item("unmatched-header") {
                Label(
                    stringResource(R.string.spotify_unmatched_title),
                    16,
                    White,
                    FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            // A playlist may contain the same recording more than once.
            itemsIndexed(state.unmatched, key = { i, it -> "${it.targetId}:${it.item.spotifyId}:$i" }) { _, entry ->
                Row(
                    Modifier.fillMaxWidth().frost(15.dp).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Cover(entry.item.art, Modifier.size(46.dp), thumbRadius.coerceAtMost(10.dp), key = entry.item.spotifyId)
                    Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                        Label(entry.item.title, 14, White, FontWeight.SemiBold)
                        Label("${entry.item.artist} · ${entry.targetName}", 12, Quiet, modifier = Modifier.padding(top = 2.dp))
                    }
                    Pill(stringResource(R.string.spotify_find_manual), false, Icons.Rounded.Search) {
                        onFindManual(entry)
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun SpotifyLoginDialog(onDone: (SpotifyWebSession) -> Unit, onClose: () -> Unit) {
    val captured = remember { AtomicBoolean(false) }
    val desktopLoaded = remember { AtomicBoolean(false) }
    val seenClientToken = remember { AtomicReference("") }
    val seenPlatform = remember { AtomicReference("") }
    var progress by remember { mutableIntStateOf(0) }
    var connecting by remember { mutableStateOf(false) }
    val latestDone by rememberUpdatedState(onDone)

    fun completeSession(view: WebView, session: SpotifyWebSession) {
        if (captured.compareAndSet(false, true)) {
            runCatching { CookieManager.getInstance().flush() }
            logSpotify("captured token clientTok=${session.clientToken.isNotEmpty()}")
            view.post { latestDone(session) }
        }
    }

    fun maybeSwitchToOpenPlayer(view: WebView, currentUrl: String): Boolean {
        if (captured.get()) return false
        val cookie = runCatching { CookieManager.getInstance().getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
        val hasCookie = hasSpotifyAuthCookies(cookie)
        val uri = runCatching { Uri.parse(currentUrl) }.getOrNull()
        val isOpenHost = uri?.host?.equals("open.spotify.com", true) == true
        if (!hasCookie) return false
        if (!connecting) connecting = true
        if (desktopLoaded.compareAndSet(false, true)) {
            logSpotify("switching to desktop open.spotify.com")
            view.settings.userAgentString = SPOTIFY_DESKTOP_UA
            view.post {
                if (!captured.get()) {
                    view.loadUrl("https://open.spotify.com/")
                }
            }
            return isOpenHost
        }
        return false
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Ink).statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Action(Icons.Rounded.Close, R.string.close) { onClose() }
                Label(
                    stringResource(R.string.spotify_sign_in),
                    19,
                    White,
                    FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(start = 8.dp)
                )
            }
            if (connecting || progress in 1..99) {
                if (connecting) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = Lilac,
                        trackColor = White.copy(.12f)
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { (progress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = Lilac,
                        trackColor = White.copy(.12f)
                    )
                }
            }
            if (connecting) {
                Row(
                    Modifier.fillMaxWidth().background(Panel).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Lilac, strokeWidth = 2.dp)
                    Label(stringResource(R.string.spotify_connecting), 13, White, FontWeight.Medium)
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            @Suppress("DEPRECATION")
                            databaseEnabled = true
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            mediaPlaybackRequiresUserGesture = false
                            javaScriptCanOpenWindowsAutomatically = true
                            setSupportMultipleWindows(true)
                        }
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onAuth(token: String, clientToken: String, platform: String, expiresAtMs: Long) {
                                if (captured.get()) return
                                val cleanToken = token.trim()
                                if (cleanToken.length < 20) return
                                if (clientToken.isNotBlank()) seenClientToken.set(clientToken.trim())
                                if (platform.isNotBlank()) seenPlatform.set(platform.trim())
                                val cookie = runCatching { cm.getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
                                if (!hasSpotifyAuthCookies(cookie)) return
                                val exp = if (expiresAtMs > 0L) expiresAtMs else System.currentTimeMillis() + 50 * 60_000L
                                logSpotify("bridge captured clientTok=${seenClientToken.get().isNotEmpty()}")
                                completeSession(
                                    this@apply,
                                    SpotifyWebSession(
                                        accessToken = cleanToken,
                                        clientToken = seenClientToken.get(),
                                        appPlatform = seenPlatform.get(),
                                        expiresAtMs = exp,
                                        cookies = cookie
                                    )
                                )
                            }
                        }, "RegaliaSpotifyBridge")
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                            }

                            // Login pages may print callback URLs or session data to the console.
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true

                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?
                            ): Boolean {
                                val targetView = view ?: return false
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                val popup = WebView(ctx).apply {
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            popupView: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val target = request?.url?.toString().orEmpty()
                                            if (target.startsWith("https://")) {
                                                targetView.loadUrl(target)
                                            }
                                            runCatching {
                                                popupView?.stopLoading()
                                                popupView?.destroy()
                                            }
                                            return true
                                        }
                                    }
                                }
                                transport.webView = popup
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val url = request?.url ?: return false
                                val scheme = url.scheme?.lowercase(Locale.ROOT).orEmpty()
                                if (scheme != "https" && scheme != "http") {
                                    logSpotify("blocked scheme=$scheme")
                                    return true
                                }
                                val targetView = view ?: return false
                                if (maybeSwitchToOpenPlayer(targetView, url.toString())) return true
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                view?.evaluateJavascript(spotifyAuthHookJs(allowAnonymous = false), null)
                                if (view != null) maybeSwitchToOpenPlayer(view, url.orEmpty())
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                view?.evaluateJavascript(spotifyAuthHookJs(allowAnonymous = false), null)
                                if (view != null) maybeSwitchToOpenPlayer(view, url.orEmpty())
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                if (view != null) maybeSwitchToOpenPlayer(view, url.orEmpty())
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    logSpotify("page err code=${error?.errorCode} host=${request.url?.host}")
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val req = request ?: return null
                                val host = req.url?.host.orEmpty()
                                if (!captured.get() && isSpotifyApiHost(host)) {
                                    val headers = req.requestHeaders.orEmpty()
                                    for ((k, v) in headers) {
                                        when (k.lowercase(Locale.ROOT)) {
                                            "client-token" -> if (v.isNotBlank()) seenClientToken.set(v.trim())
                                            "app-platform" -> if (v.isNotBlank()) seenPlatform.set(v.trim())
                                        }
                                    }
                                    val cookie = runCatching { cm.getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
                                    if (hasSpotifyAuthCookies(cookie)) {
                                        val session = extractSpotifySessionFromHeaders(
                                            headers = headers,
                                            cookies = cookie,
                                            previousClientToken = seenClientToken.get(),
                                            previousAppPlatform = seenPlatform.get()
                                        )
                                        if (session != null && view != null) {
                                            completeSession(view, session)
                                        }
                                    }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }
                        }
                        val initialCookie = runCatching { cm.getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
                        if (hasSpotifyAuthCookies(initialCookie)) {
                            desktopLoaded.set(true)
                            connecting = true
                            settings.userAgentString = SPOTIFY_DESKTOP_UA
                            logSpotify("initial load desktop open.spotify.com (existing sp_dc)")
                            loadUrl("https://open.spotify.com/")
                        } else {
                            settings.userAgentString = SPOTIFY_MOBILE_UA
                            logSpotify("initial load accounts.spotify.com/login")
                            loadUrl("https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F")
                        }
                    }
                },
                onRelease = { view ->
                    runCatching {
                        view.removeJavascriptInterface("RegaliaSpotifyBridge")
                        view.stopLoading()
                        view.destroy()
                    }
                }
            )
            }
        }
    }
}

@Composable internal fun SpotifyManualMatchSheet(entry: UnmatchedTrack) {
    val model = vm
    val nav = actions
    var query by remember(entry) { mutableStateOf("${entry.item.artist} ${cleanSpotifyTitle(entry.item.title)}".trim()) }
    var source by remember(entry) { mutableStateOf(Source.YT) }
    var results by remember(entry) { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember(entry) { mutableStateOf(false) }
    var failed by remember(entry) { mutableStateOf(false) }
    var refreshKey by remember(entry) { mutableIntStateOf(0) }

    LaunchedEffect(query, source, refreshKey) {
        val term = query.trim()
        if (term.isEmpty()) {
            results = emptyList()
            loading = false
            failed = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        delay(320L)
        try {
            val found = model.searchTracks(term, source)
            ensureActive()
            results = found
        } catch (e: Exception) {
            ensureActive()
            failed = true
            results = emptyList()
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(stringResource(R.string.spotify_manual_title), 20, White, FontWeight.Bold)
        Row(Modifier.fillMaxWidth().frost(14.dp).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(entry.item.art, Modifier.size(44.dp), thumbRadius.coerceAtMost(9.dp), key = entry.item.spotifyId)
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                Label(entry.item.title, 14, White, FontWeight.SemiBold)
                Label("${entry.item.artist} · ${entry.targetName}", 12, Quiet)
            }
            if (entry.item.durationMs > 0) {
                Text(clock(entry.item.durationMs), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Quiet)
            }
        }
        BasicTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            textStyle = TextStyle(color = White, fontFamily = uiFont, fontSize = 15.sp, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(Lilac),
            modifier = Modifier.fillMaxWidth().frost(14.dp, base = Ink.copy(.5f))
                .padding(horizontal = 14.dp, vertical = 12.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("YouTube", source == Source.YT) { source = Source.YT }
            Pill("SoundCloud", source == Source.SC) { source = Source.SC }
        }
        when {
            loading -> Loading()
            failed -> Notice(Icons.Rounded.CloudOff, R.string.network_error) { refreshKey++ }
            results.isEmpty() -> Notice(Icons.Rounded.SearchOff, R.string.no_results)
            else -> LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 10.dp)
            ) {
                items(results, key = Track::id) { track ->
                    Row(
                        Modifier.fillMaxWidth().frost(14.dp)
                            .clickable {
                                model.resolveSpotifyManual(entry, track)
                                nav.overlay(null)
                            }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Cover(track, Modifier.size(44.dp), thumbRadius.coerceAtMost(9.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                            Label(track.title, 14, White, FontWeight.SemiBold)
                            Label("${track.artist} · ${track.service()}", 12, Quiet)
                        }
                        if (track.duration > 0) {
                            Text(clock(track.duration), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Quiet)
                        }
                    }
                }
            }
        }
    }
}
