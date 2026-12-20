package app.regalia.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*
import app.regalia.playback.Now
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

private fun Source.label()=if(this==Source.SC) "SoundCloud" else "YouTube"
internal fun Track.service()=if(sc) "SoundCloud" else "YouTube"

@Composable internal fun SourcePill(song: Track,now: Now) {
    val nav=actions
    val current=now.recording ?: song
    val label=stringResource(R.string.choose_version)
    Row(Modifier.heightIn(min=36.dp).frost(21.dp).semantics { contentDescription=label }
        .pressClick(.96f) { nav.overlay(Overlay.Versions(song)) }.padding(horizontal=12.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Icon(if(current.sc) Icons.Rounded.Cloud else Icons.Rounded.SmartDisplay,null,Modifier.size(17.dp),tint=Lilac)
        Label(current.service(),12,White,FontWeight.SemiBold)
        if(now.acoustic) Icon(Icons.Rounded.GraphicEq,stringResource(R.string.audio_verified),Modifier.size(15.dp),tint=Lilac)
        Icon(Icons.Rounded.ExpandMore,null,Modifier.size(16.dp),tint=Quiet)
    }
}

@Composable internal fun RecordingStatus(song: Track,now: Now) {
    val nav=actions
    val player=vm.player
    if(now.error!=null) {
        val needsLogin = now.error==R.string.yt_bot_error || now.error==R.string.yt_age_error
        Row(Modifier.fillMaxWidth().padding(vertical=5.dp).frost(17.dp).padding(start=13.dp,end=3.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical=9.dp,horizontal=6.dp)) {
                Label(stringResource(now.error),13,White,FontWeight.Medium,4)
                Row(horizontalArrangement=Arrangement.spacedBy(14.dp),modifier=Modifier.padding(top=4.dp)) {
                    if(needsLogin) Label(stringResource(R.string.yt_sign_in),13,Lilac,FontWeight.Bold,
                        modifier=Modifier.clip(CircleShape).pressClick(.97f) { nav.overlay(Overlay.YoutubeLogin) })
                    Label(stringResource(R.string.choose_version),13,if(needsLogin) Quiet else Lilac,FontWeight.Bold,
                        modifier=Modifier.clip(CircleShape).pressClick(.97f) { nav.overlay(Overlay.Versions(song)) })
                }
            }
            Action(Icons.Rounded.Refresh,R.string.retry,Quiet) { player.toggle() }
        }
    } else if(now.buffering && song.preview && now.recording==null) {
        Label(stringResource(R.string.check_version),12,Quiet,modifier=Modifier.padding(vertical=4.dp))
    }
}

private data class VersionsPage(val results: List<Track> = emptyList(),val failed: Boolean=false)

@Composable internal fun VersionSheet(song: Track) {
    val model=vm
    val nav=actions
    val now by model.player.now.collectAsStateWithLifecycle()
    val pages=remember(song.id) { mutableStateMapOf<Source,VersionsPage>() }
    val tries=remember(song.id) { mutableStateMapOf<Source,Int>() }
    Source.entries.forEach { source ->
        LaunchedEffect(song.id,source,tries[source]) {
            pages.remove(source)
            pages[source]=try {
                VersionsPage(model.versions(song,source))
            } catch (_:Exception) {
                ensureActive()
                VersionsPage(failed=true)
            }
        }
    }
    val actual=if(now.track?.id==song.id) now.recording else null
    val options=remember(pages.values.toList(),actual,song) {
        versionOptions(song,Source.entries.flatMap { pages[it]?.results.orEmpty() })
            .filter { it.id!=actual?.id }
    }
    val close={ nav.overlay(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal=19.dp).testTag("recordings-sheet")) {
        Label(stringResource(R.string.recording_options),23,White,FontWeight.Bold)
        Spacer(Modifier.height(13.dp))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Cover(song,Modifier.size(57.dp),12.dp)
            Column(Modifier.weight(1f).padding(horizontal=13.dp)) {
                Label(song.title,17,White,FontWeight.Bold,2)
                Label(song.artist+" · "+song.service(),13,Quiet)
            }
            Label(clock(song.duration),14,Quiet,FontWeight.SemiBold)
        }
        if(actual!=null) {
            Label(stringResource(R.string.recording_now)+" · "+actual.service(),12,Lilac,
                FontWeight.SemiBold,modifier=Modifier.padding(top=14.dp))
            Label(actual.artist+" — "+actual.title,14,White,FontWeight.Medium,2)
            if(now.acoustic) {
                Label(stringResource(R.string.audio_verified),12,Quiet,lines=2,modifier=Modifier.padding(top=4.dp))
                if(abs(now.matchedSpeed-1f)>.005f) {
                    Label(stringResource(R.string.adjusted_rate,clock(actual.duration),now.matchedSpeed),12,Quiet,lines=2)
                    TextButton(onClick={ model.player.chooseVersion(song,actual); close() }) {
                        Label(stringResource(R.string.play_unadjusted),13,Lilac,FontWeight.SemiBold)
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical=15.dp),color=Edge)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=450.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=10.dp)) {
            items(options,key=Track::id) { other ->
                val differs=abs(other.duration-song.duration)>7000 && song.duration>0
                val correct=matches(song,listOf(other)).isNotEmpty()
                Row(Modifier.fillMaxWidth().testTag("version-"+other.id).frost(16.dp)
                    .pressClick(.975f) { model.player.chooseVersion(song,other); close() }.padding(10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(45.dp),contentAlignment=Alignment.Center) {
                        Cover(other,Modifier.matchParentSize(),10.dp)
                        Box(Modifier.size(28.dp).background(Color.Black.copy(.7f),CircleShape),contentAlignment=Alignment.Center) {
                            Icon(Icons.Rounded.PlayArrow,null,Modifier.size(18.dp),tint=Color.White)
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal=11.dp)) {
                        Label(other.title,14,White,FontWeight.SemiBold,2)
                        Label(other.uploader.takeIf { name -> name.any(Char::isLetterOrDigit) }.orEmpty().ifBlank { other.artist }+" · "+other.service(),12,Quiet,lines=2)
                        if(differs || correct) Label(stringResource(if(differs) R.string.version_difference else R.string.original_recording),
                            11,if(differs) Quiet else Lilac,lines=2,modifier=Modifier.padding(top=3.dp))
                    }
                    Label(clock(other.duration),13,White,FontWeight.SemiBold)
                }
            }
            if(options.isEmpty() && pages.size==Source.entries.size && pages.values.none { it.failed }) item {
                Label(stringResource(R.string.recording_none),14,Quiet,lines=2,modifier=Modifier.padding(vertical=8.dp))
            }
            Source.entries.forEach { source ->
                val page=pages[source]
                if (page==null || page.failed) item("status-"+source.name) {
                    Row(Modifier.fillMaxWidth().padding(horizontal=3.dp,vertical=5.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        if(page==null) CircularProgressIndicator(Modifier.size(14.dp),strokeWidth=1.5.dp,color=Lilac)
                        Label(stringResource(if(page==null) R.string.version_loader else R.string.version_unavailable,
                            source.label()),13,Quiet,modifier=Modifier.weight(1f).padding(start=8.dp))
                        if(page!=null) TextButton(onClick={ tries[source]=(tries[source] ?: 0)+1 }) {
                            Label(stringResource(R.string.retry),13,Lilac,FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
