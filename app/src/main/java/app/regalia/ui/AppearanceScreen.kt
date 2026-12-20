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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.json
import app.regalia.domain.moved
import coil.compose.AsyncImage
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
            Row(Modifier.fillMaxWidth().padding(start=4.dp,end=14.dp,top=6.dp,bottom=6.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Action(Icons.AutoMirrored.Rounded.ArrowBack,R.string.back,click=close)
                Label(stringResource(R.string.appearance),22,White,FontWeight.Bold,modifier=Modifier.weight(1f))
                Action(Icons.Rounded.RestartAlt,R.string.reset,Quiet) { dialog="reset" }
                Pill(stringResource(R.string.apply),true,onClick=apply)
            }
            if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
            val tabs = listOf(R.string.edit_style,R.string.layout,R.string.walls,R.string.font_style,R.string.manage_themes,R.string.profile)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),
                horizontalArrangement=Arrangement.spacedBy(21.dp)) {
                tabs.forEachIndexed { index,id ->
                    Column(Modifier.clickable { tab=index },horizontalAlignment=Alignment.CenterHorizontally) {
                        Label(stringResource(id),15,if(tab==index) White else Quiet,FontWeight.SemiBold,
                            modifier=Modifier.padding(top=10.dp,bottom=11.dp))
                        Box(Modifier.height(3.dp).width(28.dp).background(if(tab==index) Lilac else Color.Transparent,CircleShape))
                    }
                }
            }
            HorizontalDivider(color=Edge)
            if (!draft.readable()) Label(stringResource(R.string.edit_contrast),13,Pink,lines=3,modifier=Modifier.padding(14.dp))
            key(tab) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal=16.dp).padding(top=16.dp,bottom=32.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    if (tab!=1 && tab!=5) ThemePreview(draft) { preview=true }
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
                                if(dialog=="save") Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
                                    OutlinedTextField(title,{ title=it.take(60) },Modifier.fillMaxWidth(),singleLine=true,
                                        label={ Text(stringResource(R.string.theme_name)) })
                                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                                        TextButton({ dialog="" }) { Text(stringResource(R.string.cancel)) }
                                        TextButton(enabled=title.isNotBlank(),onClick={
                                            if(saved.any { it.name==title.trim() }) dialog="replace" else save()
                                        }) { Text(stringResource(R.string.save)) }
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
                                    Column(Modifier.padding(start=16.dp)) {
                                        Label(draft.profile,19,weight=FontWeight.Bold)
                                        TextButton({ title=draft.profile; dialog="name" }) { Text(stringResource(R.string.rename_profile)) }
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
                                        Switch(at>=0,{ checked ->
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
            AlertDialog(onDismissRequest={ dialog="" },title={ Label(stringResource(label),21,weight=FontWeight.Bold,lines=3) },
                text={
                    if (input) Column(Modifier.fillMaxWidth()) {
                        Label(stringResource(if(dialog=="name") R.string.short_name else R.string.theme_name),13,Quiet)
                        androidx.compose.foundation.text.BasicTextField(title,{ title=it.take(if(dialog=="name") 45 else 60) },
                            Modifier.fillMaxWidth().padding(top=8.dp).glass(12.dp,White.copy(.07f)).padding(14.dp),
                            singleLine=true,textStyle=MaterialTheme.typography.bodyLarge.copy(color=White,fontFamily=uiFont),
                            cursorBrush=SolidColor(Lilac))
                    }
                    else if (dialog=="delete" || dialog=="replace") Label(title,16)
                },
                confirmButton={
                    TextButton(enabled=!input || title.isNotBlank(),onClick={
                        when(dialog) {
                            "replace" -> save()
                            "delete" -> {
                                saved.find { it.name==title }?.let { theme -> fileTask { model.settings.saveTheme(theme,true) } }
                                dialog=""
                            }
                            "reset" -> { draft=initialLook.copy(profile=draft.profile,avatar=draft.avatar,pins=draft.pins); dialog="" }
                            "name" -> { draft=draft.copy(profile=title.trim()); dialog="" }
                            else -> { dialog=""; apply() }
                        }
                    }) { Text(stringResource(when(dialog) {
                        "delete" -> R.string.delete
                        "reset" -> R.string.reset
                        else -> R.string.save
                    })) }
                },dismissButton={
                    TextButton({ if (dialog=="leave") nav.back(); dialog="" }) {
                        Text(stringResource(if(dialog=="leave") R.string.theme_discard else R.string.cancel))
                    }
                })
        }
    }
}

private fun Look.readable(): Boolean {
    val fg = foreground.rgb().luminance()
    return listOf(background,card).all {
        val bg=it.rgb().luminance()
        (maxOf(bg,fg)+.05f)/(minOf(bg,fg)+.05f) >= 3f
    }
}
