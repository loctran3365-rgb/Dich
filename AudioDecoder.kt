package com.example.whispersrt

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

object AudioDecoder {

    private class Pcm {
        var data = ShortArray(1 shl 20)
        var n = 0
        fun add(v: Short) {
            if (n == data.size) data = data.copyOf(n * 2)
            data[n++] = v
        }
        fun result(): ShortArray = data.copyOf(n)
    }

    /** Giai ma am thanh cua video/audio thanh PCM 16 kHz mono 16-bit. */
    fun decode(
        ctx: Context, uri: Uri,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ): ShortArray {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        var track = -1
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) { track = i; break }
        }
        require(track >= 0) { "Khong tim thay luong am thanh trong tep" }
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val durationUs =
            if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

        var inRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var isFloat = false

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val out = Pcm()
        var sum = 0.0
        var cnt = 0
        var inIndex = 0L   // chi so mau mono dau vao
        var outIndex = 0L  // chi so mau dau ra (16 kHz)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var lastPct = -1

        try {
            while (!outputDone) {
                if (isCancelled()) break
                if (!inputDone) {
                    val idx = codec.dequeueInputBuffer(10000)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx)!!
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(idx, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10000)
                if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    buf.order(ByteOrder.nativeOrder())
                    val ratio = inRate / 16000.0
                    if (isFloat) {
                        val fb = buf.asFloatBuffer()
                        val frames = fb.remaining() / ch
                        for (f in 0 until frames) {
                            var m = 0f
                            for (c in 0 until ch) m += fb.get()
                            m /= ch
                            sum += m; cnt++; inIndex++
                            if (inIndex >= (outIndex + 1) * ratio) {
                                val v = (sum / cnt * 32767.0).toInt().coerceIn(-32768, 32767)
                                out.add(v.toShort()); outIndex++; sum = 0.0; cnt = 0
                            }
                        }
                    } else {
                        val sb = buf.asShortBuffer()
                        val frames = sb.remaining() / ch
                        for (f in 0 until frames) {
                            var m = 0
                            for (c in 0 until ch) m += sb.get().toInt()
                            m /= ch
                            sum += m; cnt++; inIndex++
                            if (inIndex >= (outIndex + 1) * ratio) {
                                val v = (sum / cnt).toInt().coerceIn(-32768, 32767)
                                out.add(v.toShort()); outIndex++; sum = 0.0; cnt = 0
                            }
                        }
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (durationUs > 0) {
                        val pct = (info.presentationTimeUs * 100 / durationUs).toInt().coerceIn(0, 100)
                        if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    inRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            ex.release()
        }
        return out.result()
    }
}
