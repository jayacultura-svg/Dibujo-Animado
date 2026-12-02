package com.yo.dibujo

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Convierte cualquier audio (mp3, m4a, wav, ogg...) a AAC dentro de un .m4a,
 * recortado a [maxUs] microsegundos. El MP4 solo admite AAC, por eso se re-codifica.
 */
object AudioTranscoder {
    private const val AAC = "audio/mp4a-latm"

    fun transcodeToAac(context: Context, uri: Uri, out: File, maxUs: Long) {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        val trackIdx = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("El archivo no contiene audio")
        ex.selectTrack(trackIdx)
        val inFormat = ex.getTrackFormat(trackIdx)

        val dec = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(inFormat, null, null, 0)
        dec.start()

        var enc: MediaCodec? = null
        var mux: MediaMuxer? = null
        var track = -1
        var channels = 2
        var sampleRate = 44100
        var fedBytes = 0L
        val dInfo = MediaCodec.BufferInfo()
        val eInfo = MediaCodec.BufferInfo()

        fun ptsUs() = fedBytes * 1_000_000L / (2L * channels * sampleRate)

        fun ensureEncoder(f: MediaFormat) {
            if (enc != null) return
            sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val ef = MediaFormat.createAudioFormat(AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            }
            enc = MediaCodec.createEncoderByType(AAC).also {
                it.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
            mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        /** Vacía el codificador. Devuelve true si llegó al final del stream. */
        fun drainEnc(timeoutUs: Long): Boolean {
            val e = enc ?: return false
            while (true) {
                val i = e.dequeueOutputBuffer(eInfo, timeoutUs)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = mux!!.addTrack(e.outputFormat)
                        mux!!.start()
                    }
                    i >= 0 -> {
                        val b = e.getOutputBuffer(i)!!
                        if (eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) eInfo.size = 0
                        if (eInfo.size > 0 && track >= 0) {
                            b.position(eInfo.offset)
                            b.limit(eInfo.offset + eInfo.size)
                            mux!!.writeSampleData(track, b, eInfo)
                        }
                        e.releaseOutputBuffer(i, false)
                        if (eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                    }
                }
            }
        }

        /** Envía PCM al codificador en trozos. Devuelve true si se alcanzó [maxUs]. */
        fun feed(buf: ByteBuffer): Boolean {
            val e = enc!!
            while (buf.hasRemaining()) {
                if (ptsUs() >= maxUs) return true
                val i = e.dequeueInputBuffer(5_000)
                if (i < 0) { drainEnc(0); continue }
                val ib = e.getInputBuffer(i)!!
                ib.clear()
                val n = min(ib.remaining(), buf.remaining())
                val oldLimit = buf.limit()
                buf.limit(buf.position() + n)
                ib.put(buf)
                buf.limit(oldLimit)
                e.queueInputBuffer(i, 0, n, ptsUs(), 0)
                fedBytes += n
                drainEnc(0)
            }
            return false
        }

        try {
            var extractorDone = false
            var decoderDone = false
            var limitReached = false
            while (!decoderDone && !limitReached) {
                if (!extractorDone) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val b = dec.getInputBuffer(i)!!
                        val n = ex.readSampleData(b, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(dInfo, 5_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> ensureEncoder(dec.outputFormat)
                    o >= 0 -> {
                        ensureEncoder(dec.outputFormat)
                        val b = dec.getOutputBuffer(o)!!
                        b.position(dInfo.offset)
                        b.limit(dInfo.offset + dInfo.size)
                        if (dInfo.size > 0) limitReached = feed(b)
                        dec.releaseOutputBuffer(o, false)
                        if (dInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                    }
                }
            }

            val e = enc ?: error("No se pudo decodificar el audio")
            var eosSent = false
            while (!eosSent) {
                val i = e.dequeueInputBuffer(5_000)
                if (i >= 0) {
                    e.queueInputBuffer(i, 0, 0, ptsUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosSent = true
                } else drainEnc(0)
            }
            while (!drainEnc(10_000)) { /* esperar al final */ }
        } finally {
            runCatching { ex.release() }
            runCatching { dec.stop() }
            dec.release()
            runCatching { enc?.stop() }
            enc?.release()
            runCatching { if (track >= 0) mux?.stop() }
            runCatching { mux?.release() }
        }
    }
}
