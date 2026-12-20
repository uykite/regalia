package app.regalia.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable internal fun Modifier.pressScale(source: MutableInteractionSource,amount: Float=.91f): Modifier {
    if (!look.motion) return this
    val down by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if(down) amount else 1f,
        if(down) tween(78) else spring(dampingRatio=.61f,stiffness=480f),label="press")
    return graphicsLayer { scaleX=scale.value; scaleY=scale.value }
}

@Composable internal fun Modifier.pressClick(amount: Float=.91f,onClick: () -> Unit): Modifier {
    val source=remember { MutableInteractionSource() }
    return pressScale(source,amount).clickable(source,LocalIndication.current,onClick=onClick)
}

@Composable internal fun <T> Swap(value: T,mod: Modifier=Modifier,center: Alignment=Alignment.Center,
                                  content: @Composable (T) -> Unit) {
    if (!look.motion) {
        androidx.compose.foundation.layout.Box(mod,contentAlignment=center) { content(value) }
        return
    }
    AnimatedContent(value,mod,contentAlignment=center,transitionSpec={
        (fadeIn(tween(190,55))+slideInVertically(tween(285,easing=FastOutSlowInEasing)) { it/4 })
            .togetherWith(fadeOut(tween(120))+slideOutVertically(tween(165)) { -it/5 })
            .using(SizeTransform(clip=false) { _,_ -> tween(220) })
    },label="track") { content(it) }
}

@Composable internal fun Modifier.playerDrag(id: String,scroll: ScrollState?=null,mini: Boolean=false): Modifier {
    val motion=look.motion
    val nav=actions
    val player=vm.player
    var delta by remember(id) { mutableStateOf(Offset.Zero) }
    var held by remember(id) { mutableStateOf(false) }
    val shift=animateOffsetAsState(if(motion) delta else Offset.Zero,
        if(held) snap() else spring(dampingRatio=.75f,stiffness=370f),label="swipe")
    return pointerInput(id,mini,scroll) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false)
            var vertical=false
            try {
                while(true) {
                    val point=awaitPointerEvent().changes.firstOrNull { it.id==down.id } ?: break
                    if(point.isConsumed) break
                    val travel=point.position-down.position
                    if (!held && travel.getDistance()>viewConfiguration.touchSlop) {
                        vertical=abs(travel.y)>abs(travel.x)
                        // A vertical swipe on the sleeve must still be able to scroll the queue.
                        if (vertical && (if(mini) travel.y>=0 else travel.y<=0 || scroll?.value!=0)) break
                        held=true
                    }
                    if (!point.pressed) {
                        if(held) {
                            point.consume()
                            when {
                                vertical && mini && travel.y< -34.dp.toPx() -> nav.expand(true)
                                vertical && !mini && travel.y>55.dp.toPx() -> nav.expand(false)
                                !vertical && travel.x>46.dp.toPx() -> player.previous()
                                !vertical && travel.x< -46.dp.toPx() -> player.next()
                            }
                        }
                        break
                    }
                    if(held) {
                        point.consume()
                        delta=if(vertical) Offset(0f,travel.y) else Offset(travel.x,0f)
                    }
                }
            } finally { held=false; delta=Offset.Zero }
        }
    }.graphicsLayer {
        translationX=shift.value.x*.53f
        translationY=shift.value.y*.44f
        if (!mini) rotationZ=(shift.value.x/size.width.coerceAtLeast(1f)*7).coerceIn(-7f,7f)
        val squash=(shift.value.getDistance()/size.width.coerceAtLeast(1f)*.10f).coerceAtMost(.055f)
        scaleX=1f-squash; scaleY=1f-squash
    }
}

@Composable internal fun FilterReveal(show: Boolean,content: @Composable () -> Unit) {
    if (!look.motion) {
        if(show) content()
    } else AnimatedVisibility(show,
        enter=expandVertically(tween(270,easing=FastOutSlowInEasing))+fadeIn(tween(190,40)),
        exit=shrinkVertically(tween(205))+fadeOut(tween(125))) { content() }
}
