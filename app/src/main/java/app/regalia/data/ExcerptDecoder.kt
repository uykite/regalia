package app.regalia.data

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import app.regalia.domain.Excerpt
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

fun interface ExcerptDecoder {
    fun decode(bytes: ByteArray): Excerpt
}

/** Android platform decoders, with a bounded in-memory source and no temporary audio files. */
object AndroidExcerptDecoder : ExcerptDecoder {
    override fun decode(bytes: ByteArray): Excerpt {
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(object : MediaDataSource() {
                override fun getSize() = bytes.size.toLong()
                override fun close() = Unit
                override fun readAt(position: Long,buffer: ByteArray,offset: Int,size: Int): Int {
                    if (position !in 0L until bytes.size.toLong()) return -1
                    val n=minOf(size,bytes.size-position.toInt())
                    bytes.copyInto(buffer,offset,position.toInt(),position.toInt()+n)
                    return n
                }
            })
            val track=(0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            }
            extractor.selectTrack(track)
            val format=extractor.getTrackFormat(track)
            val mime=checkNotNull(format.getString(MediaFormat.KEY_MIME))
            require(mime in setOf(MediaFormat.MIMETYPE_AUDIO_AAC,MediaFormat.MIMETYPE_AUDIO_MPEG))
            val decoder=MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(format,null,null,0)
                decoder.start()
                var channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                require(rate in 8000..96000 && channels in 1..8)
                var result=ShortArray(14*rate)
                var count=0
                var ended=false
                val info=MediaCodec.BufferInfo()
                val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4)
                while(count<result.size && System.nanoTime()<deadline && !Thread.currentThread().isInterrupted) {
                    if(!ended) {
                        val index=decoder.dequeueInputBuffer(3_000)
                        if(index>=0) {
                            val buffer=checkNotNull(decoder.getInputBuffer(index))
                            val size=extractor.readSampleData(buffer,0)
                            if(size<0) {
                                decoder.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                ended=true
                            } else {
                                decoder.queueInputBuffer(index,0,size,extractor.sampleTime,0)
                                extractor.advance()
                            }
                        }
                    }
                    val index=decoder.dequeueOutputBuffer(info,3_000)
                    if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val output=decoder.outputFormat
                        channels=output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val hz=output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        require(hz in 8000..96000 && channels in 1..8)
                        if(output.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            require(output.getInteger(MediaFormat.KEY_PCM_ENCODING)==AudioFormat.ENCODING_PCM_16BIT)
                        if(rate!=hz) {
                            require(count==0)
                            rate=hz
                            result=ShortArray(14*rate)
                        }
                    } else if(index>=0) {
                        try {
                            if(info.size>0) {
                                val pcm=checkNotNull(decoder.getOutputBuffer(index))
                                pcm.position(info.offset)
                                pcm.limit(info.offset+info.size)
                                val samples=pcm.order(ByteOrder.nativeOrder()).asShortBuffer()
                                while(samples.remaining()>=channels && count<result.size) {
                                    var sum=0
                                    repeat(channels) { sum+=samples.get().toInt() }
                                    result[count++]=(sum/channels).toShort()
                                }
                            }
                        } finally { decoder.releaseOutputBuffer(index,false) }
                        if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) break
                    }
                }
                return Excerpt(result.copyOf(count),rate)
            } finally { decoder.release() }
        } finally { extractor.release() }
    }
}
