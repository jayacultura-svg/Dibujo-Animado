package com.yo.dibujo

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.graphics.toArgb
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Exporta el proyecto a MP4 (H.264). Cada fotograma dura 1/fps segundos.
 * Devuelve la Uri del video guardado en Movies/DibujoAnimado.
 *
 * Debe llamarse fuera del hilo principal.
 */
object Exporter {
    private const val MIME = "video/avc"
    private const val LONG_SIDE = 1280

    fun export(
        context: Context,
        project: Project,
        onProgress: (Float) -> Unit = {},
    ): Uri {
        val srcW = max(project.canvasW, 16)
        val srcH = max(project.canvasH, 16)
        val scale = LONG_SIDE.toFloat() / max(srcW, srcH)
        // El codec exige dimensiones pares; usamos múltiplos de 16 para mayor compatibilidad.
        val outW = max(16, ((srcW * scale).roundToInt() / 16) * 16)
        val outH = max(16, ((srcH * scale).roundToInt() / 16) * 16)
        val fps = project.fps

        val usPerFrame = 1_000_000L / fps

        // Audio: se convierte a AAC y se recorta a la duración del video antes de empezar.
        val audioFile = project.audioUri?.let { u ->
            File(context.cacheDir, "audio_${System.currentTimeMillis()}.m4a").also {
                AudioTranscoder.transcodeToAac(context, u, it, (project.frames.size + 1) * usPerFrame)
            }
        }
        val audioEx = audioFile?.let { f ->
            MediaExtractor().apply { setDataSource(f.absolutePath); selectTrack(0) }
        }
        val audioFormat = audioEx?.getTrackFormat(0)
        var audioTrack = -1

        val tmp = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val format = MediaFormat.createVideoFormat(MIME, outW, outH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MIME)
        val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()

        fun drain(endOfStream: Boolean) {
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        if (audioFormat != null) audioTrack = muxer.addTrack(audioFormat)
                        muxer.start()
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        fun nextInput(): Int {
            while (true) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) return i
                drain(false)
            }
        }

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(outW * outH)
            val n = project.frames.size

            // El último fotograma se envía dos veces para que tenga duración propia en el MP4.
            for (i in 0..n) {
                val frame = project.frames[minOf(i, n - 1)]
                renderFrame(frame, bmp, scale)
                bmp.getPixels(pixels, 0, outW, 0, 0, outW, outH)

                val idx = nextInput()
                fillYuv(codec.getInputImage(idx)!!, pixels, outW, outH)
                codec.queueInputBuffer(idx, 0, outW * outH * 3 / 2, i * usPerFrame, 0)
                drain(false)
                onProgress((i + 1f) / (n + 1))
            }

            val eos = nextInput()
            codec.queueInputBuffer(eos, 0, 0, (n + 1) * usPerFrame, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)

            // El video ya arrancó el muxer; ahora se copian las muestras de audio.
            if (audioEx != null && audioTrack >= 0) {
                val buf = java.nio.ByteBuffer.allocate(256 * 1024)
                val ai = MediaCodec.BufferInfo()
                while (true) {
                    val size = audioEx.readSampleData(buf, 0)
                    if (size < 0) break
                    ai.set(0, size, audioEx.sampleTime, audioEx.sampleFlags)
                    muxer.writeSampleData(audioTrack, buf, ai)
                    audioEx.advance()
                }
            }
        } finally {
            runCatching { audioEx?.release() }
            audioFile?.delete()
            runCatching { codec.stop() }
            codec.release()
            runCatching { if (track >= 0) muxer.stop() }
            muxer.release()
        }

        val uri = saveToGallery(context, tmp)
        tmp.delete()
        return uri
    }

    private fun saveToGallery(context: Context, file: File): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "animacion_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DibujoAnimado")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("No se pudo crear el archivo en la galería")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    // ---------- Render de un fotograma a Bitmap ----------

    private fun renderFrame(frame: Frame, bmp: Bitmap, scale: Float) {
        val canvas = Canvas(bmp)
        canvas.drawColor(AColor.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        for (s in frame.strokes) {
            val pts = s.points
            if (pts.isEmpty()) continue
            paint.color = s.color.toArgb()
            paint.strokeWidth = s.width * scale
            if (pts.size == 1) {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(pts[0].x * scale, pts[0].y * scale, s.width * scale / 2f, paint)
                paint.style = Paint.Style.STROKE
                continue
            }
            val path = Path()
            path.moveTo(pts[0].x * scale, pts[0].y * scale)
            for (i in 1 until pts.size) {
                val mx = (pts[i - 1].x + pts[i].x) / 2f * scale
                val my = (pts[i - 1].y + pts[i].y) / 2f * scale
                path.quadTo(pts[i - 1].x * scale, pts[i - 1].y * scale, mx, my)
            }
            path.lineTo(pts.last().x * scale, pts.last().y * scale)
            canvas.drawPath(path, paint)
        }
    }

    // ---------- ARGB -> YUV420 (BT.601, rango limitado) ----------

    private fun fillYuv(image: android.media.Image, px: IntArray, w: Int, h: Int) {
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val yBuf = yP.buffer
        val uBuf = uP.buffer
        val vBuf = vP.buffer

        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = px[y * w + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val yy = 16 + ((66 * r + 129 * g + 25 * b + 128) shr 8)
                yBuf.put(y * yP.rowStride + x * yP.pixelStride, yy.toByte())
            }
        }
        for (y in 0 until h / 2) {
            for (x in 0 until w / 2) {
                var r = 0; var g = 0; var b = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val c = px[(y * 2 + dy) * w + x * 2 + dx]
                    r += (c shr 16) and 0xFF
                    g += (c shr 8) and 0xFF
                    b += c and 0xFF
                }
                r /= 4; g /= 4; b /= 4
                val u = 128 + ((-38 * r - 74 * g + 112 * b + 128) shr 8)
                val v = 128 + ((112 * r - 94 * g - 18 * b + 128) shr 8)
                uBuf.put(y * uP.rowStride + x * uP.pixelStride, u.coerceIn(0, 255).toByte())
                vBuf.put(y * vP.rowStride + x * vP.pixelStride, v.coerceIn(0, 255).toByte())
            }
        }
    }
}
