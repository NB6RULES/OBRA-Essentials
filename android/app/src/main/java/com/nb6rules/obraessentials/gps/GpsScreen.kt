package com.nb6rules.obraessentials.gps

import android.Manifest
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nb6rules.obraessentials.*
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import java.text.DateFormat
import java.util.*
import kotlin.concurrent.thread

private val Satellite = object : OnlineTileSourceBase("EsriWorldImagery", 0, 19, 256, "",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/")) {
    override fun getTileURLString(i: Long) = baseUrl + "${MapTileIndex.getZoom(i)}/${MapTileIndex.getY(i)}/${MapTileIndex.getX(i)}"
}

private fun fmt(f: String, v: Double) = String.format(Locale.US, f, v)

@Composable
fun GpsScreen(pendingImport: MutableState<Uri?>) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { RunStore.init(ctx); Configuration.getInstance().userAgentValue = ctx.packageName }
    val prefs = remember { ctx.getSharedPreferences("gps", 0) }
    var unit by remember { mutableStateOf(SpeedUnit.valueOf(prefs.getString("unit", "kmh")!!)) }
    var open by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun importUri(uri: Uri) {
        busy = true
        thread {
            val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                c.moveToFirst(); c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            } ?: "runs.zip"
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            message = bytes?.let { RunStore.import(it, name) } ?: "$name couldn't be read."
            busy = false
        }
    }
    LaunchedEffect(pendingImport.value) { pendingImport.value?.let { importUri(it); pendingImport.value = null } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::importUri) }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Recorder.beginPreview(ctx) }
    DisposableEffect(Unit) {
        perms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
        onDispose { Recorder.endPreview(ctx) }
    }

    open?.let { id ->
        BackHandler { open = null }
        RunDetail(id, unit) { open = null }
        return
    }

    var selecting by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var confirmStop by remember { mutableStateOf(false) }
    val runs by RunStore.summaries

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("GPS speed", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    SpeedUnit.entries.forEach { u ->
                        FilterChip(unit == u, { unit = u; prefs.edit().putString("unit", u.name).apply() }, { Text(u.label) },
                            modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
            item { Dashboard(unit) { if (Recorder.recording.value) confirmStop = true else Recorder.start(ctx) } }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Runs"); Spacer(Modifier.weight(1f))
                    TextButton({ picker.launch(arrayOf("application/zip", "text/*", "application/json", "*/*")) }) { Text("Import") }
                    if (runs.isNotEmpty()) TextButton({ selecting = !selecting; selected.clear() }) { Text(if (selecting) "Done" else "Select") }
                }
            }
            if (runs.isEmpty()) item {
                Card { Text("No runs yet", fontWeight = FontWeight.Bold); Text("Mount the phone firmly in the car, start recording, then drive.", color = Color.Gray) }
            }
            items(runs, key = { it.id }) { s ->
                val picked = s.id in selected
                Row(
                    Modifier.fillMaxWidth().background(Theme.surface, RoundedCornerShape(20.dp))
                        .border(1.5.dp, if (picked) Theme.accent else Theme.stroke, RoundedCornerShape(20.dp))
                        .clickable { if (selecting) { if (picked) selected.remove(s.id) else selected.add(s.id) } else open = s.id }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.size(58.dp).background(Theme.accentGradient, RoundedCornerShape(15.dp)),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(fmt("%.0f", unit.convert(s.topSpeed)), fontSize = 22.sp, fontWeight = FontWeight.Black, color = Color.White)
                        Text(unit.label, fontSize = 9.sp, color = Color.White)
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(s.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        val tags = listOfNotNull(s.driver, s.runType).joinToString(" · ")
                        if (tags.isNotEmpty()) Text(tags, color = Theme.accent, fontSize = 12.sp)
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.startMs)), fontSize = 12.sp, color = Color.Gray)
                        Text("${RunAnalysis.formatDuration(s.duration)} · ${if (s.distance >= 1000) fmt("%.2f km", s.distance / 1000) else fmt("%.0f m", s.distance)}${if (s.hasNotes) " · notes" else ""}",
                            fontSize = 11.sp, color = Color.Gray)
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }

        if (selecting) {
            var menu by remember { mutableStateOf(false) }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Theme.surface).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    AccentButton(if (selected.isEmpty()) "Save as zip" else "Save ${selected.size} as zip", Modifier.fillMaxWidth(), selected.isNotEmpty()) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        listOf("Excel workbooks" to setOf("xlsx"), "CSV files" to setOf("csv"), "GPX tracks" to setOf("gpx"), "CSV + GPX" to setOf("csv", "gpx"),
                            "Full backup (imports back exactly)" to setOf("json")).forEach { (label, fmts) ->
                            DropdownMenuItem({ Text(label) }, {
                                menu = false; busy = true
                                val ids = runs.filter { it.id in selected }.sortedBy { it.startMs }.map { it.id }
                                thread {
                                    val list = ids.mapNotNull { RunStore.load(it) }
                                    val zip = RunExport.zip(list, fmts, unit)
                                    val name = "OBRA ${list.size} run${if (list.size == 1) "" else "s"} ${java.text.SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date())}.zip"
                                    busy = false
                                    Share.file(ctx, name, zip, "application/zip")
                                }
                            })
                        }
                    }
                }
                Button({ RunStore.delete(selected.toList()); selected.clear(); selecting = false },
                    enabled = selected.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))) {
                    Icon(Icons.Filled.Delete, "Delete")
                }
            }
        }
        if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }

    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text("Stop recording?") },
        confirmButton = { TextButton({ confirmStop = false; Recorder.stop(ctx, true)?.let { open = it.id } }) { Text("Stop and save") } },
        dismissButton = { TextButton({ confirmStop = false; Recorder.stop(ctx, false) }) { Text("Discard run") } },
    )
    message?.let { m -> AlertDialog({ message = null }, { TextButton({ message = null }) { Text("OK") } }, title = { Text("Import") }, text = { Text(m) }) }
}

