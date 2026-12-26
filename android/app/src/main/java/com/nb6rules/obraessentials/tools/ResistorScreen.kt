package com.nb6rules.obraessentials.tools

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size as CSize
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.nb6rules.obraessentials.*
import java.util.concurrent.Executors

/** The box in the preview that the part has to sit in, as fractions of the view (3:4 portrait). */
private fun guide(smd: Boolean, w: Float, h: Float): Rect {
    val gw = if (smd) minOf(w * 0.62f, h * 0.5f) else w * 0.82f
    val gh = if (smd) gw * 0.62f else minOf(gw / 3.4f, h * 0.4f)
    return Rect(Offset((w - gw) / 2, (h - gh) / 2), CSize(gw, gh))
}

/** Camera frames in, steadied readings out. */
private class Scanner : ImageAnalysis.Analyzer {
    @Volatile var smd = false
    @Volatile var paused = false

    val found = mutableStateOf<List<FoundBand>>(emptyList())
    val locked = mutableStateOf(false)
    val reading = mutableStateOf<ColourReading?>(null)
    val alternate = mutableStateOf<ColourReading?>(null)
    val codes = mutableStateOf<List<SMDReading>>(emptyList())

    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val colourVote = ReadingVote(16, 7)
    private val smdVote = ReadingVote(8, 3)
    private val colourSeen = HashMap<String, Pair<ColourReading, ColourReading?>>()
    private val smdSeen = HashMap<String, List<SMDReading>>()
    private var lastOcr = 0L
    @Volatile private var ocrBusy = false

    override fun analyze(image: ImageProxy) {
        image.use {
            if (paused) return
            val crop = it.cropRect
            val turn = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }
            // Upright picture of exactly what the preview shows.
            val frame = Bitmap.createBitmap(it.toBitmap(), crop.left, crop.top, crop.width(), crop.height(), turn, true)
            val r = guide(smd, frame.width.toFloat(), frame.height.toFloat())
            val box = Bitmap.createBitmap(frame, r.left.toInt(), r.top.toInt(), r.width.toInt(), r.height.toInt())
            if (smd) readCode(box) else readBands(box)
        }
    }

    private fun strip(b: Bitmap, bins: Int = 180): List<RGB>? {
        if (b.width < bins / 2 || b.height < 8) return null
        val rows = 9
        val span = b.height * 0.36f
        val lines = (0 until rows).map { i ->
            val y = (b.height / 2f - span / 2 + span * i / (rows - 1)).toInt().coerceIn(0, b.height - 1)
            IntArray(b.width).also { px -> b.getPixels(px, 0, b.width, 0, y, b.width, 1) }
        }
        val r = DoubleArray(rows); val g = DoubleArray(rows); val bl = DoubleArray(rows)
        return (0 until bins).map { bin ->
            val a = b.width * bin / bins
            val z = maxOf(a + 1, b.width * (bin + 1) / bins)
            lines.forEachIndexed { i, line ->
                var sr = 0; var sg = 0; var sb = 0
                for (x in a until z) { val p = line[x]; sr += (p shr 16) and 255; sg += (p shr 8) and 255; sb += p and 255 }
                val n = (z - a) * 255.0
                r[i] = sr / n; g[i] = sg / n; bl[i] = sb / n
            }
            RGB(r.sortedArray()[rows / 2], g.sortedArray()[rows / 2], bl.sortedArray()[rows / 2])
        }
    }

    private fun readBands(box: Bitmap) {
        val profile = strip(box) ?: return
        val bands = BandFinder.find(profile)
        val readings = BandFinder.interpret(bands)
        val key = readings.firstOrNull()?.key
        if (key != null) colourSeen[key] = readings[0] to readings.getOrNull(1)
        val stable = colourVote.add(key)
        found.value = bands
        locked.value = stable != null && stable == key
        colourSeen[stable]?.let { (first, other) -> reading.value = first; alternate.value = other }
    }

    private fun readCode(box: Bitmap) {
        val now = System.currentTimeMillis()
        if (ocrBusy || now - lastOcr < 180) return
        lastOcr = now; ocrBusy = true
        ocr.process(InputImage.fromBitmap(box, 0))
            .addOnSuccessListener { text ->
                val lines = text.textBlocks.flatMap { it.lines }
                    .sortedByDescending { l -> l.boundingBox?.let { it.width() * it.height() } ?: 0 }
                val hit = lines.asSequence()
                    .flatMap { sequenceOf(it.text) + it.text.split(' ').asSequence() }
                    .map { SMDCode.decode(it) }.firstOrNull { it.isNotEmpty() }.orEmpty()
                val key = hit.firstOrNull()?.code
                if (key != null) smdSeen[key] = hit
                val stable = smdVote.add(key)
                locked.value = stable != null && stable == key
                smdSeen[stable]?.let { codes.value = it }
            }
            .addOnCompleteListener { ocrBusy = false }
    }

    fun reset() { colourVote.reset(); smdVote.reset(); colourSeen.clear(); smdSeen.clear(); found.value = emptyList(); locked.value = false }
    fun close() = ocr.close()
}

