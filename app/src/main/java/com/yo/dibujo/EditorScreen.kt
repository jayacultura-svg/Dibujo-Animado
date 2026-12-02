package com.yo.dibujo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val palette = listOf(
    Color.Black, Color(0xFFE53935), Color(0xFFFB8C00), Color(0xFFFDD835),
    Color(0xFF43A047), Color(0xFF1E88E5), Color(0xFF8E24AA), Color.White,
)

@Composable
fun EditorScreen() {
    val project = remember { Project() }
    var color by remember { mutableStateOf(Color.Black) }
    var width by remember { mutableFloatStateOf(8f) }
    var eraser by remember { mutableStateOf(false) }
    var onion by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // --- Audio: subir archivo o grabar ---
    val recorder = remember { AudioRecorder(context) }
    var recording by remember { mutableStateOf(false) }

    fun startRecording() {
        runCatching { recorder.start() }
            .onSuccess {
                recording = true
                // La animación se reproduce desde el inicio para narrar a su ritmo.
                project.current = 0
                project.playing = true
            }
            .onFailure { Toast.makeText(context, "No se pudo grabar: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    fun stopRecording() {
        recording = false
        project.playing = false
        val uri = recorder.stop()
        if (uri != null) {
            project.audioUri = uri
            project.audioName = "Grabación"
        } else {
            Toast.makeText(context, "La grabación es muy corta", Toast.LENGTH_SHORT).show()
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
        else Toast.makeText(context, "Necesito permiso del micrófono para grabar", Toast.LENGTH_LONG).show()
    }

    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            project.audioUri = uri
            project.audioName = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && col >= 0) c.getString(col) else null
            } ?: "Audio"
        }
    }

    if (exporting) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text("Exportando video…") },
            text = { LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()) },
        )
    }

    // Reproducción: recorre los pasos de la animación (cuadros y movimientos) según los FPS.
    LaunchedEffect(project.playing, project.fps) {
        if (!project.playing) return@LaunchedEffect
        try {
            val list = project.steps()
            var i = project.firstStepOf(project.current)
            while (project.playing && list.isNotEmpty()) {
                val s = list[i % list.size]
                project.shown = s
                project.current = project.frames.indexOf(s.frame).coerceAtLeast(0)
                delay(1000L / project.fps)
                i++
            }
        } finally {
            project.shown = null
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFEEEEEE)).statusBarsPadding()) {
        // --- Barra superior: acciones ---
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { project.undo() }) { Icon(Icons.Default.Undo, "Deshacer") }
            IconButton(onClick = { project.redo() }) { Icon(Icons.Default.Redo, "Rehacer") }
            IconButton(onClick = { eraser = !eraser }) {
                Icon(
                    Icons.Default.AutoFixNormal, "Borrador",
                    tint = if (eraser) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                )
            }
            IconButton(onClick = { onion = !onion }) {
                Icon(
                    Icons.Default.Layers, "Papel cebolla",
                    tint = if (onion) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { project.deleteFrame() }) { Icon(Icons.Default.Delete, "Borrar cuadro") }
            IconButton(
                enabled = !exporting,
                onClick = {
                    project.playing = false
                    exporting = true
                    progress = 0f
                    scope.launch {
                        val result = withContext(Dispatchers.Default) {
                            runCatching { Exporter.export(context, project) { progress = it } }
                        }
                        exporting = false
                        val msg = result.fold(
                            { "Video guardado en Películas/DibujoAnimado" },
                            { "Error al exportar: ${it.message}" },
                        )
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                },
            ) { Icon(Icons.Default.Movie, "Exportar MP4") }
        }

        // --- Lienzo ---
        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp).background(Color.White)) {
            DrawingCanvas(project, color, width, eraser, onion)
        }

        // --- Colores y grosor ---
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            palette.forEach { c ->
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(c)
                        .border(
                            if (c == color && !eraser) 3.dp else 1.dp,
                            if (c == color && !eraser) MaterialTheme.colorScheme.primary else Color.Gray,
                            CircleShape,
                        )
                        .clickable { color = c; eraser = false },
                )
            }
        }
        Slider(
            value = width, onValueChange = { width = it }, valueRange = 2f..40f,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        // --- Línea de tiempo y reproducción ---
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { project.playing = false; project.current = (project.current - 1).coerceAtLeast(0) }) {
                Icon(Icons.Default.SkipPrevious, "Anterior")
            }
            IconButton(onClick = { project.playing = !project.playing }) {
                Icon(if (project.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Reproducir")
            }
            IconButton(onClick = {
                project.playing = false
                project.current = (project.current + 1).coerceAtMost(project.frames.size - 1)
            }) { Icon(Icons.Default.SkipNext, "Siguiente") }
            Text("${project.current + 1}/${project.frames.size}", Modifier.padding(horizontal = 8.dp))
            Spacer(Modifier.weight(1f))
            Text("${project.fps} FPS")
            Slider(
                value = project.fps.toFloat(), onValueChange = { project.fps = it.toInt() },
                valueRange = 1f..24f, modifier = Modifier.width(110.dp).padding(horizontal = 4.dp),
            )
            IconButton(onClick = { project.playing = false; project.addFrame() }) {
                Icon(Icons.Default.AddBox, "Nuevo cuadro")
            }
            IconButton(onClick = { project.playing = false; project.addFrame(copy = true) }) {
                Icon(Icons.Default.ContentCopy, "Duplicar cuadro")
            }
        }

        // --- Movimiento del dibujo de este cuadro ---
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Animar:", style = MaterialTheme.typography.labelLarge)
            Motion.entries.forEach { m ->
                FilterChip(
                    selected = project.frame.motion == m,
                    onClick = {
                        project.playing = false
                        project.frame.motion = m
                    },
                    label = { Text(m.label) },
                )
            }
        }
        if (project.frame.motion != Motion.NONE) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Duración ${"%.1f".format(project.frame.seconds)} s", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = project.frame.seconds,
                    onValueChange = { project.frame.seconds = it },
                    valueRange = 0.5f..8f,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
            }
        }

        // --- Audio ---
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                enabled = !recording,
                onClick = { pickAudio.launch(arrayOf("audio/*")) },
            ) {
                Icon(Icons.Default.AudioFile, null)
                Spacer(Modifier.width(4.dp))
                Text("Subir audio")
            }
            Button(
                colors = if (recording) ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                else ButtonDefaults.buttonColors(),
                onClick = {
                    if (recording) stopRecording()
                    else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    ) startRecording()
                    else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                },
            ) {
                Icon(if (recording) Icons.Default.Stop else Icons.Default.Mic, null)
                Spacer(Modifier.width(4.dp))
                Text(if (recording) "Detener" else "Grabar")
            }
            project.audioName?.let { name ->
                Text(name, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                IconButton(
                    enabled = !recording,
                    onClick = { project.audioUri = null; project.audioName = null },
                ) { Icon(Icons.Default.Close, "Quitar audio") }
            }
        }
        Spacer(Modifier.navigationBarsPadding().height(4.dp))
    }
}