@Composable
private fun Dashboard(unit: SpeedUnit, onRecord: () -> Unit) {
    val rec by Recorder.recording
    val acc by Recorder.accuracy
    val imu by Recorder.imu
    val ctx = LocalContext.current
    var useImu by remember { mutableStateOf(Recorder.useImu(ctx)) }
    Card {
        Text(acc?.let { fmt("GPS ±%.0f m", it) } ?: "Waiting for GPS",
            color = when { acc == null -> Theme.accent; acc!! <= 5 -> Color(0xFF35D07F); acc!! <= 15 -> Color.Yellow; else -> Color.Red }, fontSize = 13.sp)
        Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
            val frac = (unit.convert(Recorder.speed.value) / maxOf(120.0, unit.convert(Recorder.top.value) * 1.1)).coerceIn(0.0, 1.0)
            Canvas(Modifier.size(210.dp)) {
                val st = Stroke(16.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawArc(Color.White.copy(alpha = 0.09f), 135f, 270f, false, style = st)
                drawArc(Color(heatColor(frac)), 135f, (270 * frac).toFloat().coerceAtLeast(0.5f), false, style = st)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(fmt("%.0f", unit.convert(Recorder.speed.value)), fontSize = 70.sp, fontWeight = FontWeight.Black)
                Text(unit.label.uppercase(), color = Color.Gray)
            }
        }
        if (rec) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Top", fmt("%.1f", unit.convert(Recorder.top.value)), unit.label, Modifier.weight(1f))
            StatTile("Distance", fmt("%.0f", Recorder.distance.value), "m", Modifier.weight(1f))
            StatTile("g", fmt("%.2f", kotlin.math.hypot(Recorder.longG.value, Recorder.latG.value)), "", Modifier.weight(1f))
        }
        if (rec) Text(imu.label, color = Color.Gray, fontSize = 13.sp)
        else Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("10 Hz GPS + IMU", fontWeight = FontWeight.SemiBold)
                Text("The phone must be fixed to the car", color = Color.Gray, fontSize = 12.sp)
            }
            Switch(useImu, { useImu = it; ctx.getSharedPreferences("gps", 0).edit().putBoolean("useImu", it).apply() })
        }
        Button(onRecord, Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (rec) Color(0xFFD32F2F) else Theme.accent)) {
            Text(if (rec) "Stop · ${RunAnalysis.formatDuration(Recorder.elapsed.value)}" else "Start recording", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

@Composable
private fun RunDetail(id: String, unit: SpeedUnit, close: () -> Unit) {
    val ctx = LocalContext.current
    var run by remember { mutableStateOf<SpeedRun?>(null) }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(id) { thread { run = RunStore.load(id) } }
    val r = run ?: return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    val st = remember(r, r.name, r.notes) { RunAnalysis.stats(r) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Filled.ArrowBack, "Back") }
            Text(r.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton({ RunStore.delete(listOf(r.id)); close() }) { Icon(Icons.Filled.Delete, "Delete") }
        }
        Column(Modifier.fillMaxWidth().background(Theme.accentGradient, RoundedCornerShape(26.dp)).padding(18.dp)) {
            Text("TOP SPEED", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("${fmt("%.1f", unit.convert(st.topSpeed))} ${unit.label}", fontSize = 44.sp, fontWeight = FontWeight.Black, color = Color.White)
            Text("${if (st.distance >= 1000) fmt("%.2f km", st.distance / 1000) else fmt("%.0f m", st.distance)} · ${RunAnalysis.formatDuration(st.duration)}", color = Color.White)
        }
        Card(Modifier.clickable { editing = true }) {
            val tags = listOfNotNull(r.driver, r.runType).joinToString(" · ")
            if (tags.isEmpty() && r.notes.isBlank()) Text("Add driver, run type and notes", fontWeight = FontWeight.SemiBold)
            if (tags.isNotEmpty()) Text(tags, color = Theme.accent)
            if (r.notes.isNotBlank()) Text(r.notes)
        }
        AndroidView({ c ->
            MapView(c).apply {
                setTileSource(Satellite); setMultiTouchControls(true)
                val pts = r.samples.map { GeoPoint(it.lat, it.lon) }
                val top = maxOf(st.topSpeed, 0.1)
                val step = maxOf(1, pts.size / 1500)
                for (i in step until pts.size step step) {
                    overlays.add(Polyline().apply {
                        setPoints(listOf(pts[i - step], pts[i]))
                        outlinePaint.color = heatColor(r.samples[i].speed / top); outlinePaint.strokeWidth = 8f
                    })
                }
                if (pts.size > 1) addOnFirstLayoutListener { _, _, _, _, _ -> zoomToBoundingBox(BoundingBox.fromGeoPoints(pts).increaseByScale(1.2f), false) }
            }
        }, Modifier.fillMaxWidth().height(320.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Average", fmt("%.1f", unit.convert(st.avgSpeed)), unit.label, Modifier.weight(1f))
            StatTile("0–100 km/h", st.zeroTo100?.let { fmt("%.2f", it) } ?: "–", if (st.zeroTo100 != null) "s" else "", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Max accel", fmt("%.2f", st.maxAccel / Geo.g), "g", Modifier.weight(1f))
            StatTile("Max braking", fmt("%.2f", st.maxBraking / Geo.g), "g", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Max lateral", fmt("%.2f", st.maxLateral / Geo.g), "g", Modifier.weight(1f))
            StatTile("75 m", st.best75m?.let { fmt("%.2f", it) } ?: "–", if (st.best75m != null) "s" else "", Modifier.weight(1f))
        }
        Card {
            Text("Speed", fontWeight = FontWeight.Bold)
            Canvas(Modifier.fillMaxWidth().height(200.dp)) {
                val s = r.samples; if (s.size < 2) return@Canvas
                val t0 = s.first().t; val span = maxOf(s.last().t - t0, 0.1); val top = maxOf(st.topSpeed, 0.1)
                val p = Path()
                s.forEachIndexed { i, x ->
                    val o = Offset(((x.t - t0) / span * size.width).toFloat(), (size.height - x.speed / top * size.height).toFloat())
                    if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y)
                }
                drawPath(p, Theme.accent, style = Stroke(2.dp.toPx()))
            }
        }
        var skipStops by remember { mutableStateOf(false) }
        var exporting by remember { mutableStateOf(false) }
        AccentButton(if (exporting) "Building…" else "Excel report with charts", Modifier.fillMaxWidth(), !exporting) {
            exporting = true
            thread {
                val bytes = ExcelExport.workbook(r, unit, IdleSkip(skipStops))
                exporting = false
                Share.file(ctx, RunExport.fileBase(r) + ".xlsx", bytes, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Skip stops in Excel charts", Modifier.weight(1f), fontSize = 13.sp)
            Switch(skipStops, { skipStops = it })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("CSV", Modifier.weight(1f)) { Share.file(ctx, RunExport.fileBase(r) + ".csv", RunExport.csv(r, unit).toByteArray(), "text/csv") }
            AccentButton("GPX", Modifier.weight(1f)) { Share.file(ctx, RunExport.fileBase(r) + ".gpx", RunExport.gpx(r).toByteArray(), "application/gpx+xml") }
            AccentButton("Zip", Modifier.weight(1f)) { Share.file(ctx, RunExport.fileBase(r) + ".zip", RunExport.zip(listOf(r), setOf("csv", "gpx", "json"), unit), "application/zip") }
        }
        Text("${r.samples.size} samples · ${r.fixes.size} GPS fixes", fontSize = 12.sp, color = Color.Gray)
    }

    if (editing) DetailsDialog(r, { editing = false }) { name, driver, type, notes ->
        val u = r.copy(name = name.ifBlank { r.name }, driver = driver.ifBlank { null }, runType = type.ifBlank { null }, notes = notes.trim())
        run = u; RunStore.save(u); editing = false
    }
}

@Composable
private fun DetailsDialog(r: SpeedRun, dismiss: () -> Unit, save: (String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf(r.name) }
    var driver by remember { mutableStateOf(r.driverText) }
    var type by remember { mutableStateOf(r.runTypeText) }
    var notes by remember { mutableStateOf(r.notes) }
    AlertDialog(dismiss, title = { Text("Run details") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Name") })
            OutlinedTextField(driver, { driver = it }, label = { Text("Driver") })
            OutlinedTextField(type, { type = it }, label = { Text("Run type") })
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                RUN_TYPES.forEach { t -> FilterChip(type == t, { type = if (type == t) "" else t }, { Text(t) }, Modifier.padding(end = 6.dp)) }
            }
            OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, minLines = 3)
        }
    }, confirmButton = { TextButton({ save(name, driver, type, notes) }) { Text("Save") } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}
