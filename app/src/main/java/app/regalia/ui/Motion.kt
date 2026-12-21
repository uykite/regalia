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

internal val EmphasizedEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
internal fun <T> smoothSpring() = spring<T>(dampingRatio = 0.84f, stiffness = 360f)
internal fun <T> bouncySpring() = spring<T>(dampingRatio = 0.56f, stiffness = 460f)
internal fun <T> snappySpring() = spring<T>(dampingRatio = 0.78f, stiffness = 520f)

@Composable internal fun Modifier.pressScale(source: MutableInteractionSource,amount: Float=.91f): Modifier {
    if (!look.motion) return this
    val down by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if(down) amount else 1f,
        if(down) tween(72, easing = EmphasizedEasing) else spring(dampingRatio=.55f,stiffness=500f),label="press")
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
        (fadeIn(tween(200, 40, easing = EmphasizedEasing))+slideInVertically(tween(290, easing = EmphasizedEasing)) { it/3 })
            .togetherWith(fadeOut(tween(130))+slideOutVertically(tween(180, easing = EmphasizedEasing)) { -it/4 })
            .using(SizeTransform(clip=false) { _,_ -> spring(dampingRatio = 0.86f, stiffness = 420f) })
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
        enter=expandVertically(tween(280, easing = EmphasizedEasing))+fadeIn(tween(200, 35, easing = EmphasizedEasing)),
        exit=shrinkVertically(tween(210, easing = EmphasizedEasing))+fadeOut(tween(130))) { content() }
}