@Composable
private fun DrawingCanvas(project: Project, color: Color, width: Float, eraser: Boolean, onion: Boolean) {
    var active by remember { mutableStateOf<Stroke?>(null) }

    Canvas(
        Modifier.fillMaxSize()
            .clipToBounds()
            .onSizeChanged { project.canvasW = it.width; project.canvasH = it.height }
            .pointerInput(project.current, color, width, eraser, project.playing) {
                if (project.playing) return@pointerInput
                detectDragGestures(
                    onDragStart = { pos ->
                        val s = Stroke(if (eraser) Color.White else color, width * if (eraser) 2f else 1f, eraser)
                        s.points.add(pos)
                        project.frame.redo.clear()
                        project.frame.strokes.add(s)
                        active = s
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        active?.points?.add(change.position)
                    },
                    onDragEnd = { active = null },
                    onDragCancel = { active = null },
                )
            },
    ) {
        val shown = project.shown
        if (shown != null) {
            // Reproduciendo: el dibujo con su movimiento aplicado.
            val w = size.width
            val h = size.height
            val pose = shown.pose(w, h)
            val center = shown.frame.bounds(w, h).center
            withTransform({
                translate(pose.dx, pose.dy)
                rotate(pose.rot, center)
                scale(pose.scale, pose.scale, center)
            }) {
                for ((s, n) in shown.frame.visible(pose.reveal)) drawStroke(s, 1f, n)
            }
        } else {
            // Editando: papel cebolla (cuadro anterior en transparencia) y cuadro actual.
            if (onion && project.current > 0) {
                project.frames[project.current - 1].strokes.forEach { drawStroke(it, 0.25f) }
            }
            project.frame.strokes.forEach { drawStroke(it, 1f) }
        }
    }
}

private fun DrawScope.drawStroke(s: Stroke, alpha: Float, count: Int = s.points.size) {
    val pts = s.points
    if (count <= 0) return
    val c = s.color.copy(alpha = alpha)
    if (count == 1) {
        drawCircle(c, s.width / 2f, pts[0])
        return
    }
    // Curva suave entre puntos (punto medio como control).
    val path = Path().apply {
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until count) {
            val mid = Offset((pts[i - 1].x + pts[i].x) / 2f, (pts[i - 1].y + pts[i].y) / 2f)
            quadraticBezierTo(pts[i - 1].x, pts[i - 1].y, mid.x, mid.y)
        }
        lineTo(pts[count - 1].x, pts[count - 1].y)
    }
    drawPath(path, c, style = DrawStroke(width = s.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
