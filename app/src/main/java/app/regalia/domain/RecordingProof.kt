package app.regalia.domain

import kotlin.math.*

/** A short decoded mono excerpt. No audio from this check is persisted. */
data class Excerpt(val samples: ShortArray, val sampleRate: Int)

/** Entire song first, then a short PCM check. Two songs with the same beat must not be enough. */
internal object RecordingProof {
    private const val RATE=2400
    private fun correlation(x: DoubleArray,y: DoubleArray,start: Int,n: Int,lag: Int=0): Double {
        var sx=0.0; var sy=0.0; var xx=0.0; var yy=0.0; var xy=0.0
        for(i in start until start+n) {
            val a=x[i]
            val b=y[i+lag]
            sx+=a; sy+=b; xx+=a*a; yy+=b*b; xy+=a*b
        }
        val scale=(xx-sx*sx/n)*(yy-sy*sy/n)
        return if(scale<=1e-8) 0.0 else (xy-sx*sy/n)/sqrt(scale)
    }

    /** Compare high-resolution peaks, including transients and four independent time spans. */
    fun sameWaveform(a: List<Int>,b: List<Int>): Boolean {
        if(a.size!=b.size || a.size !in 800..4096) return false
        val x=DoubleArray(a.size) { a[it].toDouble() }
        val y=DoubleArray(b.size) { b[it].toDouble() }
        if(correlation(x,y,0,x.size)<.96) return false
        val section=x.size/4
        if((0..3).count { correlation(x,y,it*section,section)>.8 }<3) return false
        fun edges(v: DoubleArray) = DoubleArray(v.size-2) { v[it+1]-(v[it]+v[it+2])*.5 }
        return correlation(edges(x),edges(y),0,x.size-2)>.70
    }

    private fun reduce(input: Excerpt,rate: Double): DoubleArray {
        val step=input.sampleRate*rate/RATE
        val src=input.samples
        val n=min(14*RATE,(src.size/step).toInt())
        return DoubleArray(n) { i ->
            val start=(i*step).toInt()
            val end=min(src.size,((i+1)*step).toInt())
            var sum=0L
            for (j in start until end) sum+=src[j]
            sum.toDouble()/(end-start).coerceAtLeast(1)
        }
    }

    /** Only varispeed copies can pass this test. A simple time stretch retaining the original
     * pitch, a re-created beat, or a differently mixed intro will fail sample-level correlation. */
    fun alignedRate(reference: Excerpt,candidate: Excerpt,nominal: Double): Float? {
        if(nominal !in .85..1.16 || reference.sampleRate !in 8000..192000 ||
            candidate.sampleRate !in 8000..192000) return null
        val x=reduce(reference,1.0)
        val y=reduce(candidate,nominal)
        val limit=min(x.size,y.size)
        if(limit<9*RATE) return null
        val window=RATE/2
        val anchors=List(5) { RATE+(limit-2*RATE-window)*it/4 }
        val offsets=mutableListOf<Pair<Int,Int>>()
        for (start in anchors) {
            var peak=.0
            var best=0
            val lags=offsets.lastOrNull()?.second?.let { it-32..it+32 } ?: (-RATE/3..RATE/3)
            for(lag in lags) {
                val score=correlation(x,y,start,window,lag)
                if(score>peak) { peak=score; best=lag }
            }
            if(peak>=.68) offsets+=start to best
        }
        if(offsets.size<4) return null
        val (t0,l0)=offsets.first()
        val (t1,l1)=offsets.last()
        val drift=(l1-l0).toDouble()/(t1-t0)
        if(abs(drift)>.004 || offsets.any { (t,l) -> abs(l-l0-drift*(t-t0))>4.5 }) return null
        return (nominal*(1+drift)).toFloat().takeIf { it in .85f..1.16f }
    }
}
