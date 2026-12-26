package com.nb6rules.obraessentials.tools

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.nb6rules.obraessentials.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

data class HtmlItem(val dir: File, val title: String, val entry: String, val source: String, val added: Long, val multiFile: Boolean)

/** Imported pages, one folder each under files/HTML. */
object HtmlLibrary {
    private const val META = ".page.json"
    private fun root(c: Context) = File(c.filesDir, "HTML").apply { mkdirs() }

    fun list(c: Context): List<HtmlItem> = root(c).listFiles().orEmpty().mapNotNull { dir ->
        runCatching {
            val j = JSONObject(File(dir, META).readText())
            HtmlItem(dir, j.getString("title"), j.getString("entry"), j.getString("source"), j.getLong("added"), j.getBoolean("multi"))
        }.getOrNull()
    }.sortedByDescending { it.added }

    fun save(i: HtmlItem) = File(i.dir, META).writeText(JSONObject().put("title", i.title).put("entry", i.entry)
        .put("source", i.source).put("added", i.added).put("multi", i.multiFile).toString())

    private fun make(c: Context, source: String, multi: Boolean, fill: (File) -> Pair<String, String>): HtmlItem {
        val dir = File(root(c), UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            val (entry, fallback) = fill(dir)
            val title = HtmlPackage.title(File(dir, entry).readBytes()) ?: fallback
            return HtmlItem(dir, title, entry, source, System.currentTimeMillis(), multi).also(::save)
        } catch (e: Throwable) { dir.deleteRecursively(); throw e }
    }

    private fun target(dir: File, rel: String): File {
        val f = File(dir, rel)
        require(f.canonicalPath.startsWith(dir.canonicalPath + File.separator)) { "Unsafe path in the archive" }
        f.parentFile?.mkdirs()
        return f
    }

    fun displayName(c: Context, uri: Uri) = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "page.html"

    fun importFile(c: Context, uri: Uri): HtmlItem {
        val name = displayName(c, uri)
        val data = c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("$name couldn't be read.")
        val base = name.substringBeforeLast('.').ifEmpty { "Page" }
        if (HtmlPackage.ext(name) == "zip") return make(c, name, true) { dir ->
            val written = ArrayList<String>()
            var total = 0L
            ZipInputStream(data.inputStream()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val rel = HtmlPackage.safeRelativePath(e.name) ?: continue
                    if (e.isDirectory || rel == META) continue
                    target(dir, rel).outputStream().use { total += z.copyTo(it) }
                    require(total < 500_000_000) { "That zip is too large." }
                    written += rel
                }
            }
            (HtmlPackage.entryPage(written) ?: error("There's no web page (.html or .htm) in $name.")) to base
        }
        require(data.isNotEmpty()) { "There's nothing to show: the page is empty." }
        return make(c, name, false) { dir ->
            val file = if (HtmlPackage.isPage(name)) name.replace('/', '-') else "$base.html"
            target(dir, file).writeBytes(data)
            file to base
        }
    }

    fun importPasted(c: Context, html: String): HtmlItem {
        require(html.isNotBlank()) { "There's nothing to show: the page is empty." }
        return make(c, "Clipboard", false) { dir -> File(dir, "page.html").writeText(html); "page.html" to "Pasted page" }
    }

    fun importFolder(c: Context, tree: Uri): HtmlItem {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val name = displayName(c, DocumentsContract.buildDocumentUriUsingTree(tree, rootId))
        return make(c, name, true) { dir ->
            val written = ArrayList<String>()
            fun walk(id: String, prefix: String) {
                require(written.size < 5000) { "That folder has too many files." }
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
                c.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { q ->
                    while (q.moveToNext()) {
                        val rel = prefix + q.getString(1)
                        if (q.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(q.getString(0), "$rel/")
                        else HtmlPackage.safeRelativePath(rel)?.takeIf { it != META }?.let { safe ->
                            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0))
                            c.contentResolver.openInputStream(doc)?.use { input -> target(dir, safe).outputStream().use { input.copyTo(it) } }
                            written += safe
                        }
                    }
                }
            }
            walk(rootId, "")
            (HtmlPackage.entryPage(written) ?: error("There's no web page (.html or .htm) in the folder “$name”.")) to name
        }
    }

    fun share(c: Context, i: HtmlItem) {
        val safe = i.title.map { if (it.isLetterOrDigit() || it in " ._-") it else ' ' }.joinToString("").trim().take(60).ifEmpty { "Page" }
        if (!i.multiFile) return Share.file(c, "$safe.html", File(i.dir, i.entry).readBytes(), "text/html")
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            i.dir.walkTopDown().filter { it.isFile && it.name != META }.forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(i.dir).invariantSeparatorsPath)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
        Share.file(c, "$safe.zip", out.toByteArray(), "application/zip")
    }
}

