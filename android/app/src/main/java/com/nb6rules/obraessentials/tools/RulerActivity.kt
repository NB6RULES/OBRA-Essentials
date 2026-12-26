package com.nb6rules.obraessentials.tools

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import java.io.SequenceInputStream
import java.util.Locale

/** The shared on-screen ruler page, full screen. */
class RulerActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val metrics = resources.displayMetrics
        // CSS pixels (dp) per physical millimetre; the page lets the user fine-tune it.
        val perMm = metrics.xdpi / metrics.density / 25.4f
        val shim = String.format(Locale.US,
            "window.pointsPerMillimetre=%.5f;window.webkit={messageHandlers:{closeRuler:{postMessage:function(){obraRuler.close()}}}};\n", perMm)
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        setContentView(WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            addJavascriptInterface(object { @JavascriptInterface fun close() = runOnUiThread { finish() } }, "obraRuler")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                    // Put the screen size and the close button in front of the page's own script.
                    if (r.url.path == "/assets/Tools/ruler.js") return WebResourceResponse("text/javascript", "utf-8",
                        SequenceInputStream(shim.byteInputStream(), assets.open("Tools/ruler.js")))
                    return loader.shouldInterceptRequest(r.url)
                }
            }
            loadUrl("https://appassets.androidplatform.net/assets/Tools/ruler.html")
        })
    }
}
