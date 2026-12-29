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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val brandTint=if(current.sc) Color(0xFFFF6319) else Color(0xFFFF3049)
    Row(Modifier.heightIn(min=34.dp).frost(20.dp).semantics { contentDescription=label }
        .pressClick(.96f) { nav.overlay(Overlay.Versions(song)) }.padding(horizontal=12.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Icon(if(current.sc) Icons.Rounded.Cloud else Icons.Rounded.SmartDisplay,null,Modifier.size(16.dp),tint=brandTint)
        Label(current.service(),12,White,FontWeight.SemiBold)
        if(now.acoustic) {
            val verifiedLabel=stringResource(R.string.audio_verified)
            Box(Modifier.size(6.dp).background(Lilac,CircleShape)
                .semantics { contentDescription=verifiedLabel })
        }
        Icon(Icons.Rounded.ExpandMore,null,Modifier.size(15.dp),tint=Quiet)
    }
}

@Composable internal fun RecordingStatus(song: Track,now: Now) {
    val nav=actions
    val player=vm.player
    val mixState by player.smartMixState.collectAsStateWithLifecycle()
    val quality by player.streamQuality.collectAsStateWithLifecycle()
    val badge = quality.formatBadge()
    if (badge.isNotBlank() && now.error == null) {
        Row(
            Modifier.padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(if (quality.isHq) Lilac.copy(0.14f) else Panel)
                    .border(1.dp, if (quality.isHq) Lilac.copy(0.42f) else Edge, CircleShape)
                    .clickable { nav.overlay(Overlay.Eq) }
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            ) {
                Text(
                    text = if (quality.isHq) "$badge · HQ" else badge,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (quality.isHq) Lilac else Quiet
                )
            }
            if (quality.upgradedFromSc) {
                Text(
                    text = "YT HQ",
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Quiet
                )
            }
        }
    }
    ProAutoMixHud(mixState)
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
        Label(stringResource(R.string.recording_options),22,White,FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().frost(16.dp).padding(11.dp),verticalAlignment=Alignment.CenterVertically) {
            Cover(song,Modifier.size(52.dp),thumbRadius)
            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                Label(song.title,16,White,FontWeight.Bold,2)
                Label(song.artist+" · "+song.service(),12,Quiet,modifier=Modifier.padding(top=2.dp))
            }
            Text(clock(song.duration),fontFamily=FontFamily.Monospace,fontSize=12.sp,color=Quiet,fontWeight=FontWeight.SemiBold)
        }
        if(actual!=null) {
            Column(Modifier.fillMaxWidth().padding(top=10.dp).frost(14.dp,selected=true).padding(12.dp)) {
                Label(stringResource(R.string.recording_now)+" · "+actual.service(),11,Lilac,FontWeight.Bold)
                Label(actual.artist+" — "+actual.title,14,White,FontWeight.SemiBold,2,modifier=Modifier.padding(top=3.dp))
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
        }
        Spacer(Modifier.height(14.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=450.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=10.dp)) {
            items(options,key=Track::id) { other ->
                val differs=abs(other.duration-song.duration)>7000 && song.duration>0
                val correct=matches(song,listOf(other)).isNotEmpty()
                Row(Modifier.fillMaxWidth().testTag("version-"+other.id).frost(15.dp)
                    .pressClick(.975f) { model.player.chooseVersion(song,other); close() }.padding(10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(45.dp),contentAlignment=Alignment.Center) {
                        Cover(other,Modifier.matchParentSize(),thumbRadius.coerceAtMost(9.dp))
                        Box(Modifier.size(28.dp).background(Color.Black.copy(.65f),CircleShape),contentAlignment=Alignment.Center) {
                            Icon(Icons.Rounded.PlayArrow,null,Modifier.size(18.dp),tint=Color.White)
                        }
                    }
                    Column(Modifier.weight(1f).padding(horizontal=11.dp)) {
                        Label(other.title,14,White,FontWeight.SemiBold,2)
                        Label(other.uploader.takeIf { name -> name.any(Char::isLetterOrDigit) }.orEmpty().ifBlank { other.artist }+" · "+other.service(),12,Quiet,lines=2)
                        if(differs || correct) Label(stringResource(if(differs) R.string.version_difference else R.string.original_recording),
                            11,if(differs) Quiet else Lilac,FontWeight.Medium,lines=2,modifier=Modifier.padding(top=3.dp))
                    }
                    Text(clock(other.duration),fontFamily=FontFamily.Monospace,fontSize=12.sp,color=White,fontWeight=FontWeight.SemiBold)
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
