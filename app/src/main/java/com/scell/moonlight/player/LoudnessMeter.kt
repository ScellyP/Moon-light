package com.scell.moonlight.player

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteOrder

/**
 * Measures a song's integrated loudness (ITU-R BS.1770 / EBU R128) by decoding it to PCM in chunks.
 * Nothing is written and the file is not changed. Returns null if the file cannot be decoded.
 */
object LoudnessMeter {

    class Result(val lufs: Double, val peakDb: Double)

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var z1 = 0.0; var z2 = 0.0
        inline fun run(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private fun shelf(fs: Double): Biquad {
        val f0 = 1681.974450955533; val g = 3.999843853973347; val q = 0.7071752369554196
        val k = Math.tan(Math.PI * f0 / fs)
        val vh = Math.pow(10.0, g / 20.0)
        val vb = Math.pow(vh, 0.4996667741545416)
        val a0 = 1.0 + k / q + k * k
        return Biquad((vh + vb * k / q + k * k) / a0, 2.0 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0,
            2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0)
    }

    private fun highpass(fs: Double): Biquad {
        val f0 = 38.13547087602444; val q = 0.5003270373238773
        val k = Math.tan(Math.PI * f0 / fs)
        val a0 = 1.0 + k / q + k * k
        return Biquad(1.0, -2.0, 1.0, 2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0)
    }

    /** Estimates the true peak: the highest sample, and the values between samples (cubic interpolation) near the top. */
    private class TruePeak {
        var peak = 0.0
        private var a = 0.0; private var b = 0.0; private var c = 0.0; private var d = 0.0
        fun push(x: Double) {
            a = b; b = c; c = d; d = x
            val m = Math.max(Math.abs(b), Math.abs(c))
            if (m > peak) peak = m
            if (m > 0.5) {
                var t = 0.25
                while (t < 1.0) {
                    val v = 0.5 * (2 * b + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (-a + 3 * b - 3 * c + d) * t * t * t)
                    val av = Math.abs(v); if (av > peak) peak = av
                    t += 0.25
                }
            }
        }
    }

    fun measure(path: String, active: () -> Boolean = { true }): Result? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(path)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { idx = i; fmt = f; break }
            }
            if (idx < 0 || fmt == null) return null
            ex.selectTrack(idx)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()

            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var rate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var float = false
            var f1: Array<Biquad> = emptyArray(); var f2: Array<Biquad> = emptyArray()
            var weights = DoubleArray(0)
            var sub = 0                      // samples per 100 ms sub-block
            var subCount = 0
            var subSum = 0.0
            val last4 = DoubleArray(4); var filled = 0; var head = 0
            val blocks = ArrayList<Double>()
            var peak = 0.0

            fun setup() {
                f1 = Array(channels) { shelf(rate.toDouble()) }
                f2 = Array(channels) { highpass(rate.toDouble()) }
                weights = DoubleArray(channels) { c -> if (channels >= 6 && c == 3) 0.0 else if (channels >= 6 && c >= 4) 1.41 else 1.0 }
                sub = rate / 10
            }
            setup()

            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var tp = Array(channels) { TruePeak() }

            // One sample frame (all channels) has been filtered: add it to the current 100 ms sub-block.
            fun endFrame(e: Double) {
                subSum += e
                if (++subCount >= sub) {
                    last4[head] = subSum / sub; head = (head + 1) and 3; if (filled < 4) filled++
                    if (filled == 4) blocks.add((last4[0] + last4[1] + last4[2] + last4[3]) / 4.0)
                    subSum = 0.0; subCount = 0
                }
            }

            while (!outDone) {
                if (!active()) return null
                var fed = false
                while (!inDone) {                                   // hand the decoder as much input as it will take
                    val i = codec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val buf = codec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                    else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    fed = true
                }
                val o = codec.dequeueOutputBuffer(info, if (fed) 0 else 4_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    float = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) && nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == 4
                    setup(); tp = Array(channels) { TruePeak() }
                } else if (o >= 0) {
                    if (info.size > 0) {
                        val bb = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                        bb.position(info.offset); bb.limit(info.offset + info.size)
                        val frames = info.size / (channels * (if (float) 4 else 2))
                        val fb = if (float) bb.asFloatBuffer() else null
                        val sb = if (float) null else bb.asShortBuffer()
                        for (n in 0 until frames) {
                            var e = 0.0
                            for (c in 0 until channels) {
                                val x = if (fb != null) fb.get().toDouble() else sb!!.get() / 32768.0
                                tp[c].push(x)
                                e += weights[c] * f2[c].run(f1[c].run(x)).let { it * it }
                            }
                            endFrame(e)
                        }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    codec.releaseOutputBuffer(o, false)
                }
            }
            for (t in tp) if (t.peak > peak) peak = t.peak
            if (blocks.isEmpty()) return null
            val absGate = Math.pow(10.0, (-70.0 + 0.691) / 10.0)
            var sum = 0.0; var n = 0
            for (b in blocks) if (b > absGate) { sum += b; n++ }
            if (n == 0) return null
            val relGate = (sum / n) / 10.0                       // 10 LU below
            sum = 0.0; n = 0
            for (b in blocks) if (b > absGate && b > relGate) { sum += b; n++ }
            if (n == 0) return null
            val lufs = -0.691 + 10.0 * Math.log10(sum / n)
            val peakDb = if (peak > 0.0) 20.0 * Math.log10(peak) else -120.0
            return Result(lufs, peakDb)
        } catch (e: Exception) {
            return null
        } finally {
            try { codec?.stop() } catch (e: Exception) {}
            try { codec?.release() } catch (e: Exception) {}
            try { ex.release() } catch (e: Exception) {}
        }
    }
}
