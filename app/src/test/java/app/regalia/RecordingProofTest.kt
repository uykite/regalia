package app.regalia

import app.regalia.domain.*
import app.regalia.data.Recording
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class RecordingProofTest {
    @Test fun envelopeRequiresMatchingTransientsThroughoutTheSong() {
        val rng=Random(81)
        val a=List(1800) { rng.nextInt(0,141) }
        assertTrue(RecordingProof.sameWaveform(a,a.map { (it*.9).toInt()+3 }))
        assertFalse(RecordingProof.sameWaveform(a,a.shuffled(rng)))
        assertFalse(RecordingProof.sameWaveform(a,a.take(300)))
        assertFalse(RecordingProof.sameWaveform(List(1800){115},List(1800){115}))
        val other=a.toMutableList()
        for(i in 800..1750) other[i]=rng.nextInt(0,141)
        assertFalse(RecordingProof.sameWaveform(a,other))
    }

    private fun sample(speed: Double=1.0,phase: Double=0.0,beatOnly: Boolean=false): Excerpt {
        val hz=16000
        return Excerpt(ShortArray(14*hz) { i ->
            val t=(i.toDouble()/hz-phase)/speed
            val beat=sin(t*351)*max(0.0,cos(t*13))
            val lead=sin(t*1470+sin(t*77)*2+sin(t*213)*3)*sin(t*11)+.54*cos(2600*t+t*t*140)
            ((beat*.34+(if(beatOnly) .0 else lead*.70))*18000).toInt().toShort()
        },hz)
    }

    @Test fun acceptsOnlyTheSameRecordingAtConsistentSpeed() {
        val a=sample()
        val copy=sample(1.11,.031)
        val speed=RecordingProof.alignedRate(a,copy,1.1105)
        assertNotNull(speed)
        assertEquals(1.11,speed!!.toDouble(),.002)
        assertNull(RecordingProof.alignedRate(a,sample(1.11,.031,true),1.1105))
        assertNull(RecordingProof.alignedRate(a,copy,1.0))
        assertNull(RecordingProof.alignedRate(a,Excerpt(ShortArray(100),16000),1.0))
        assertNull(RecordingProof.alignedRate(a,Excerpt(ShortArray(200000),16000),1.0))
    }

    @Test fun alternateNeedsProofAndAValidOriginalTimeline() {
        val a=Track("sc:1","Human After All","2hollis","https://soundcloud.com/test/one",duration=217167,preview=true)
        val b=a.copy(id="sc:2",title="2hollis - Human After All",duration=241156,preview=false,uploader="Publisher")
        assertTrue(mayCompareAudio(a,b))
        assertFalse(Recording(b).matchesSource(a))
        assertFalse(Recording(b,1f,true).matchesSource(a))
        assertTrue(Recording(b,1.11f,true).matchesSource(a))
        assertFalse(Recording(b,Float.NaN,true).matchesSource(a))
        assertFalse(mayCompareAudio(a,b.copy(title=b.title+" (instrumental)")))
        assertFalse(mayCompareAudio(a,b.copy(artist="Someone else")))
        assertFalse(mayCompareAudio(a,b.copy(uploader="Karaoke")))
    }
}
