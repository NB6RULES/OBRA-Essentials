package com.nb6rules.obraessentials.viewer

import android.annotation.SuppressLint
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.nb6rules.obraessentials.AccentButton
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** The same offline Online 3D Viewer page as on iPhone, in a WebView. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ModelsScreen() {
    val ctx = LocalContext.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var model by remember { mutableStateOf<Pair<String, ByteArray>?>(null) }
    var status by remember { mutableStateOf("Open a STEP, Parasolid, STL, OBJ, DXF, glTF, 3MF, Blender… file") }
    var ready by remember { mutableStateOf(false) }
    var zUp by remember { mutableStateOf(true) }

    fun load() {
        val (name, _) = model ?: return
        if (!ready) return
        status = "Loading $name…"
        web?.evaluateJavascript("CS.load('/model/' + encodeURIComponent(${JSONObject.quote(name)}), ${JSONObject.quote(name)})", null)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> c.moveToFirst(); c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) } ?: "model"
        model = name to (ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@rememberLauncherForActivityResult)
        load()
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("3D viewer", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(status, fontSize = 12.sp)
            }
            AccentButton("Open file") { picker.launch(arrayOf("*/*")) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            listOf("Iso", "Front", "Back", "Left", "Right", "Top", "Bottom").forEach { v ->
                TextButton({ web?.evaluateJavascript("CS.setView('${v.lowercase()}')", null) }) { Text(v) }
            }
            TextButton({ web?.evaluateJavascript("CS.fit()", null) }) { Text("Fit") }
            TextButton({ zUp = !zUp; web?.evaluateJavascript("CS.setUp('${if (zUp) "Z" else "Y"}')", null) }) { Text(if (zUp) "Z up" else "Y up") }
        }
        AndroidView({ c ->
            val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(c)).build()
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                addJavascriptInterface(object {
                    @JavascriptInterface fun postMessage(json: String) {
                        val m = runCatching { JSONObject(json) }.getOrNull() ?: return
                        post {
                            when (m.optString("type")) {
                                "ready" -> { ready = true; load() }
                                "loaded" -> {
                                    status = model?.first ?: "Loaded"
                                    zUp = m.optJSONObject("info")?.optString("up") != "Y"
                                }
                                "error" -> status = m.optString("message", "Couldn't open this file")
                            }
                        }
                    }
                }, "csAndroid")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                        if (r.url.path?.startsWith("/model/") == true) {
                            val bytes = model?.second ?: return null
                            return WebResourceResponse("application/octet-stream", null, ByteArrayInputStream(bytes))
                        }
                        return loader.shouldInterceptRequest(r.url)
                    }
                    override fun onPageFinished(v: WebView, url: String) {
                        // Route the iOS message bridge to Android.
                        v.evaluateJavascript("window.webkit={messageHandlers:{cs:{postMessage:function(m){csAndroid.postMessage(JSON.stringify(m))}}}};" +
                            "(window.__csMessages||[]).forEach(function(m){csAndroid.postMessage(JSON.stringify(m))});", null)
                        ready = true; load()
                    }
                }
                loadUrl("https://appassets.androidplatform.net/assets/Viewer/viewer.html")
                web = this
            }
        }, Modifier.fillMaxSize())
    }
}
