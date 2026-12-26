package com.nb6rules.obraessentials.cones

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nb6rules.obraessentials.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

enum class ConeColor(val label: String, val color: Color) {
    blue("Blue", Color(0xFF1F73FF)), yellow("Yellow", Color(0xFFFFD90D)),
    orange("Small orange", Color(0xFFFF851A)), bigOrange("Big orange", Color(0xFFFF5C00));
    companion object {
        fun parse(raw: String) = when (raw.lowercase().replace(Regex("[_\\- ]"), "")) {
            "blue", "b", "left", "bluecone" -> blue
            "yellow", "y", "right", "yellowcone" -> yellow
            "orange", "o", "smallorange", "orangesmall", "orangecone" -> orange
            "bigorange", "orangebig", "largeorange", "big", "bo", "bigorangecone" -> bigOrange
            else -> null
        }
    }
}

data class Cone(val x: Double, val y: Double, val color: ConeColor, val group: String)
data class Layout(val name: String, val cones: List<Cone>, val refA: Pair<Double, Double>, val refB: Pair<Double, Double>, val hintA: String, val hintB: String) {
    fun csv() = buildString {
        append("# OBRA Essentials cone layout: $name\n# x = forward (m), y = left (m)\ncolour,x,y\n")
        append(String.format(Locale.US, "refA,%.3f,%.3f\nrefB,%.3f,%.3f\n", refA.first, refA.second, refB.first, refB.second))
        cones.forEach { append(String.format(Locale.US, "%s,%.3f,%.3f\n", it.color.name, it.x, it.y)) }
    }
}

/** Same FS geometry as the iPhone app's LayoutFactory. */
object LayoutFactory {
    fun skidpad(inner: Double = 15.25, outer: Double = 21.25, centre: Double = 18.25, nI: Int = 16, nO: Int = 13,
                entry: Double = 15.0, exit: Double = 25.0, lane: Double = 5.0, timing: Boolean = true): Layout {
        val c = ArrayList<Cone>()
        val rC = centre / 2; val rI = inner / 2; val rO = outer / 2
        for (k in 0 until nI) { val th = PI / 2 + 2 * PI * k / nI; c += Cone(rI * cos(th), -rC + rI * sin(th), ConeColor.yellow, "Right circle · inner") }
        for (k in 0 until nI) { val th = -PI / 2 + 2 * PI * k / nI; c += Cone(rI * cos(th), rC + rI * sin(th), ConeColor.blue, "Left circle · inner") }
        fun ring(cy: Double, facing: Double, col: ConeColor, g: String) {
            if (rO > rC) {
                val a = asin(min(1.0, sqrt(rO * rO - rC * rC) / rO)); val span = 2 * PI - 2 * a
                for (j in 0 until nO) { val th = facing + a + span * (j + 1) / (nO + 1); c += Cone(rO * cos(th), cy + rO * sin(th), col, g) }
            } else for (j in 0 until nO) { val th = facing + 2 * PI * (j + 0.5) / nO; c += Cone(rO * cos(th), cy + rO * sin(th), col, g) }
        }
        ring(-rC, PI / 2, ConeColor.blue, "Right circle · outer")
        ring(rC, -PI / 2, ConeColor.yellow, "Left circle · outer")
        val half = rC - rI; val clear = sqrt(max(0.0, rO * rO - rI * rI)) + 0.5
        var d = clear
        while (d <= clear + entry + 1e-6) { c += Cone(-d, half, ConeColor.orange, "Entry lane"); c += Cone(-d, -half, ConeColor.orange, "Entry lane"); d += lane }
        d = clear
        while (d <= clear + exit + 1e-6) { c += Cone(d, half, ConeColor.orange, "Exit lane"); c += Cone(d, -half, ConeColor.orange, "Exit lane"); d += lane }
        if (timing && rI > 1) { val ye = rC - sqrt(rI * rI - 1); for (x in listOf(-1.0, 1.0)) { c += Cone(x, ye, ConeColor.bigOrange, "Timing line"); c += Cone(x, -ye, ConeColor.bigOrange, "Timing line") } }
        return Layout("Skidpad", c, 0.0 to -rC, 0.0 to rC, "Centre of the RIGHT circle (driven first, clockwise)",
            String.format(Locale.US, "Centre of the LEFT circle — %.2f m from A", centre))
    }

    fun acceleration(length: Double = 75.0, width: Double = 3.0, spacing: Double = 5.0, stop: Double = 100.0, stopSpacing: Double = 5.0, timing: Boolean = true): Layout {
        val c = ArrayList<Cone>(); val h = width / 2
        if (timing) for (x in listOf(-0.5, 0.5)) { c += Cone(x, h, ConeColor.bigOrange, "Start line"); c += Cone(x, -h, ConeColor.bigOrange, "Start line") }
        var x = if (timing) spacing else 0.0; val last = if (timing) length - 1 else length + 1e-6
        while (x <= last) { c += Cone(x, h, ConeColor.blue, "Left edge"); c += Cone(x, -h, ConeColor.yellow, "Right edge"); x += spacing }
        if (timing) for (xx in listOf(length - 0.5, length + 0.5)) { c += Cone(xx, h, ConeColor.bigOrange, "Finish line"); c += Cone(xx, -h, ConeColor.bigOrange, "Finish line") }
        var s = length + stopSpacing
        while (s <= length + stop + 1e-6) { c += Cone(s, h, ConeColor.orange, "Stop area"); c += Cone(s, -h, ConeColor.orange, "Stop area"); s += stopSpacing }
        return Layout("Acceleration", c, 0.0 to 0.0, length to 0.0, "Centre of the START line",
            String.format(Locale.US, "Centre of the FINISH line — %.1f m taped from A", length))
    }

