package app.nightowl.pair

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.nightowl.core.playback.StreamingDataSource
import java.io.IOException
import java.nio.ByteOrder

/** Decodes a few seconds of an audio file to 16 kHz mono 16-bit PCM for speech recognition. */
object AudioSnippet {
    const val RATE = 16_000

    fun decode(context: Context, uri: String, startMs: Long, lengthMs: Long): ShortArray {
        val ex = MediaExtractor()
        try {
            when {
                StreamingDataSource.isCloud(uri) -> {
                    val url = StreamingDataSource.resolver?.invoke(Uri.parse(uri)) ?: throw IOException("Connect Dropbox first")
                    ex.setDataSource(url)
                }
                uri.startsWith("file:") -> ex.setDataSource(Uri.parse(uri).path!!)
                else -> ex.setDataSource(context, Uri.parse(uri), null)
            }
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio in this file")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            var inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val out = ShortArrayBuilder((lengthMs * RATE / 1000).toInt() + RATE)
            val info = MediaCodec.BufferInfo()
            val endUs = (startMs + lengthMs) * 1000
            val startUs = startMs * 1000
            var inputDone = false
            var pos = 0.0 // resampler position in input frames
            var carry: ShortArray? = null
            try {
                loop@ while (true) {
                    if (!inputDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0 || ex.sampleTime > endUs + 500_000) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                            } else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            inRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        oi >= 0 -> {
                            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            if (info.size > 0 && info.presentationTimeUs + 100_000 >= startUs) {
                                val bb = codec.getOutputBuffer(oi)!!.order(ByteOrder.nativeOrder())
                                bb.position(info.offset); bb.limit(info.offset + info.size)
                                val sb = bb.asShortBuffer()
                                val frames = sb.remaining() / channels
                                // skip the part before startMs inside the first buffer
                                var skip = 0
                                if (info.presentationTimeUs < startUs) skip = ((startUs - info.presentationTimeUs) * inRate / 1_000_000).toInt().coerceIn(0, frames)
                                val mono = ShortArray(frames - skip)
                                for (f in skip until frames) {
                                    var sum = 0
                                    for (c in 0 until channels) sum += sb.get(f * channels + c)
                                    mono[f - skip] = (sum / channels).toShort()
                                }
                                // linear resample to 16 kHz, carrying the last sample over buffer edges
                                val src = carry?.let { it + mono } ?: mono
                                val step = inRate.toDouble() / RATE
                                while (pos + 1 < src.size) {
                                    val i = pos.toInt(); val t = pos - i
                                    out.add((src[i] * (1 - t) + src[i + 1] * t).toInt().toShort())
                                    pos += step
                                }
                                val keepFrom = pos.toInt().coerceAtMost(src.size - 1)
                                carry = src.copyOfRange(keepFrom, src.size)
                                pos -= keepFrom
                            }
                            codec.releaseOutputBuffer(oi, false)
                            if (eos || out.size >= lengthMs * RATE / 1000 || info.presentationTimeUs > endUs) break@loop
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }; runCatching { codec.release() }
            }
            return out.toArray()
        } finally {
            ex.release()
        }
    }

    private class ShortArrayBuilder(cap: Int) {
        private var a = ShortArray(cap.coerceAtLeast(1024))
        var size = 0; private set
        fun add(v: Short) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
        fun toArray() = a.copyOf(size)
    }
}
