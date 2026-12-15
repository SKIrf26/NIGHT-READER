package app.nightowl.gen

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-bit mono PCM read from a WAV file written by a voice engine. */
class Pcm(val rate: Int, val samples: ShortArray)

object Wav {
    fun read(f: File): Pcm {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        if (b.limit() < 44 || String(b.array(), 0, 4) != "RIFF") throw IOException("Not a WAV file")
        var pos = 12
        var rate = 22050; var ch = 1; var bits = 16; var fmt = 1
        var dataAt = -1; var dataLen = 0
        while (pos + 8 <= b.limit()) {
            val id = String(b.array(), pos, 4)
            val len = b.getInt(pos + 4)
            if (id == "fmt ") {
                fmt = b.getShort(pos + 8).toInt(); ch = b.getShort(pos + 10).toInt()
                rate = b.getInt(pos + 12); bits = b.getShort(pos + 22).toInt()
            } else if (id == "data") {
                dataAt = pos + 8
                dataLen = if (len <= 0 || dataAt + len > b.limit()) b.limit() - dataAt else len
                break
            }
            pos += 8 + len + (len and 1)
            if (len < 0) break
        }
        if (dataAt < 0) throw IOException("WAV has no audio")
        val isFloat = fmt == 3 || (fmt == -2 && bits == 32)
        if (fmt != 1 && fmt != -2 && fmt != 3) throw IOException("This voice makes audio Night Reader can't record (WAV type $fmt)")
        val bytesPer = (bits / 8).coerceAtLeast(1) * ch.coerceAtLeast(1)
        val frames = dataLen / bytesPer
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until ch) {
                val o = dataAt + i * bytesPer + c * (bits / 8)
                sum += when {
                    isFloat -> (b.getFloat(o).coerceIn(-1f, 1f) * 32767).toInt()
                    bits == 8 -> ((b.get(o).toInt() and 0xFF) - 128) shl 8
                    bits == 24 -> (b.get(o + 1).toInt() and 0xFF) or (b.get(o + 2).toInt() shl 8)
                    bits == 32 -> b.getInt(o) shr 16
                    else -> b.getShort(o).toInt()
                }
            }
            out[i] = (sum / ch).toShort()
        }
        return Pcm(rate, out)
    }

    /** Drops near-silent samples at both ends (engines pad differently); we add our own pauses. */
    fun trim(s: ShortArray, rate: Int): ShortArray {
        val thr = 300
        var a = 0; var z = s.size - 1
        while (a < s.size && kotlin.math.abs(s[a].toInt()) < thr) a++
        while (z > a && kotlin.math.abs(s[z].toInt()) < thr) z--
        if (a >= z) return ShortArray(0)
        val keep = rate / 40 // 25 ms
        return s.copyOfRange((a - keep).coerceAtLeast(0), (z + keep).coerceAtMost(s.size - 1) + 1)
    }
}

/** Encodes mono PCM to an AAC .m4a file (about 22 MB per hour of speech). */
class AacWriter(private val file: File, val rate: Int) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var started = false
    private val info = MediaCodec.BufferInfo()
    var samples = 0L; private set
    val ms get() = samples * 1000 / rate

    init {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1)
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        f.setInteger(MediaFormat.KEY_BIT_RATE, 48_000)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun silence(ms: Int) = write(ShortArray(rate * ms / 1000))

    fun write(pcm: ShortArray) {
        var i = 0
        while (i < pcm.size) {
            val ii = codec.dequeueInputBuffer(10_000)
            if (ii < 0) { drain(false); continue }
            val buf = codec.getInputBuffer(ii)!!
            buf.clear()
            val n = minOf((buf.capacity() / 2), pcm.size - i, 4096)
            val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.nativeOrder())
            bb.asShortBuffer().put(pcm, i, n)
            buf.put(bb)
            codec.queueInputBuffer(ii, 0, n * 2, samples * 1_000_000 / rate, 0)
            samples += n; i += n
            drain(false)
        }
    }

    private fun drain(end: Boolean) {
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                oi == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!end) return }
                oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true }
                oi >= 0 -> {
                    val out = codec.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        muxer.writeSampleData(track, out, info)
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    fun finish() {
        try {
            var ii = -1
            while (ii < 0) { ii = codec.dequeueInputBuffer(10_000); if (ii < 0) drain(false) }
            codec.queueInputBuffer(ii, 0, 0, samples * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } finally {
            runCatching { codec.stop() }; runCatching { codec.release() }
            runCatching { if (started) muxer.stop() }; runCatching { muxer.release() }
        }
    }

    fun abort() {
        runCatching { codec.stop() }; runCatching { codec.release() }
        runCatching { if (started) muxer.stop() }; runCatching { muxer.release() }
        file.delete()
    }
}
