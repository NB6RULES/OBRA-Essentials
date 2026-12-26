package com.nb6rules.obraessentials.tools

// Port of HTMLPackage.swift: pure logic for imported pages.
object HtmlPackage {
    private val pages = setOf("html", "htm", "xhtml", "shtml")
    fun ext(name: String) = name.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    fun isPage(path: String) = ext(path) in pages

    /** Null for folders, traversal attempts and macOS junk. */
    fun safeRelativePath(name: String): String? {
        val unified = name.replace('\\', '/')
        if (unified.endsWith("/")) return null
        val parts = unified.split('/').filter { it.isNotEmpty() && it != "." }
        val last = parts.lastOrNull() ?: return null
        if (".." in parts || parts[0] == "__MACOSX" || last == ".DS_Store" || last.startsWith("._")) return null
        return parts.joinToString("/")
    }

    /** index pages first, then the shallowest, then alphabetical. */
    fun entryPage(paths: List<String>): String? = paths.filter(::isPage).minWithOrNull(
        compareBy<String> { if (it.substringAfterLast('/').substringBeforeLast('.').lowercase() == "index") 0 else 1 }
            .thenBy { it.count { c -> c == '/' } }.thenBy { it.lowercase() })

    fun title(data: ByteArray): String? {
        val head = String(data, 0, minOf(data.size, 256_000))
        val m = Regex("<title(?:\\s[^>]*)?>(.*?)</title", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(head) ?: return null
        val text = decode(m.groupValues[1].split(Regex("\\s+")).joinToString(" ")).trim()
        return text.take(120).ifEmpty { null }
    }

    private fun decode(s: String): String {
        var out = s
        listOf("&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&nbsp;" to " ",
            "&ndash;" to "–", "&mdash;" to "—", "&middot;" to "·").forEach { out = out.replace(it.first, it.second) }
        out = Regex("&#(x[0-9a-fA-F]{1,6}|[0-9]{1,7});").replace(out) { m ->
            val b = m.groupValues[1]
            val code = if (b.startsWith("x")) b.drop(1).toInt(16) else b.toInt()
            if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
        }
        return out.replace("&amp;", "&")
    }
}
