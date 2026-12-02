package com.yo.dibujo

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import java.io.File

/** Graba del micrófono a un .m4a (AAC) en la caché de la app. */
class AudioRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    fun start() {
        val f = File(context.cacheDir, "grabacion_${System.currentTimeMillis()}.m4a")
        file = f
        recorder = MediaRecorder(context).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(128_000)
            setAudioSamplingRate(44_100)
            setOutputFile(f.absolutePath)
            prepare()
            start()
        }
    }

    /** Detiene la grabación. Devuelve null si falló (p. ej. se detuvo demasiado pronto). */
    fun stop(): Uri? {
        val r = recorder ?: return null
        recorder = null
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        return if (ok) file?.let { Uri.fromFile(it) } else null
    }
}
