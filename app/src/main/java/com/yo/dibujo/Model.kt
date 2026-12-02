package com.yo.dibujo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Un trazo guardado como vector (puntos), para poder animarlo/escalarlo después. */
class Stroke(
    val color: Color,
    val width: Float,
    val eraser: Boolean = false,
) {
    val points = mutableStateListOf<Offset>()
}

/** Movimientos que se pueden aplicar al dibujo de un cuadro. */
enum class Motion(val label: String) {
    NONE("Ninguno"),
    BOUNCE("Rebotar"),
    SPIN("Girar"),
    PULSE("Latir"),
    CROSS("Cruzar"),
    SHAKE("Temblar"),
    SWAY("Balancear"),
    GROW("Crecer"),
    DRAW("Dibujarse"),
    FLOAT("Flotar"),
}

/** Un fotograma = lista de trazos + un movimiento opcional que dura [seconds]. */
class Frame {
    val strokes = mutableStateListOf<Stroke>()
    val redo = mutableStateListOf<Stroke>()
    var motion by mutableStateOf(Motion.NONE)
    var seconds by mutableFloatStateOf(2f)

    /** Rectángulo que ocupa el dibujo (sin contar borrador). Si está vacío, todo el lienzo. */
    fun bounds(w: Float, h: Float): Rect {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (s in strokes) {
            if (s.eraser) continue
            for (p in s.points) {
                minX = min(minX, p.x); maxX = max(maxX, p.x)
                minY = min(minY, p.y); maxY = max(maxY, p.y)
            }
        }
        return if (minX > maxX) Rect(0f, 0f, w, h) else Rect(minX, minY, maxX, maxY)
    }

    /** Trazos a dibujar con cuántos puntos de cada uno; [reveal] < 1 muestra solo una parte. */
    fun visible(reveal: Float): List<Pair<Stroke, Int>> {
        if (reveal >= 1f) return strokes.map { it to it.points.size }
        var left = (reveal * strokes.sumOf { it.points.size }).roundToInt()
        val out = ArrayList<Pair<Stroke, Int>>()
        for (s in strokes) {
            if (left <= 0) break
            val n = min(left, s.points.size)
            out.add(s to n)
            left -= n
        }
        return out
    }
}

/** Transformación aplicada al dibujo en un instante. */
class Pose(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val rot: Float = 0f,
    val scale: Float = 1f,
    val reveal: Float = 1f,
)

/** Un instante de la animación: un cuadro con su progreso [p] de 0 a 1. */
class Step(val frame: Frame, val p: Float) {

    fun pose(w: Float, h: Float): Pose {
        val tau = (2 * PI).toFloat()
        val pi = PI.toFloat()
        return when (frame.motion) {
            Motion.NONE -> Pose()
            Motion.BOUNCE -> Pose(dy = -abs(sin(pi * 3 * p)) * h * 0.15f)
            Motion.SPIN -> Pose(rot = 360f * p)
            Motion.PULSE -> Pose(scale = 1f + 0.2f * sin(tau * 3 * p))
            Motion.CROSS -> {
                val b = frame.bounds(w, h)
                // Empieza completamente fuera por la izquierda y sale por la derecha.
                Pose(
                    dx = -b.right + p * (w - b.left + b.right),
                    dy = -abs(sin(tau * 4 * p)) * h * 0.02f,
                )
            }
            Motion.SHAKE -> Pose(dx = sin(tau * 12 * p) * w * 0.015f, dy = cos(tau * 15 * p) * h * 0.008f)
            Motion.SWAY -> Pose(rot = 10f * sin(tau * 2 * p))
            Motion.GROW -> Pose(scale = easeOutBack(min(1f, p / 0.4f)))
            Motion.DRAW -> Pose(reveal = min(1f, p / 0.8f))
            Motion.FLOAT -> Pose(dy = sin(tau * 1.5f * p) * h * 0.03f, rot = 3f * sin(tau * 1.5f * p))
        }
    }

    private fun easeOutBack(x: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val t = x - 1f
        return 1f + c3 * t * t * t + c1 * t * t
    }
}

class Project {
    val frames = mutableStateListOf(Frame())
    var current by mutableIntStateOf(0)
    var fps by mutableIntStateOf(8)
    var playing by mutableStateOf(false)

    /** Paso que se está mostrando durante la reproducción (null cuando no se reproduce). */
    var shown by mutableStateOf<Step?>(null)

    /** Audio de fondo (archivo o grabación) que se mezcla al exportar. */
    var audioUri by mutableStateOf<android.net.Uri?>(null)
    var audioName by mutableStateOf<String?>(null)

    /** Tamaño del lienzo en píxeles; lo usa el exportador para escalar el video. */
    var canvasW = 0
    var canvasH = 0

    val frame get() = frames[current]

    private fun stepCount(f: Frame): Int =
        if (f.motion == Motion.NONE) 1 else max(2, (f.seconds * fps).roundToInt())

    /** La animación completa: un cuadro sin movimiento = 1 paso; con movimiento = varios. */
    fun steps(): List<Step> = frames.flatMap { f ->
        val n = stepCount(f)
        if (f.motion == Motion.NONE) listOf(Step(f, 0f))
        else (0 until n).map { Step(f, it / (n - 1f)) }
    }

    fun firstStepOf(frameIndex: Int): Int = frames.take(frameIndex).sumOf { stepCount(it) }

    fun addFrame(copy: Boolean = false) {
        val f = Frame()
        if (copy) frame.strokes.forEach { f.strokes.add(it) }
        frames.add(current + 1, f)
        current += 1
    }

    fun deleteFrame() {
        if (frames.size == 1) { frame.strokes.clear(); frame.motion = Motion.NONE; return }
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