/** @param incoming a page or zip another app asked us to open. */
@Composable
fun HtmlViewerScreen(incoming: MutableState<Uri?>, back: () -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf(HtmlLibrary.list(ctx)) }
    var open by remember { mutableStateOf<HtmlItem?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<HtmlItem?>(null) }

    fun add(make: () -> HtmlItem) {
        busy = true
        thread {
            runCatching(make).onSuccess { items = HtmlLibrary.list(ctx); open = it }
                .onFailure { error = it.message ?: "Couldn't import that." }
            busy = false
        }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { add { HtmlLibrary.importFile(ctx, it) } } }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> u?.let { add { HtmlLibrary.importFolder(ctx, it) } } }
    LaunchedEffect(incoming.value) { incoming.value?.let { u -> incoming.value = null; open = null; add { HtmlLibrary.importFile(ctx, u) } } }

    open?.let { item -> PageView(item) { open = null }; return }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(back) { Text("‹ Tools") }
        Text("HTML viewer", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("File", Modifier.weight(1f)) { file.launch(arrayOf("text/html", "application/zip", "application/xhtml+xml", "*/*")) }
            AccentButton("Folder", Modifier.weight(1f)) { folder.launch(null) }
            AccentButton("Paste", Modifier.weight(1f)) { pasting = true }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (items.isEmpty()) Text("Open an .html file, a zipped site or a folder, or paste some HTML.", color = Color.Gray)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.dir.name }) { item ->
                var menu by remember { mutableStateOf(false) }
                Card(Modifier.clickable { open = item }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2)
                            Text(item.source, color = Color.Gray, fontSize = 12.sp, maxLines = 1)
                        }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Open") }, { menu = false; open = item })
                                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = item })
                                DropdownMenuItem({ Text("Share") }, { menu = false; thread { HtmlLibrary.share(ctx, item) } })
                                DropdownMenuItem({ Text("Delete") }, { menu = false; item.dir.deleteRecursively(); items = HtmlLibrary.list(ctx) })
                            }
                        }
                    }
                }
            }
        }
    }

    if (pasting) {
        var text by remember { mutableStateOf("") }
        AlertDialog({ pasting = false }, title = { Text("Paste HTML") },
            text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().height(240.dp), placeholder = { Text("<!doctype html>…") }) },
            confirmButton = { TextButton({ pasting = false; add { HtmlLibrary.importPasted(ctx, text) } }, enabled = text.isNotBlank()) { Text("Open") } },
            dismissButton = { TextButton({ pasting = false }) { Text("Cancel") } })
    }
    renaming?.let { item ->
        var text by remember { mutableStateOf(item.title) }
        AlertDialog({ renaming = null }, title = { Text("Rename") }, text = { OutlinedTextField(text, { text = it }, singleLine = true) },
            confirmButton = { TextButton({ if (text.isNotBlank()) HtmlLibrary.save(item.copy(title = text.trim())); renaming = null; items = HtmlLibrary.list(ctx) }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } })
    }
    error?.let { m -> AlertDialog({ error = null }, { TextButton({ error = null }) { Text("OK") } }, title = { Text("HTML viewer") }, text = { Text(m) }) }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PageView(item: HtmlItem, close: () -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var finding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    // Each page gets its own origin, so one page can't read another's storage.
    val host = "p${item.dir.name}.htmlviewer.invalid"
    val home = "https://$host/site/" + Uri.encode(item.entry, "/")
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else close() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(close) { Text("Done") }
            Text(item.title, Modifier.weight(1f), maxLines = 1, fontWeight = FontWeight.SemiBold)
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    fun act(label: String, run: () -> Unit): Pair<String, () -> Unit> = label to run
                    listOf(
                        act("Back") { web?.goBack() }, act("Forward") { web?.goForward() }, act("Reload") { web?.reload() },
                        act("Home") { web?.loadUrl(home) }, act("Find in page") { finding = true },
                        act("View source") { source = File(item.dir, item.entry).readText().take(200_000) },
                        act("Print / save as PDF") {
                            web?.let { ctx.getSystemService(PrintManager::class.java).print(item.title, it.createPrintDocumentAdapter(item.title), PrintAttributes.Builder().build()) }
                        },
                        act("Share") { thread { HtmlLibrary.share(ctx, item) } },
                    ).forEach { (label, run) -> DropdownMenuItem({ Text(label) }, { menu = false; run() }) }
                }
            }
        }
        if (finding) Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it; web?.findAllAsync(it) }, Modifier.weight(1f), singleLine = true, label = { Text("Find") })
            TextButton({ web?.findNext(false) }) { Text("↑") }
            TextButton({ web?.findNext(true) }) { Text("↓") }
            TextButton({ finding = false; web?.clearMatches() }) { Text("✕") }
        }
        AndroidView({ c ->
            val loader = WebViewAssetLoader.Builder().setDomain(host)
                .addPathHandler("/site/", WebViewAssetLoader.InternalStoragePathHandler(c, item.dir)).build()
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webChromeClient = WebChromeClient()   // shows the page's alerts and confirms
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = loader.shouldInterceptRequest(r.url)
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        if (r.url.host == host) return false
                        // Links the user taps open outside; pages can't send themselves elsewhere.
                        if (r.hasGesture() && r.url.scheme in listOf("http", "https", "mailto", "tel"))
                            runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                        return true
                    }
                }
                loadUrl(home)
                web = this
            }
        }, Modifier.fillMaxSize(), onRelease = { it.destroy() })
    }

    source?.let { s ->
        AlertDialog({ source = null }, { TextButton({ source = null }) { Text("Close") } }, title = { Text("Source") },
            text = { SelectionContainer { Text(s, Modifier.verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 11.sp) } })
    }
}
