package com.yo.dibujo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color

/** Un trazo guardado como vector (puntos), para poder animarlo/escalarlo después. */
class Stroke(
    val color: Color,
    val width: Float,
    val eraser: Boolean = false,
) {
    val points = mutableStateListOf<Offset>()
}

/** Un fotograma = lista de trazos. */
class Frame {
    val strokes = mutableStateListOf<Stroke>()
    val redo = mutableStateListOf<Stroke>()
}

class Project {
    val frames = mutableStateListOf(Frame())
    var current by mutableIntStateOf(0)
    var fps by mutableIntStateOf(8)
    var playing by mutableStateOf(false)

    /** Audio de fondo (archivo o grabación) que se mezcla al exportar. */
    var audioUri by mutableStateOf<android.net.Uri?>(null)
    var audioName by mutableStateOf<String?>(null)

    /** Tamaño del lienzo en píxeles; lo usa el exportador para escalar el video. */
    var canvasW = 0
    var canvasH = 0

    val frame get() = frames[current]

    fun addFrame(copy: Boolean = false) {
        val f = Frame()
        if (copy) frame.strokes.forEach { f.strokes.add(it) }
        frames.add(current + 1, f)
        current += 1
    }

    fun deleteFrame() {
        if (frames.size == 1) { frame.strokes.clear(); return }
        frames.removeAt(current)
        current = current.coerceAtMost(frames.size - 1)
    }

    fun undo() {
        if (frame.strokes.isNotEmpty()) frame.redo.add(frame.strokes.removeAt(frame.strokes.lastIndex))
    }

    fun redo() {
        if (frame.redo.isNotEmpty()) frame.strokes.add(frame.redo.removeAt(frame.redo.lastIndex))
    }
}