@Composable
fun ResistorScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }

    var smd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var bands by remember { mutableStateOf(listOf(BandColor.brown, BandColor.black, BandColor.red, BandColor.gold)) }
    var typed by remember { mutableStateOf("") }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(1f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val scanner = remember { Scanner() }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val preview = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }

    LaunchedEffect(smd) { scanner.smd = smd; scanner.reset(); editing = false }
    LaunchedEffect(editing) { scanner.paused = editing }

    DisposableEffect(allowed, size) {
        var provider: ProcessCameraProvider? = null
        if (allowed && size != IntSize.Zero) {
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                val p = future.get(); provider = p
                val res = ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                val view = Preview.Builder().setResolutionSelector(res).build().apply { setSurfaceProvider(preview.surfaceProvider) }
                val analysis = ImageAnalysis.Builder().setResolutionSelector(res)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    .apply { setAnalyzer(executor, scanner) }
                val group = UseCaseGroup.Builder().addUseCase(view).addUseCase(analysis)
                preview.viewPort?.let { group.setViewPort(it) }
                p.unbindAll()
                camera = runCatching { p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group.build()) }.getOrNull()
            }, ContextCompat.getMainExecutor(ctx))
        }
        onDispose { provider?.unbindAll() }
    }
    DisposableEffect(Unit) { onDispose { executor.shutdown(); scanner.close() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(back) { Text("‹ Tools") }
        Text("Resistor reader", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!smd, { smd = false }, { Text("Colour bands") })
            FilterChip(smd, { smd = true }, { Text("SMD code") })
        }

        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(20.dp)).background(Color.Black).onSizeChanged { size = it }) {
            if (!allowed) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Camera access is off", fontWeight = FontWeight.Bold, color = Color.White)
                Text("You can still enter bands or codes by hand below.", color = Color.Gray)
                TextButton({ ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            } else {
                AndroidView({ preview }, Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize().pointerInput(camera) {
                    detectTapGestures { p ->
                        val point = preview.meteringPointFactory.createPoint(p.x, p.y)
                        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                    }
                }) {
                    val r = guide(smd, this.size.width, this.size.height)
                    val corner = CornerRadius(14.dp.toPx())
                    val shade = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, this@Canvas.size))
                        addRoundRect(RoundRect(r, corner))
                    }
                    drawPath(shade, Color.Black.copy(alpha = 0.45f))
                    drawRoundRect(if (scanner.locked.value && !editing) Color(0xFF35D07F) else Color.White, r.topLeft, r.size, corner, Stroke(2.5.dp.toPx()))
                    if (!smd) {
                        drawLine(Color.White.copy(alpha = 0.35f), Offset(r.left + r.width * 0.04f, r.center.y), Offset(r.right - r.width * 0.04f, r.center.y))
                        if (!editing) scanner.found.value.forEach {
                            val c = BandClassifier.classify(it.color).display
                            drawCircle(Color(c.r.toFloat(), c.g.toFloat(), c.b.toFloat()), 7.dp.toPx(), Offset(r.left + r.width * it.center.toFloat(), r.bottom + 16.dp.toPx()))
                        }
                    }
                }
                Text(
                    if (editing) "Paused while you check the bands" else if (smd) "Get close and turn the phone so the code reads upright" else "Fill the box with the body, end to end",
                    Modifier.align(Alignment.TopCenter).padding(10.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(20.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                    color = Color.White, fontSize = 12.sp,
                )
                Row(Modifier.align(Alignment.BottomStart).padding(10.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(20.dp))) {
                    if (camera?.cameraInfo?.hasFlashUnit() == true) TextButton({ torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                        Text("Torch", color = if (torch) Theme.accent else Color.White)
                    }
                    val max = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
                    listOf(1f, 2f, 3f, 5f).filter { it <= max }.forEach { z ->
                        TextButton({ zoom = z; camera?.cameraControl?.setZoomRatio(z) }) { Text("${z.toInt()}×", color = if (zoom == z) Theme.accent else Color.White) }
                    }
                }
            }
        }

        if (!smd) Card {
            SectionTitle(if (editing) "Bands (edit to correct)" else "Reading")
            val read = scanner.reading.value
            if (editing) {
                ValueBlock(ColorCode.decode(bands), "Those bands don't make a valid value. Check the first band isn't gold, silver or black.")
                BandEditor(bands) { bands = it }
                TextButton({ editing = false }) { Text("Resume scanning") }
            } else if (read != null) {
                ValueBlock(read.value, "")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { read.bands.forEach { Dot(it) } }
                Text(read.bands.joinToString(" · ") { it.label }, color = Color.Gray, fontSize = 13.sp)
                scanner.alternate.value?.let { Text("Read the other way round it would be ${it.value.formatted} (${it.bands.joinToString(", ") { b -> b.label }}).", color = Color.Gray, fontSize = 12.sp) }
                TextButton({ bands = read.bands; editing = true }) { Text("Wrong colour? Pause and fix it") }
            } else {
                Text(if (allowed) "Looking for bands…" else "No camera", color = Color.Gray)
                TextButton({ editing = true }) { Text("Enter the bands by hand") }
            }
        } else Card {
            SectionTitle("Reading")
            val readings = if (typed.isBlank()) scanner.codes.value else SMDCode.decode(typed)
            val first = readings.firstOrNull()
            if (first != null) {
                ValueBlock(first.value, "")
                Text("${first.code} · ${first.kind.label}", color = Color.Gray)
                readings.drop(1).forEach { Text("Could also be ${it.value.formatted} (${it.kind.label}).", color = Color.Gray, fontSize = 12.sp) }
            } else Text(if (typed.isNotBlank()) "“$typed” isn't a resistor code I know. Try forms like 103, 1002, 4R7 or 01C." else if (allowed) "Looking for a code…" else "No camera", color = Color.Gray)
            OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Or type the code (103, 4R7, 01C…)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false))
        }

        Card {
            SectionTitle("Tips")
            val tips = if (smd) listOf("Get close. Try 2× or 3× if the code is tiny.", "Turn the phone so the code reads upright. 3 digits are ±5%, 4 digits and EIA-96 codes (two digits and a letter) are ±1%.", "A part marked 0 or 000 is a zero-ohm link.")
            else listOf("Even light, no glare. If the colours look dull, turn on the torch.", "Line the body up so it fills the box end to end; the leads and caps can sit outside it.", "Brown, red and orange can look alike on camera. If the value matters, pause and check the bands, or measure it.")
            tips.forEach { Text("• $it", color = Color.Gray, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun ValueBlock(v: ResistorValue?, invalid: String) {
    if (v == null) { Text(invalid, color = Color(0xFFFFB300)); return }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(v.formatted, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Theme.accent)
        v.toleranceText?.let { Text(it, fontSize = 20.sp, color = Color.Gray) }
    }
    val series = v.standardSeries
    Text(listOfNotNull(if (series == "Link") "Zero-ohm link" else series?.let { "$it standard value" } ?: "Not a standard value, check the reading",
        v.tempco?.let { "$it ppm/K" }).joinToString(" · "), color = if (series != null) Color(0xFF35D07F) else Color(0xFFFFB300), fontSize = 13.sp)
    v.rangeText?.let { Text("Should measure $it", color = Color.Gray, fontSize = 12.sp) }
}

@Composable
private fun Dot(c: BandColor) =
    Box(Modifier.size(18.dp).background(Color(c.display.r.toFloat(), c.display.g.toFloat(), c.display.b.toFloat()), CircleShape))

@Composable
private fun BandEditor(bands: List<BandColor>, change: (List<BandColor>) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Bands", Modifier.weight(1f))
        (3..6).forEach { n -> FilterChip(bands.size == n, { change(resize(bands, n)) }, { Text("$n") }) }
    }
    BandRole.roles(bands.size).forEachIndexed { i, role ->
        var open by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}. ${role.label}", Modifier.weight(1f), color = Color.Gray)
            Box {
                OutlinedButton({ open = true }) { Dot(bands[i]); Spacer(Modifier.width(8.dp)); Text(bands[i].label) }
                DropdownMenu(open, { open = false }) {
                    BandColor.entries.filter { role.allows(it) }.forEach { c ->
                        DropdownMenuItem({ Text(c.label) }, { open = false; change(bands.toMutableList().also { it[i] = c }) }, leadingIcon = { Dot(c) })
                    }
                }
            }
        }
    }
}

/** Keeps the digits, multiplier and tolerance when the band count changes. */
private fun resize(bands: List<BandColor>, n: Int): List<BandColor> {
    if (n == bands.size) return bands
    var mult = BandColor.red; var tol = BandColor.gold; var tc = BandColor.brown
    val digits = ArrayList<BandColor>()
    bands.zip(BandRole.roles(bands.size)).forEach { (b, r) ->
        when (r) { BandRole.DIGIT -> digits += b; BandRole.MULTIPLIER -> mult = b; BandRole.TOLERANCE -> tol = b; BandRole.TEMPCO -> tc = b }
    }
    val want = if (n >= 5) 3 else 2
    while (digits.size < want) digits += BandColor.black
    val out = (digits.take(want) + mult).toMutableList()
    if (n >= 4) out += if (n >= 5 && tol == BandColor.gold) BandColor.brown else tol
    if (n == 6) out += tc
    return out
}
