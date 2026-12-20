package app.regalia

import android.content.Context
import android.graphics.RenderNode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.regalia.ui.DeckShader
import app.regalia.ui.LightPair
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeckGraphicsTest {
    @Test fun desktopShaderCompilesAndRecordsOnHardwareCanvas() {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val code=ctx.resources.openRawResource(R.raw.deck_scene).bufferedReader().use { it.readText() }
        val shader=DeckShader(code)
        val pair=LightPair(Color(0xFFFF5500),Color(0xFF732BC9))
        // RuntimeShader is rejected by a software Bitmap canvas. Record through Android HWUI.
        val node=RenderNode("deck")
        node.setPosition(0,0,320,320)
        val canvas=node.beginRecording(320,320)
        try {
            assertTrue(canvas.isHardwareAccelerated)
            shader.draw(canvas,Offset(160f,160f),158f,pair,1.34f,.65f,true,.86f)
        } finally { node.endRecording() }
        assertTrue(node.hasDisplayList())
    }
}
