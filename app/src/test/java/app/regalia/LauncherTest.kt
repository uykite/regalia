package app.regalia

import android.content.Context
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LauncherTest {
    @Test fun markFitsTheAdaptiveSafeZoneAndSurvivesSmallSizes() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        val icon = c.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        val mask = Bitmap.createBitmap(432,432,Bitmap.Config.ARGB_8888)
        icon.foreground.apply { setBounds(0,0,432,432); draw(Canvas(mask)) }
        // The entire mark must remain inside the central 66dp disc of the 108dp layer.
        var ink=0
        for (y in 0 until mask.height) for (x in 0 until mask.width) {
            if (Color.alpha(mask.getPixel(x,y)) < 128) continue
            ink++
            val dx=x+.5f-216f
            val dy=y+.5f-216f
            assertTrue("Clipped monogram at $x,$y",dx*dx+dy*dy <= 132f*132f)
        }
        assertTrue(ink>7000)
        val preview = Bitmap.createBitmap(360,112,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(preview)
        canvas.drawColor(Color.rgb(49,50,56))
        val sizes = listOf(84,56,48,32,24)
        var left=18
        for (size in sizes) {
            val glyph=if(size==24) c.getDrawable(R.drawable.ic_regalia_small)!! else c.getDrawable(R.drawable.ic_regalia)!!
            val b=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
            glyph.setBounds(0,0,size,size)
            glyph.draw(Canvas(b))
            val inkColumns=(0 until size).filter { x ->
                (0 until size).any { y -> Color.red(b.getPixel(x,y))>150 && Color.alpha(b.getPixel(x,y))>140 }
            }
            assertTrue("Unreadable at $size px",inkColumns.size >= size*.6)
            if(size==24) assertEquals(0,Color.alpha(b.getPixel(1,1)))
            canvas.drawBitmap(b,left.toFloat(),(112-size)/2f,null)
            left+=size+20
        }
        val dir=File("build/screenshots").apply { mkdirs() }
        File(dir,"launcher-sizes.png").outputStream().use { preview.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    @Test fun themedAndStandardLauncherIcons() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        val app = c.applicationInfo
        assertEquals(R.mipmap.ic_launcher,app.icon)
        val icon = c.getDrawable(app.icon) as AdaptiveIconDrawable
        assertNotNull(icon.monochrome)
        val dir = File("build/screenshots").apply { mkdirs() }
        val bitmap = Bitmap.createBitmap(360,360,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        c.getDrawable(R.drawable.ic_regalia)!!.apply { setBounds(0,0,360,360); draw(canvas) }
        assertEquals(0,Color.alpha(bitmap.getPixel(1,1)))
        assertTrue(Color.red(bitmap.getPixel(180,25))<20)
        assertTrue((0 until 360).count { Color.red(bitmap.getPixel(it,180))>220 }>30)
        val center=(120 until 240).map { Color.red(bitmap.getPixel(it,180)) }.filter { it<70 }.average()
        assertTrue("A subtle glow remains behind the letters",center in 24.0..62.0)
        File(dir,"launcher.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        val masks = Bitmap.createBitmap(900,280,Bitmap.Config.ARGB_8888)
        val out=Canvas(masks)
        out.drawColor(Color.rgb(29,30,34))
        for (i in 0..2) {
            out.save()
            out.translate(40f+300f*i,30f)
            val path=Path().apply { addRoundRect(0f,0f,220f,220f,if(i==1)54f else 110f,
                if(i==1)54f else 110f,Path.Direction.CW) }
            out.clipPath(path)
            if (i==2) out.drawColor(Color.rgb(192,208,255))
            else icon.background.apply { setBounds(-55,-55,275,275); draw(out) }
            val glyph=if(i==2) icon.monochrome!!.mutate().apply { setTint(Color.rgb(26,41,79)) } else icon.foreground
            glyph.setBounds(-55,-55,275,275)
            glyph.draw(out)
            out.restore()
        }
        File(dir,"launcher-masks.png").outputStream().use { masks.compress(Bitmap.CompressFormat.PNG,100,it) }
    }
}
