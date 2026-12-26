package com.nb6rules.obraessentials.cones

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nb6rules.obraessentials.Theme
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.*

class ArUiState {
    var hud by mutableStateOf(Hud())
    var tracking by mutableStateOf("Starting")
    var good by mutableStateOf(false)
    var settings by mutableStateOf(Settings())
    var hasDone by mutableIntStateOf(0)
    var toast by mutableStateOf<String?>(null)
    var toastCount by mutableIntStateOf(0)
    fun say(message: String) { toast = message; toastCount++ }
}

interface ArCommands {
    fun run(block: PlacementEngine.() -> Unit)
    fun settings(s: Settings)
    fun save()
    fun export()
    fun exit()
}

private val panelColor = Color(0xD916171B)
private val green = Color(0xFF34C759)
private val amber = Color(0xFFFF9F0A)
private val pinkA = Color(0xFFFF2D55)
private val tealB = Color(0xFF30B0C7)
private val dim = Color.White.copy(alpha = 0.65f)

private fun Modifier.panel() = fillMaxWidth().background(panelColor, RoundedCornerShape(20.dp)).padding(14.dp)

@Composable
private fun Chip(text: String, tint: Color = Color.White) {
    Text(text, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.background(panelColor, CircleShape).padding(horizontal = 10.dp, vertical = 6.dp))
}

@Composable
private fun Action(text: String, color: Color, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color)) {
        Text(text, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
    }
}

@Composable
fun ExitDialog(save: () -> Unit, drop: () -> Unit, stay: () -> Unit) {
    AlertDialog(stay, title = { Text("Leave this layout?") },
        confirmButton = { TextButton(save) { Text("Save and exit") } },
        dismissButton = {
            Row {
                TextButton(drop) { Text("Don't save") }
                TextButton(stay) { Text("Keep placing") }
            }
        })
}

@Composable
fun ArOverlay(layout: Layout, baseline: Double, ui: ArUiState, cmd: ArCommands) {
    val hud = ui.hud
    var menu by remember { mutableStateOf(false) }
    var showMap by remember { mutableStateOf(true) }
    var showSettings by remember { mutableStateOf(false) }
    LaunchedEffect(ui.toastCount) { if (ui.toast != null) { delay(3500); ui.toast = null } }

    Box(Modifier.fillMaxSize()) {
        // Crosshair at the exact centre of the camera view.
        Canvas(Modifier.align(Alignment.Center).size(56.dp)) {
            val c = if (hud.within) green else if (hud.crosshairHit) Color.White else Color.White.copy(alpha = 0.35f)
            val r = size.minDimension / 2
            drawCircle(c, r * 0.6f, style = Stroke(2.dp.toPx()))
            drawCircle(c, 2.dp.toPx())
            for ((dx, dy) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f))
                drawLine(c, center + Offset(dx * r * 0.45f, dy * r * 0.45f), center + Offset(dx * r, dy * r), 2.dp.toPx())
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ cmd.exit() }) { Text("Exit", color = Color.White) }
                Text(layout.name, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, modifier = Modifier.weight(1f))
                Chip("${ui.hasDone}/${layout.cones.size}")
                Box {
                    TextButton({ menu = true }) { Text("Menu", color = Color.White, fontWeight = FontWeight.Bold) }
                    DropdownMenu(menu, { menu = false }) {
                        listOf<Pair<String, () -> Unit>>(
                            "Settings" to { showSettings = true },
                            (if (showMap) "Hide map" else "Show map") to { showMap = !showMap },
                            "Undo last cone" to { cmd.run { undo() } },
                            "Save session" to { cmd.save() },
                            "Export CSV" to { cmd.export() },
                            "Re-align (tap A and B again)" to { cmd.run { restartAlignment() } },
                        ).forEach { (label, action) -> DropdownMenuItem({ Text(label) }, { menu = false; action() }) }
                    }
                }
            }
            LinearProgressIndicator({ ui.hasDone.toFloat() / max(layout.cones.size, 1) }, Modifier.fillMaxWidth(), color = Theme.accent)
            Row(verticalAlignment = Alignment.Top) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(ui.tracking, if (ui.good) green else amber)
                    hud.rms?.let { Chip("Fit RMS ${cm(it)}", if (it * 100 <= ui.settings.toleranceCm) green else amber) }
                }
                Spacer(Modifier.weight(1f))
                if (showMap) MiniMap(layout, hud) { i -> cmd.run { select(i) } }
            }
            Spacer(Modifier.weight(1f))
            ui.toast?.let {
                Text(it, color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally)
                    .background(panelColor, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 10.dp))
            }
            when (hud.phase) {
                Phase.alignA, Phase.alignB -> AlignPanel(layout, baseline, hud, ui.good, cmd)
                Phase.placing -> PlacingPanel(layout, ui, cmd)
                Phase.finished -> Column(Modifier.panel(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("All cones done", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    val r = hud.rms; val w = hud.worst
                    if (r != null && w != null) Text("Fit RMS ${cm(r)} · worst cone ${cm(w)} off. Red markers show cones outside tolerance — tap them on the map to redo.", color = dim, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("Export CSV", Color(0xFF5856D6), Modifier.weight(1f)) { cmd.export() }
                        Action("Save", green, Modifier.weight(1f)) { cmd.save() }
                    }
                }
            }
        }
    }
    if (showSettings) SettingsDialog(ui.settings, { cmd.settings(it) }) { showSettings = false }
}

