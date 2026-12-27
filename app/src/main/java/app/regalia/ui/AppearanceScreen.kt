package app.regalia.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.json
import app.regalia.domain.moved
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString

private val lookSaver = Saver<Look,String>({ json.encodeToString(it) }, { json.decodeFromString<Look>(it).checked() })

@Composable internal fun AppearanceScreen() {
    val context = LocalContext.current
    val nav = actions
    val model = vm
    val scope = rememberCoroutineScope()
    val saved by model.themes.collectAsStateWithLifecycle()
    val current by model.look.collectAsStateWithLifecycle()
    var draft by rememberSaveable(stateSaver=lookSaver) { mutableStateOf(current) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var dialog by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var previewPage by rememberSaveable { mutableIntStateOf(0) }
    val generateFromCover: () -> Unit = {
        val sample = model.player.now.value.track ?: model.daily.value.firstOrNull()
        val artUrl = sample?.art?.takeIf { it.isNotBlank() }
        if (artUrl != null) {
            scope.launch {
                val nextLook = withContext(Dispatchers.IO) {
                    runCatching {
                        val bmp = context.imageLoader.execute(
                            ImageRequest.Builder(context).data(artUrl).size(144).allowHardware(false).build()
                        ).drawable?.toBitmap() ?: return@runCatching null
                        val p = Palette.from(bmp).maximumColorCount(12).generate()
                        val dom = p.getVibrantColor(p.getDominantColor(android.graphics.Color.parseColor("#0066FF")))
                        val hsl = FloatArray(3)
                        android.graphics.Color.colorToHSV(dom, hsl)
                        val accentHex = String.format("#%06X", 0xFFFFFF and dom)
                        val isLight = draft.scheme == "light"
                        val bgRgb = android.graphics.Color.HSVToColor(
                            floatArrayOf(hsl[0], (hsl[1] * 0.35f).coerceAtMost(0.28f), if (isLight) 0.96f else 0.08f)
                        )
                        val cardRgb = android.graphics.Color.HSVToColor(
                            floatArrayOf(hsl[0], (hsl[1] * 0.32f).coerceAtMost(0.26f), if (isLight) 1.0f else 0.13f)
                        )
                        draft.copy(
                            accent = accentHex,
                            background = String.format("#%06X", 0xFFFFFF and bgRgb),
                            card = String.format("#%06X", 0xFFFFFF and cardRgb),
                            foreground = if (isLight) "#111318" else "#F4F6FA",
                            secondary = if (isLight) "#5E6472" else "#9299A8",
                            scheme = if (draft.scheme == "system") "dark" else draft.scheme
                        )
                    }.getOrNull()
                }
                if (nextLook != null) {
                    draft = nextLook
                    model.notify(R.string.theme_from_cover_ok)
                }
            }
        }
    }
    val apply: () -> Unit = {
        if (!draft.readable()) model.notify(R.string.edit_contrast)
        else if (!importing) scope.launch(Dispatchers.Main.immediate) {
            importing=true
            try {
                model.settings.appearance(draft)
                nav.back()
                model.notify(R.string.edit_saved)
            } catch (e: Exception) { ensureActive(); model.notify(R.string.theme_bad) }
            finally { importing=false }
        }
    }
    val close: () -> Unit = {
        if (preview) preview=false
        else if (draft!=current) dialog="leave"
        else nav.back()
    }
    BackHandler(onBack=close)
    fun fileTask(block: suspend () -> Unit) {
        if (importing) return
        scope.launch(Dispatchers.Main.immediate) {
            importing=true
            try { block() } catch (e: Exception) { ensureActive(); model.notify(R.string.theme_bad) }
            finally { importing=false }
        }
    }
    val walls = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) fileTask {
            val free = 12 - draft.walls.size
            if (uris.size > free) model.notify(R.string.edit_limit)
            val added = uris.take(free).map { AppearanceFiles.add(context,it,false) }
            draft=draft.copy(walls=added + draft.walls.take(12-added.size))
        }
    }
    val avatar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri!=null) fileTask {
            val id=AppearanceFiles.add(context,uri,false)
            draft=draft.copy(avatar=id)
        }
    }
    val font = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri!=null) fileTask {
            val id=AppearanceFiles.add(context,uri,true)
            draft=draft.copy(customFont=id,font="custom")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri!=null) fileTask {
            val imported = AppearanceFiles.readTheme(context,uri)
            draft=imported.withLocalFiles(draft)
            model.notify(R.string.edit_imported)
            tab=0
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri!=null) fileTask {
            AppearanceFiles.writeTheme(context,uri,draft)
            model.notify(R.string.edit_exported)
        }
    }
    fun save() {
        val theme=draft.copy(name=title.trim())
        fileTask {
            model.settings.saveTheme(theme)
            draft=theme
            model.notify(R.string.theme_saved)
        }
        dialog=""
    }
    val update: (Look) -> Unit = { draft=it }
    // Keep controls usable while a custom palette or a large scale is being edited.
    val chrome = if (draft.readable()) draft else initialLook
    ThemeProvider(chrome.copy(scale=100,textSize=100,font="inter")) {
        Column(Modifier.fillMaxSize().background(Ink)) {
            Row(Modifier.fillMaxWidth().padding(start=14.dp,end=14.dp,top=10.dp,bottom=8.dp),
                verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                DeckButton(Icons.AutoMirrored.Rounded.ArrowBack,R.string.back,size=38.dp,shape=13.dp,click=close)
                Label(stringResource(R.string.appearance),21,White,FontWeight.Bold,modifier=Modifier.weight(1f).padding(start=4.dp))
                DeckButton(Icons.Rounded.RestartAlt,R.string.reset,size=38.dp,shape=13.dp) { dialog="reset" }
                Pill(stringResource(R.string.apply),true,onClick=apply)
            }
            if (importing) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Lilac,trackColor=Color.Transparent)
            val tabs = listOf(R.string.edit_style,R.string.layout,R.string.walls,R.string.font_style,R.string.manage_themes,R.string.profile)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=8.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                tabs.forEachIndexed { index,id ->
                    val active=tab==index
                    Box(Modifier.clip(CircleShape)
                        .background(if(active) Lilac.copy(.16f) else White.copy(.05f))
                        .border(1.dp,if(active) Lilac.copy(.48f) else Edge,CircleShape)
                        .clickable { tab=index }
                        .padding(horizontal=14.dp,vertical=8.dp)) {
                        Label(stringResource(id),13,if(active) White else Quiet,if(active) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
            if (!draft.readable()) Label(stringResource(R.string.edit_contrast),13,Pink,lines=3,modifier=Modifier.padding(horizontal=16.dp,vertical=8.dp))
            if (tab != 1 && tab != 5) {
                LiveThemeMiniPhone(
                    draft = draft,
                    page = previewPage,
                    onPageChange = { previewPage = it },
                    onFromCover = generateFromCover,
                    onExpand = { preview = true }
                )
            }
            key(tab) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal=16.dp).padding(top=6.dp,bottom=32.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    when(tab) {
                        0 -> ThemeStyle(draft,update)
                        1 -> LayoutEditor(draft,update)
                        2 -> WallpaperEditor(draft,update) { walls.launch(arrayOf("image/*")) }
                        3 -> FontEditor(draft,update) { font.launch(arrayOf("*/*")) }
                        4 -> {
                            PanelGroup(R.string.manage_themes,Icons.Rounded.CollectionsBookmark) {
                                MenuLine(Icons.Rounded.Add,stringResource(R.string.preset_save)) {
                                    title=if (draft.name in presets.map { it.name }) "" else draft.name
                                    dialog="save"
                                }
                                if(dialog=="save") Column(Modifier.padding(horizontal=14.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                    Label(stringResource(R.string.theme_name), 12, Quiet, FontWeight.SemiBold)
                                    androidx.compose.foundation.text.BasicTextField(
                                        title,
                                        { title = it.take(60) },
                                        Modifier.fillMaxWidth().frost(14.dp, base = Ink.copy(.5f)).padding(horizontal = 14.dp, vertical = 12.dp),
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = White, fontFamily = uiFont),
                                        cursorBrush = SolidColor(Lilac)
                                    )
                                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp, Alignment.End)) {
                                        Pill(stringResource(R.string.cancel), false) { dialog = "" }
                                        Pill(stringResource(R.string.save), title.isNotBlank()) {
                                            if (title.isNotBlank()) {
                                                if(saved.any { it.name==title.trim() }) dialog="replace" else save()
                                            }
                                        }
                                    }
                                }
                                saved.forEach { theme ->
                                    Row(Modifier.fillMaxWidth().clickable {
                                        draft=theme.copy(profile=draft.profile,avatar=draft.avatar,pins=draft.pins)
                                    }.padding(start=16.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Box(Modifier.size(37.dp).background(theme.background.rgb(),CircleShape)
                                            .border(1.dp,Edge,CircleShape).padding(10.dp).background(theme.accent.rgb(),CircleShape))
                                        Label(theme.name,15,modifier=Modifier.weight(1f).padding(horizontal=12.dp))
                                        Action(Icons.Rounded.DeleteOutline,R.string.remove_theme,Quiet) {
                                            title=theme.name; dialog="delete"
                                        }
                                    }
                                }
                            }
                            PanelGroup(R.string.data,Icons.Rounded.FolderOpen) {
                                MenuLine(Icons.Rounded.FileOpen,stringResource(R.string.theme_load)) {
                                    open.launch(arrayOf("application/json","text/plain","application/octet-stream"))
                                }
                                MenuLine(Icons.Rounded.IosShare,stringResource(R.string.theme_share)) {
                                    export.launch("Regalia-"+draft.name.replace(Regex("[^\\p{L}\\p{N}_ -]"),"")+".json")
                                }
                                EditorHint(R.string.theme_json)
                            }
                        }
                        5 -> {
                            PanelGroup(R.string.profile,Icons.Rounded.PersonOutline) {
                                Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Box(Modifier.size(76.dp).clip(CircleShape).background(Lilac)
                                        .clickable { avatar.launch(arrayOf("image/*")) },contentAlignment=Alignment.Center) {
                                        Label(draft.profile.take(1).uppercase(),28,AccentDark,FontWeight.Bold)
                                        if (draft.avatar.isNotBlank()) AsyncImage(AppearanceFiles.file(context,draft.avatar),null,
                                            Modifier.matchParentSize(),contentScale=ContentScale.Crop)
                                    }
                                    Column(Modifier.padding(start=16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Label(draft.profile,19,weight=FontWeight.Bold)
                                        Pill(stringResource(R.string.rename_profile), false, Icons.Rounded.Edit) {
                                            title=draft.profile; dialog="name"
                                        }
                                    }
                                }
                                MenuLine(Icons.Rounded.PhotoCamera,stringResource(R.string.art_profile)) { avatar.launch(arrayOf("image/*")) }
                                if (draft.avatar.isNotEmpty()) MenuLine(Icons.Rounded.Close,stringResource(R.string.remove_photo)) {
                                    draft=draft.copy(avatar="")
                                }
                            }
                            val library by model.library.collectAsStateWithLifecycle()
                            PanelGroup(R.string.pins,Icons.Rounded.PushPin) {
                                if (library.mixes.isEmpty()) EditorHint(R.string.pin_hint)
                                library.mixes.sortedBy { draft.pins.indexOf(it.id).takeIf { i -> i>=0 } ?: Int.MAX_VALUE }.forEach { mix ->
                                    val at=draft.pins.indexOf(mix.id)
                                    Row(Modifier.fillMaxWidth().padding(start=15.dp,end=12.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Label(mix.name,15,lines=2,modifier=Modifier.weight(1f))
                                        if(at>0) Action(Icons.Rounded.ArrowUpward,R.string.move_up,Quiet,19.dp) {
                                            draft=draft.copy(pins=draft.pins.moved(at,at-1))
                                        }
                                        if(at>=0 && at<draft.pins.lastIndex) Action(Icons.Rounded.ArrowDownward,R.string.move_down,Quiet,19.dp) {
                                            draft=draft.copy(pins=draft.pins.moved(at,at+1))
                                        }
                                        GlassSwitch(at>=0,{ checked ->
                                            draft=draft.copy(pins=if(checked) listOf(mix.id)+draft.pins else draft.pins-mix.id)
                                        },enabled=at>=0 || draft.pins.size<8)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (preview) ThemeProvider(draft) {
            val song by model.player.now.collectAsStateWithLifecycle()
            Box(Modifier.fillMaxSize().background(Ink)) {
                ArtBackground(song.track,false)
                CompositionLocalProvider(LocalBottom provides 66.dp) { Home() }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Ink.copy(.95f)).padding(12.dp),
                    contentAlignment=Alignment.Center) {
                    Pill(stringResource(R.string.edit_exit),true,Icons.Rounded.Close) { preview=false }
                }
            }
        }
        if (dialog.isNotEmpty() && dialog!="save") {
            val input = dialog=="name"
            val label=when(dialog) {
                "name" -> R.string.rename_profile
                "reset" -> R.string.reset_look
                "replace" -> R.string.edit_overwrite
                "delete" -> R.string.theme_delete
                else -> R.string.theme_session
            }
            GlassDialog(
                title = stringResource(label),
                onDismiss = { dialog = "" },
                confirmLabel = stringResource(when(dialog) {
                    "delete" -> R.string.delete
                    "reset" -> R.string.reset
                    else -> R.string.save
                }),
                confirmEnabled = !input || title.isNotBlank(),
                destructive = dialog == "delete",
                dismissLabel = stringResource(if (dialog == "leave") R.string.theme_discard else R.string.cancel),
                onDismissAction = { if (dialog == "leave") nav.back(); dialog = "" },
                onConfirm = {
                    when(dialog) {
                        "replace" -> save()
                        "delete" -> {
                            saved.find { it.name == title }?.let { theme -> fileTask { model.settings.saveTheme(theme, true) } }
                            dialog = ""
                        }
                        "reset" -> { draft = initialLook.copy(profile = draft.profile, avatar = draft.avatar, pins = draft.pins); dialog = "" }
                        "name" -> { draft = draft.copy(profile = title.trim()); dialog = "" }
                        else -> { dialog = ""; apply() }
                    }
                }
            ) {
                if (input) Column(Modifier.fillMaxWidth()) {
                    Label(stringResource(if (dialog == "name") R.string.short_name else R.string.theme_name), 12, Quiet, FontWeight.SemiBold)
                    androidx.compose.foundation.text.BasicTextField(
                        title, { title = it.take(if (dialog == "name") 45 else 60) },
                        Modifier.fillMaxWidth().padding(top = 8.dp).frost(14.dp, base = Ink.copy(.5f)).padding(14.dp),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = White, fontFamily = uiFont),
                        cursorBrush = SolidColor(Lilac)
                    )
                } else if (dialog == "delete" || dialog == "replace") {
                    Label(title, 15, Quiet)
                }
            }
        }
    }
}

private fun Look.readable(): Boolean {
    fun check(target: Look): Boolean {
        val fg = target.foreground.rgb().luminance()
        return listOf(target.background, target.card).all {
            val bg = it.rgb().luminance()
            (maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f) >= 3f
        }
    }
    return if (scheme == "system") check(switchScheme("light")) && check(switchScheme("dark")) else check(this)
}
