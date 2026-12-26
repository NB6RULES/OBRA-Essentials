package com.nb6rules.obraessentials.tools

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.nb6rules.obraessentials.*
import kotlinx.coroutines.delay

@Composable
fun ToolsScreen(pendingPage: MutableState<Uri?>) {
    var tool by rememberSaveable { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    LaunchedEffect(pendingPage.value) { if (pendingPage.value != null) tool = 3 }
    if (tool != 0) BackHandler { tool = 0 }
    when (tool) {
        1 -> DividerTool { tool = 0 }
        2 -> PresentationTimer { tool = 0 }
        3 -> HtmlViewerScreen(pendingPage) { tool = 0 }
        4 -> ResistorScreen { tool = 0 }
        else -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Tools", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Card(Modifier.clickable { tool = 1 }) {
                Text("Voltage divider", fontWeight = FontWeight.Bold)
                Text("Pairs resistors from your own stock", color = Color.Gray)
            }
            Card(Modifier.clickable { tool = 4 }) {
                Text("Resistor reader", fontWeight = FontWeight.Bold)
                Text("Colour bands on through-hole parts, printed codes on SMD parts", color = Color.Gray)
            }
            Card(Modifier.clickable { ctx.startActivity(Intent(ctx, RulerActivity::class.java)) }) {
                Text("Screen ruler", fontWeight = FontWeight.Bold)
                Text("Measure small parts against the screen", color = Color.Gray)
            }
            Card(Modifier.clickable { tool = 3 }) {
                Text("HTML viewer", fontWeight = FontWeight.Bold)
                Text("Open web pages, zipped sites, folders or pasted HTML", color = Color.Gray)
            }
            Card(Modifier.clickable { tool = 2 }) {
                Text("Presentation timer", fontWeight = FontWeight.Bold)
                Text("Time per speaker, total elapsed, each person's time left", color = Color.Gray)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DividerTool(back: () -> Unit) {
    Column {
        TextButton(back) { Text("‹ Tools") }
        AndroidView({ c ->
            val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(c)).build()
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun shouldInterceptRequest(v: WebView, r: android.webkit.WebResourceRequest) = loader.shouldInterceptRequest(r.url)
                }
                loadUrl("https://appassets.androidplatform.net/assets/Tools/divider.html")
            }
        }, Modifier.fillMaxSize())
    }
}

private data class Speaker(val name: String, val minutes: Int)

@Composable
private fun PresentationTimer(back: () -> Unit) {
    val speakers = remember { mutableStateListOf(Speaker("Speaker 1", 3), Speaker("Speaker 2", 3)) }
    var running by remember { mutableStateOf(false) }
    if (running) { TimerRun(speakers) { running = false }; return }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(back) { Text("‹ Tools") }
        Text("Presentation timer", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        speakers.forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(s.name, { speakers[i] = s.copy(name = it) }, Modifier.weight(1f))
                IconButton({ if (s.minutes > 1) speakers[i] = s.copy(minutes = s.minutes - 1) }) { Text("−", fontSize = 22.sp) }
                Text("${s.minutes} min")
                IconButton({ speakers[i] = s.copy(minutes = s.minutes + 1) }) { Text("+", fontSize = 22.sp) }
                IconButton({ if (speakers.size > 1) speakers.removeAt(i) }) { Text("✕") }
            }
        }
        OutlinedButton({ speakers += Speaker("Speaker ${speakers.size + 1}", 3) }) { Text("Add speaker") }
        Text("Total ${speakers.sumOf { it.minutes }} min", color = Color.Gray)
        AccentButton("Start", Modifier.fillMaxWidth()) { running = true }
    }
}

@Composable
private fun TimerRun(speakers: List<Speaker>, stop: () -> Unit) {
    var idx by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    val used = remember { mutableStateListOf<Long>().apply { speakers.forEach { add(0L) } } }
    LaunchedEffect(paused, idx) {
        var last = System.currentTimeMillis()
        while (!paused) { delay(100); val now = System.currentTimeMillis(); used[idx] += now - last; last = now }
    }
    fun mmss(ms: Long): String { val s = kotlin.math.abs(ms) / 1000; return (if (ms < 0) "−" else "") + "%d:%02d".format(s / 60, s % 60) }
    val left = speakers[idx].minutes * 60_000L - used[idx]
    BackHandler(onBack = stop)
    Column(Modifier.fillMaxSize().background(Color.Black).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Elapsed ${mmss(used.sum())} of ${speakers.sumOf { it.minutes }}:00", color = Color.Gray)
        Spacer(Modifier.weight(1f))
        Text(speakers[idx].name, fontSize = 26.sp, color = Color.White)
        Text(mmss(left), fontSize = 96.sp, fontWeight = FontWeight.Bold,
            color = when { left < 0 -> Color(0xFFFF3B30); left < 30_000 -> Color(0xFFFFCC00); else -> Color.White })
        Spacer(Modifier.weight(1f))
        speakers.forEachIndexed { i, s ->
            Text("${s.name}: ${mmss(s.minutes * 60_000L - used[i])} left", color = if (i == idx) Theme.accent else Color.Gray)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 16.dp)) {
            OutlinedButton({ if (idx > 0) idx-- }) { Text("Prev") }
            OutlinedButton({ paused = !paused }) { Text(if (paused) "Resume" else "Pause") }
            OutlinedButton({ if (idx < speakers.size - 1) idx++ }) { Text("Next") }
            OutlinedButton(stop) { Text("End") }
        }
    }
}