@Composable
private fun AlignPanel(layout: Layout, baseline: Double, hud: Hud, good: Boolean, cmd: ArCommands) {
    val isA = hud.phase == Phase.alignA
    Column(Modifier.panel(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (isA) "Step 1 · Reference A" else "Step 2 · Reference B", fontWeight = FontWeight.Bold, color = if (isA) pinkA else tealB, fontSize = 18.sp)
        Text(if (isA) layout.hintA else layout.hintB, color = Color.White, fontSize = 14.sp)
        Text("Stand next to the mark, put the crosshair on it and tap Set.", color = dim, fontSize = 12.sp)
        val m = hud.measuredAB
        if (!isA && m != null) Text(String.format(Locale.US, "Crosshair is %.2f m from A · plan %.2f m", m, baseline),
            color = if (abs(m - baseline) < 0.05) green else Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!isA) Action("Redo A", Color.Gray) { cmd.run { restartAlignment() } }
            Action(if (isA) "Set A" else "Set B", if (isA) pinkA else tealB, Modifier.weight(1f), good && hud.crosshairHit) { cmd.run { setReference() } }
        }
    }
}

@Composable
private fun PlacingPanel(layout: Layout, ui: ArUiState, cmd: ArCommands) {
    val hud = ui.hud
    Column(Modifier.panel(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val i = hud.target
        if (i == null || i !in layout.cones.indices) {
            Text("Pick a cone on the map", fontWeight = FontWeight.Bold, color = Color.White)
            return@Column
        }
        val cone = layout.cones[i]
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(28.dp).background(cone.color.color, CircleShape))
            Column(Modifier.weight(1f)) {
                Text("Cone ${i + 1} · ${cone.color.label}", fontWeight = FontWeight.Bold, color = Color.White)
                Text(cone.group, color = dim, fontSize = 12.sp)
            }
            hud.distance?.let { d ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Bearing is positive to the left; screen rotation is clockwise.
                    Canvas(Modifier.size(28.dp).rotate(Math.toDegrees(-hud.bearing).toFloat())) {
                        val p = Path().apply {
                            moveTo(size.width / 2, 0f); lineTo(size.width * 0.85f, size.height)
                            lineTo(size.width / 2, size.height * 0.75f); lineTo(size.width * 0.15f, size.height); close()
                        }
                        drawPath(p, Theme.accent)
                    }
                    Text(distanceText(d), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
        val total = hud.total; val f = hud.forward; val l = hud.left
        if (total != null && f != null && l != null) {
            val ok = hud.within
            Column(Modifier.fillMaxWidth().background((if (ok) green else amber).copy(alpha = 0.18f), RoundedCornerShape(12.dp)).padding(10.dp)) {
                Text(if (ok) "Crosshair is on the spot" else "Spot is ${cm(total)} from crosshair", color = if (ok) green else amber, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                if (!ok) Text("${cm(f)} ${if (f >= 0) "ahead" else "behind"} · ${cm(l)} ${if (l >= 0) "left" else "right"}", color = dim, fontSize = 12.sp)
            }
        } else Text("Point the crosshair at the ground near the ghost cone", color = dim, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Skip", Color.Gray) { cmd.run { skip() } }
            Action("As planned", Color(0xFF5856D6)) { cmd.run { acceptAsPlanned() } }
            Action("Mark placed", green, Modifier.weight(1f), ui.good) { cmd.run { markPlaced() } }
        }
        Text(if (ui.settings.tip) "Put the cone inside the ghost, then look down and put the crosshair on its tip."
            else "Put the cone inside the ghost, then put the crosshair on the ground at its centre.", color = dim, fontSize = 11.sp)
    }
}

@Composable
private fun MiniMap(layout: Layout, hud: Hud, select: (Int) -> Unit) {
    val xs = layout.cones.map { it.x }; val ys = layout.cones.map { it.y }
    val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
    fun point(x: Double, y: Double, w: Float, h: Float): Offset {
        val sc = min(w / (maxX - minX + 4), h / (maxY - minY + 4))
        return Offset(((x - (minX + maxX) / 2) * sc + w / 2).toFloat(), (-(y - (minY + maxY) / 2) * sc + h / 2).toFloat())
    }
    Canvas(Modifier.size(150.dp).background(Color(0x8C000000), RoundedCornerShape(16.dp)).pointerInput(layout) {
        detectTapGestures { tap ->
            val w = size.width.toFloat(); val h = size.height.toFloat()
            val i = layout.cones.indices.minByOrNull { (point(layout.cones[it].x, layout.cones[it].y, w, h) - tap).getDistance() }
            if (i != null && (point(layout.cones[i].x, layout.cones[i].y, w, h) - tap).getDistance() < 24.dp.toPx()) select(i)
        }
    }) {
        layout.cones.forEachIndexed { i, c ->
            val p = point(c.x, c.y, size.width, size.height)
            val st = hud.statuses.getOrNull(i) ?: Status.pending
            when (st) {
                Status.pending -> drawCircle(c.color.color.copy(alpha = 0.55f), 3.dp.toPx(), p)
                Status.skipped -> drawCircle(Color.Gray, 3.dp.toPx(), p)
                else -> { drawCircle(c.color.color, 3.5.dp.toPx(), p); drawCircle(green, 5.dp.toPx(), p, style = Stroke(1.dp.toPx())) }
            }
            if (i == hud.target) drawCircle(Color.White, 7.dp.toPx(), p, style = Stroke(2.dp.toPx()))
        }
        val cam = hud.camera; val head = hud.heading
        if (cam != null && head != null) {
            val p = point(cam.x, cam.y, size.width, size.height)
            drawCircle(Theme.accent, 4.dp.toPx(), p)
            drawLine(Theme.accent, p, p + Offset((cos(head) * 12.dp.toPx()).toFloat(), (-sin(head) * 12.dp.toPx()).toFloat()), 2.dp.toPx())
        }
    }
}

@Composable
private fun SettingsDialog(s: Settings, change: (Settings) -> Unit, close: () -> Unit) {
    AlertDialog(close, confirmButton = { TextButton(close) { Text("Done") } }, title = { Text("Settings") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Placement tolerance", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(1, 2, 3, 5, 10).forEach { v ->
                    FilterChip(s.toleranceCm == v, { change(s.copy(toleranceCm = v)) }, { Text("$v") })
                }
            }
            Text("cm — the crosshair turns green and the phone buzzes inside this radius.", fontSize = 12.sp)
            @Composable
            fun toggle(label: String, value: Boolean, set: (Boolean) -> Unit) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Switch(value, set)
                }
            }
            toggle("Chain from placed cones", s.chain) { change(s.copy(chain = it)) }
            toggle("Next cone: nearest (off: file order)", s.nearest) { change(s.copy(nearest = it)) }
            toggle("Mark by aiming at cone tip (off: ground)", s.tip) { change(s.copy(tip = it)) }
            toggle("Show all cone markers", s.showAll) { change(s.copy(showAll = it)) }
            toggle("Show detected ground", s.showGround) { change(s.copy(showGround = it)) }
        }
    })
}