    fun parseCSV(text: String, name: String): Layout {
        val cones = ArrayList<Cone>(); var a: Pair<Double, Double>? = null; var b: Pair<Double, Double>? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
            val f = line.split(',', ';', '\t').map { it.trim() }.filter { it.isNotEmpty() }
            val wi = f.indexOfFirst { it.toDoubleOrNull() == null }; if (wi < 0) continue
            val after = f.drop(wi + 1).mapNotNull { it.toDoubleOrNull() }
            val co = if (after.size >= 2) after else f.mapNotNull { it.toDoubleOrNull() }
            if (co.size < 2) continue
            val p = co[0] to co[1]
            when (f[wi].lowercase().replace("_", "").replace(" ", "")) {
                "refa", "referencea", "a" -> { a = p; continue }
                "refb", "referenceb", "b" -> { b = p; continue }
            }
            val col = ConeColor.parse(f[wi]) ?: continue
            cones += Cone(p.first, p.second, col, col.label)
        }
        require(cones.isNotEmpty()) { "No cones found. Use one cone per row, e.g. \"blue,12.5,3.0\"." }
        val ra = a ?: (cones[0].x to cones[0].y)
        val rb = b ?: cones.maxBy { hypot(it.x - ra.first, it.y - ra.second) }.let { it.x to it.y }
        return Layout(name.ifEmpty { "Imported track" }, cones, ra, rb, "Reference A", "Reference B")
    }
}

@Composable
fun ConesScreen() {
    val ctx = LocalContext.current
    var layout by remember { mutableStateOf(LayoutFactory.skidpad()) }
    var error by remember { mutableStateOf<String?>(null) }
    var sessions by remember { mutableStateOf(emptyList<SavedSession>()) }
    var deleting by remember { mutableStateOf<SavedSession?>(null) }
    // Reload when coming back from the AR screen.
    LifecycleResumeEffect(Unit) {
        sessions = SessionStore.list(ctx)
        onPauseOrDispose { }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openInputStream(uri)!!.use { LayoutFactory.parseCSV(it.reader().readText(), "Imported track") } }
            .onSuccess { layout = it }.onFailure { error = it.message }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Cones", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(layout.name == "Skidpad", { layout = LayoutFactory.skidpad() }, { Text("Skidpad") })
            FilterChip(layout.name == "Acceleration", { layout = LayoutFactory.acceleration() }, { Text("Acceleration") })
            FilterChip(false, { picker.launch(arrayOf("text/*", "*/*")) }, { Text("Import CSV") })
        }
        Card {
            Text(layout.name, fontWeight = FontWeight.Bold)
            Canvas(Modifier.fillMaxWidth().height(320.dp)) {
                val xs = layout.cones.map { it.x }; val ys = layout.cones.map { it.y }
                val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
                val sc = min(size.width / (maxX - minX + 4), size.height / (maxY - minY + 4))
                // x forward drawn to the right, y left drawn upward
                fun pt(x: Double, y: Double) = Offset(((x - (minX + maxX) / 2) * sc + size.width / 2).toFloat(), (-(y - (minY + maxY) / 2) * sc + size.height / 2).toFloat())
                layout.cones.forEach { drawCircle(it.color.color, max(3f, (0.25 * sc).toFloat()), pt(it.x, it.y)) }
                drawCircle(Color.White, 6f, pt(layout.refA.first, layout.refA.second))
                drawCircle(Color.Magenta, 6f, pt(layout.refB.first, layout.refB.second))
            }
            ConeColor.entries.forEach { c ->
                val n = layout.cones.count { it.color == c }
                if (n > 0) Text("${c.label}: $n", color = c.color)
            }
            Text("A (white): ${layout.hintA}", fontSize = 12.sp)
            Text("B (pink): ${layout.hintB}", fontSize = 12.sp)
        }
        AccentButton("Share layout CSV", Modifier.fillMaxWidth()) {
            Share.file(ctx, "${layout.name}.csv", layout.csv().toByteArray(), "text/csv")
        }
        Card {
            Text("AR placement", fontWeight = FontWeight.Bold)
            Text("Set A and B with the camera, then place each cone inside its ghost. Needs a phone that supports ARCore.",
                color = Color.Gray, fontSize = 13.sp)
            AccentButton("Start AR placement", Modifier.fillMaxWidth()) { ArActivity.start(ctx, layout) }
        }
        if (sessions.isNotEmpty()) Card {
            Text("Saved sessions", fontWeight = FontWeight.Bold)
            sessions.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.layout.name)
                        Text("${s.doneCount}/${s.layout.cones.size} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.savedAt))}",
                            color = Color.Gray, fontSize = 12.sp)
                    }
                    TextButton({ ArActivity.start(ctx, s.layout, s.id) }) { Text("Resume") }
                    TextButton({ deleting = s }) { Text("Delete") }
                }
            }
        }
    }
    deleting?.let { s ->
        AlertDialog({ deleting = null }, title = { Text("Delete this session?") }, text = { Text("${s.layout.name}, ${s.doneCount} cones done.") },
            confirmButton = { TextButton({ SessionStore.delete(ctx, s.id); sessions = SessionStore.list(ctx); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
    error?.let { e -> AlertDialog({ error = null }, { TextButton({ error = null }) { Text("OK") } }, title = { Text("Import") }, text = { Text(e) }) }
}
