package com.nb6rules.obraessentials.gps

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Port of XLSXWriter.swift: a small .xlsx writer with native scatter charts.

enum class XStyle { NORMAL, HEADER, DATETIME, DP2, DP7, DP1, TITLE, NOTE, DP3, BOLD, SUBTITLE, DP0 }

sealed class XCell {
    object Empty : XCell()
    data class Text(val s: String, val style: XStyle) : XCell()
    data class Num(val v: Double, val style: XStyle) : XCell()
}

fun xt(s: String, st: XStyle = XStyle.NORMAL): XCell = XCell.Text(s, st)
fun xn(v: Double?, st: XStyle = XStyle.DP2): XCell = if (v != null && v.isFinite()) XCell.Num(v, st) else XCell.Empty

class XRef(val sheet: String, val col: Int, val firstRow: Int, val lastRow: Int) {
    val formula: String get() {
        val c = XlsxWorkbook.colName(col)
        return "'${sheet.replace("'", "''")}'!\$$c\$${firstRow + 1}:\$$c\$${lastRow + 1}"
    }
}

class XSeries(val name: String, val x: XRef, val y: XRef, val xValues: List<Double>, val yValues: List<Double>,
              val color: String, val lineWidthPt: Double = 1.75, val markerSize: Int = 0)

class XChart(val title: String, val xTitle: String, val yTitle: String, val series: List<XSeries>,
             val col: Int, val row: Int, val widthPx: Int, val heightPx: Int, val markersOnly: Boolean = false,
             val xMin: Double? = null, val xMax: Double? = null, val yMin: Double? = null, val yMax: Double? = null,
             val legend: Boolean = true)

class XSheet(val name: String) {
    val rows = sortedMapOf<Int, MutableList<XCell>>()
    val widths = sortedMapOf<Int, Double>()
    var freezeRows = 0
    val charts = ArrayList<XChart>()
    fun set(row: Int, vararg cells: XCell) { rows[row] = cells.toMutableList() }
    fun setAt(row: Int, col: Int, cell: XCell) {
        val r = rows.getOrPut(row) { ArrayList() }
        while (r.size <= col) r.add(XCell.Empty)
        r[col] = cell
    }
}

class XlsxWorkbook(private val title: String) {
    private val sheets = ArrayList<XSheet>()
    fun addSheet(name: String) = XSheet(name).also { sheets += it }

    fun data(nowIso: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        val zip = ZipOutputStream(bytes)
        fun add(path: String, s: String) { zip.putNextEntry(ZipEntry(path)); zip.write(s.toByteArray()); zip.closeEntry() }

        val strings = LinkedHashMap<String, Int>()
        val sheetXml = ArrayList<String>()
        val drawings = ArrayList<Pair<String, String>>()     // drawing xml, rels
        val sheetDrawing = HashMap<Int, Int>()
        val charts = ArrayList<String>()

        sheets.forEachIndexed { si, sheet ->
            if (sheet.charts.isNotEmpty()) {
                val anchors = StringBuilder(); val rels = StringBuilder()
                sheet.charts.forEachIndexed { i, c ->
                    charts += chartXml(c)
                    val n = charts.size; val rid = i + 1
                    rels.append("<Relationship Id=\"rId$rid\" Type=\"$REL/chart\" Target=\"../charts/chart$n.xml\"/>")
                    anchors.append("<xdr:oneCellAnchor><xdr:from><xdr:col>${c.col}</xdr:col><xdr:colOff>0</xdr:colOff><xdr:row>${c.row}</xdr:row><xdr:rowOff>0</xdr:rowOff></xdr:from>")
                    anchors.append("<xdr:ext cx=\"${c.widthPx * 9525}\" cy=\"${c.heightPx * 9525}\"/>")
                    anchors.append("<xdr:graphicFrame macro=\"\"><xdr:nvGraphicFramePr><xdr:cNvPr id=\"${i + 2}\" name=\"Chart $n\"/><xdr:cNvGraphicFramePr/></xdr:nvGraphicFramePr><xdr:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/></xdr:xfrm><a:graphic><a:graphicData uri=\"$CHART_NS\"><c:chart r:id=\"rId$rid\"/></a:graphicData></a:graphic></xdr:graphicFrame>")
                    anchors.append("<xdr:clientData/></xdr:oneCellAnchor>")
                }
                drawings += (HEAD + "<xdr:wsDr xmlns:xdr=\"http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing\" xmlns:a=\"$A_NS\" xmlns:r=\"$REL\" xmlns:c=\"$CHART_NS\">$anchors</xdr:wsDr>") to
                    (HEAD + "<Relationships xmlns=\"$PKG_REL\">$rels</Relationships>")
                sheetDrawing[si] = drawings.size
            }
            sheetXml += worksheetXml(sheet, si in sheetDrawing) { s -> strings.getOrPut(s) { strings.size } }
        }

        val ct = StringBuilder(HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
        ct.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        fun over(part: String, type: String) { ct.append("<Override PartName=\"/$part\" ContentType=\"application/vnd.openxmlformats-$type+xml\"/>") }
        over("xl/workbook.xml", "officedocument.spreadsheetml.sheet.main")
        sheets.indices.forEach { over("xl/worksheets/sheet${it + 1}.xml", "officedocument.spreadsheetml.worksheet") }
        over("xl/styles.xml", "officedocument.spreadsheetml.styles")
        over("xl/sharedStrings.xml", "officedocument.spreadsheetml.sharedStrings")
        drawings.indices.forEach { over("xl/drawings/drawing${it + 1}.xml", "officedocument.drawing") }
        charts.indices.forEach { over("xl/charts/chart${it + 1}.xml", "officedocument.drawingml.chart") }
        over("docProps/core.xml", "package.core-properties")
        over("docProps/app.xml", "officedocument.extended-properties")
        add("[Content_Types].xml", "$ct</Types>")

        add("_rels/.rels", HEAD + "<Relationships xmlns=\"$PKG_REL\"><Relationship Id=\"rId1\" Type=\"$REL/officeDocument\" Target=\"xl/workbook.xml\"/><Relationship Id=\"rId2\" Type=\"$PKG_REL/metadata/core-properties\" Target=\"docProps/core.xml\"/><Relationship Id=\"rId3\" Type=\"$REL/extended-properties\" Target=\"docProps/app.xml\"/></Relationships>")
        add("docProps/core.xml", HEAD + "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"><dc:title>${esc(title)}</dc:title><dc:creator>OBRA Essentials</dc:creator><dcterms:created xsi:type=\"dcterms:W3CDTF\">$nowIso</dcterms:created><dcterms:modified xsi:type=\"dcterms:W3CDTF\">$nowIso</dcterms:modified></cp:coreProperties>")
        add("docProps/app.xml", HEAD + "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\"><Application>OBRA Essentials</Application></Properties>")

        add("xl/workbook.xml", HEAD + "<workbook xmlns=\"$MAIN\" xmlns:r=\"$REL\"><bookViews><workbookView activeTab=\"0\"/></bookViews><sheets>" +
            sheets.mapIndexed { i, s -> "<sheet name=\"${esc(s.name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }.joinToString("") + "</sheets></workbook>")
        add("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"$PKG_REL\">" +
            sheets.indices.joinToString("") { "<Relationship Id=\"rId${it + 1}\" Type=\"$REL/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>" } +
            "<Relationship Id=\"rId${sheets.size + 1}\" Type=\"$REL/styles\" Target=\"styles.xml\"/><Relationship Id=\"rId${sheets.size + 2}\" Type=\"$REL/sharedStrings\" Target=\"sharedStrings.xml\"/></Relationships>")
        add("xl/styles.xml", STYLES)
        sheetXml.forEachIndexed { i, x -> add("xl/worksheets/sheet${i + 1}.xml", x) }
        sheetDrawing.forEach { (si, d) ->
            add("xl/worksheets/_rels/sheet${si + 1}.xml.rels", HEAD + "<Relationships xmlns=\"$PKG_REL\"><Relationship Id=\"rId1\" Type=\"$REL/drawing\" Target=\"../drawings/drawing$d.xml\"/></Relationships>")
        }
        drawings.forEachIndexed { i, (x, r) -> add("xl/drawings/drawing${i + 1}.xml", x); add("xl/drawings/_rels/drawing${i + 1}.xml.rels", r) }
        charts.forEachIndexed { i, x -> add("xl/charts/chart${i + 1}.xml", x) }
        add("xl/sharedStrings.xml", HEAD + "<sst xmlns=\"$MAIN\" count=\"${strings.size}\" uniqueCount=\"${strings.size}\">" +
            strings.keys.joinToString("") { "<si><t xml:space=\"preserve\">${esc(it)}</t></si>" } + "</sst>")
        zip.close()
        return bytes.toByteArray()
    }

    private fun worksheetXml(sheet: XSheet, drawing: Boolean, sst: (String) -> Int): String {
        val maxCol = maxOf(1, sheet.rows.values.maxOfOrNull { it.size } ?: 1)
        val lastRow = (if (sheet.rows.isEmpty()) 0 else sheet.rows.lastKey()) + 1
        val o = StringBuilder(HEAD)
        o.append("<worksheet xmlns=\"$MAIN\" xmlns:r=\"$REL\"><dimension ref=\"A1:${colName(maxCol - 1)}$lastRow\"/>")
        if (sheet.freezeRows > 0) {
            val top = "A${sheet.freezeRows + 1}"
            o.append("<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"${sheet.freezeRows}\" topLeftCell=\"$top\" activePane=\"bottomLeft\" state=\"frozen\"/><selection pane=\"bottomLeft\" activeCell=\"$top\" sqref=\"$top\"/></sheetView></sheetViews>")
        } else o.append("<sheetViews><sheetView workbookViewId=\"0\"/></sheetViews>")
        o.append("<sheetFormatPr defaultRowHeight=\"15\"/>")
        if (sheet.widths.isNotEmpty()) {
            o.append("<cols>")
            sheet.widths.forEach { (c, w) -> o.append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"${String.format(Locale.US, "%.2f", w)}\" customWidth=\"1\"/>") }
            o.append("</cols>")
        }
        o.append("<sheetData>")
        val names = (0 until maxCol).map { colName(it) }
        for ((r, cells) in sheet.rows) {
            val rn = r + 1
            o.append("<row r=\"$rn\">")
            cells.forEachIndexed { c, cell ->
                when (cell) {
                    XCell.Empty -> {}
                    is XCell.Text -> o.append("<c r=\"${names[c]}$rn\" s=\"${cell.style.ordinal}\" t=\"s\"><v>${sst(cell.s)}</v></c>")
                    is XCell.Num -> o.append("<c r=\"${names[c]}$rn\" s=\"${cell.style.ordinal}\"><v>${num(cell.v, cell.style)}</v></c>")
                }
            }
            o.append("</row>")
        }
        o.append("</sheetData><pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/>")
        if (drawing) o.append("<drawing r:id=\"rId1\"/>")
        o.append("</worksheet>")
        return o.toString()
    }

    private fun chartXml(c: XChart): String {
        val x = StringBuilder(HEAD)
        x.append("<c:chartSpace xmlns:c=\"$CHART_NS\" xmlns:a=\"$A_NS\" xmlns:r=\"$REL\"><c:roundedCorners val=\"0\"/><c:chart>")
        x.append(titleXml(c.title, 1400))
        x.append("<c:autoTitleDeleted val=\"0\"/><c:plotArea><c:layout/><c:scatterChart><c:scatterStyle val=\"lineMarker\"/><c:varyColors val=\"0\"/>")
        c.series.forEachIndexed { i, s ->
            x.append("<c:ser><c:idx val=\"$i\"/><c:order val=\"$i\"/><c:tx><c:v>${esc(s.name)}</c:v></c:tx>")
            if (c.markersOnly) {
                x.append("<c:spPr><a:ln w=\"19050\"><a:noFill/></a:ln></c:spPr>")
                x.append("<c:marker><c:symbol val=\"circle\"/><c:size val=\"${s.markerSize.coerceIn(2, 72)}\"/><c:spPr><a:solidFill><a:srgbClr val=\"${s.color}\"/></a:solidFill><a:ln w=\"3175\"><a:noFill/></a:ln></c:spPr></c:marker>")
            } else {
                x.append("<c:spPr><a:ln w=\"${(s.lineWidthPt * 12700).toInt()}\" cap=\"rnd\"><a:solidFill><a:srgbClr val=\"${s.color}\"/></a:solidFill><a:round/></a:ln></c:spPr><c:marker><c:symbol val=\"none\"/></c:marker>")
            }
            x.append("<c:xVal>${numRef(s.x, s.xValues)}</c:xVal><c:yVal>${numRef(s.y, s.yValues)}</c:yVal><c:smooth val=\"0\"/></c:ser>")
        }
        x.append("<c:axId val=\"500000001\"/><c:axId val=\"500000002\"/></c:scatterChart>")
        x.append(axisXml(500000001, 500000002, "b", c.xTitle, c.xMin, c.xMax))
        x.append(axisXml(500000002, 500000001, "l", c.yTitle, c.yMin, c.yMax))
        x.append("<c:spPr><a:noFill/><a:ln><a:noFill/></a:ln></c:spPr></c:plotArea>")
        if (c.legend) x.append("<c:legend><c:legendPos val=\"b\"/><c:overlay val=\"0\"/></c:legend>")
        x.append("<c:plotVisOnly val=\"1\"/><c:dispBlanksAs val=\"gap\"/></c:chart>")
        x.append("<c:spPr><a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:ln w=\"9525\"><a:solidFill><a:srgbClr val=\"D9D9D9\"/></a:solidFill></a:ln></c:spPr></c:chartSpace>")
        return x.toString()
    }

    private fun titleXml(text: String, size: Int) =
        "<c:title><c:tx><c:rich><a:bodyPr/><a:lstStyle/><a:p><a:pPr><a:defRPr sz=\"$size\" b=\"1\"/></a:pPr><a:r><a:rPr lang=\"en-GB\" sz=\"$size\" b=\"1\"/><a:t>${esc(text)}</a:t></a:r></a:p></c:rich></c:tx><c:overlay val=\"0\"/></c:title>"

    private fun axisXml(id: Int, cross: Int, pos: String, title: String, min: Double?, max: Double?): String {
        var x = "<c:valAx><c:axId val=\"$id\"/><c:scaling><c:orientation val=\"minMax\"/>"
        if (max != null) x += "<c:max val=\"${num(max, XStyle.NORMAL)}\"/>"
        if (min != null) x += "<c:min val=\"${num(min, XStyle.NORMAL)}\"/>"
        x += "</c:scaling><c:delete val=\"0\"/><c:axPos val=\"$pos\"/>"
        x += "<c:majorGridlines><c:spPr><a:ln w=\"6350\"><a:solidFill><a:srgbClr val=\"E3E3E3\"/></a:solidFill></a:ln></c:spPr></c:majorGridlines>"
        x += titleXml(title, 1000)
        x += "<c:numFmt formatCode=\"General\" sourceLinked=\"0\"/><c:majorTickMark val=\"out\"/><c:minorTickMark val=\"none\"/><c:tickLblPos val=\"low\"/>"
        x += "<c:spPr><a:ln w=\"9525\"><a:solidFill><a:srgbClr val=\"8C8C8C\"/></a:solidFill></a:ln></c:spPr>"
        x += "<c:crossAx val=\"$cross\"/><c:crosses val=\"autoZero\"/><c:crossBetween val=\"midCat\"/></c:valAx>"
        return x
    }

    private fun numRef(ref: XRef, values: List<Double>): String {
        val x = StringBuilder("<c:numRef><c:f>${esc(ref.formula)}</c:f><c:numCache><c:formatCode>General</c:formatCode><c:ptCount val=\"${values.size}\"/>")
        values.forEachIndexed { i, v -> if (v.isFinite()) x.append("<c:pt idx=\"$i\"><c:v>${num(v, XStyle.NORMAL)}</c:v></c:pt>") }
        return x.append("</c:numCache></c:numRef>").toString()
    }

    private fun esc(s: String): String {
        val o = StringBuilder(s.length)
        for (ch in s) when (ch) {
            '&' -> o.append("&amp;"); '<' -> o.append("&lt;"); '>' -> o.append("&gt;")
            '"' -> o.append("&quot;"); '\'' -> o.append("&apos;")
            else -> if (ch.code >= 0x20 || ch == '\n' || ch == '\t' || ch == '\r') o.append(ch)
        }
        return o.toString()
    }

    companion object {
        private const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val PKG_REL = "http://schemas.openxmlformats.org/package/2006/relationships"
        private const val CHART_NS = "http://schemas.openxmlformats.org/drawingml/2006/chart"
        private const val A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"

        fun colName(index: Int): String {
            var n = index + 1
            var s = ""
            while (n > 0) { val r = (n - 1) % 26; s = ('A' + r) + s; n = (n - 1) / 26 }
            return s
        }

        fun num(v: Double, style: XStyle): String {
            if (!v.isFinite()) return "0"
            val digits = when (style) { XStyle.DP7 -> 8; XStyle.DATETIME -> 9; XStyle.DP0 -> 0; else -> 4 }
            var s = String.format(Locale.US, "%.${digits}f", v)
            if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
            return if (s == "-0") "0" else s
        }

        private fun font(extra: String, size: Int, color: String) =
            "<font>$extra<sz val=\"$size\"/><color rgb=\"$color\"/><name val=\"Calibri\"/><family val=\"2\"/></font>"

        private fun xf(fmt: Int, font: Int = 0, fill: Int = 0) =
            "<xf numFmtId=\"$fmt\" fontId=\"$font\" fillId=\"$fill\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\" applyFill=\"1\"/>"

        private val STYLES = HEAD + "<styleSheet xmlns=\"$MAIN\"><numFmts count=\"5\">" +
            "<numFmt numFmtId=\"164\" formatCode=\"yyyy\\-mm\\-dd\\ hh:mm:ss.000\"/><numFmt numFmtId=\"165\" formatCode=\"0.00\"/>" +
            "<numFmt numFmtId=\"166\" formatCode=\"0.0000000\"/><numFmt numFmtId=\"167\" formatCode=\"0.0\"/><numFmt numFmtId=\"168\" formatCode=\"0.000\"/></numFmts>" +
            "<fonts count=\"5\">" + font("", 11, "FF000000") + font("<b/>", 11, "FFFFFFFF") + font("<b/>", 18, "FFFF6A12") +
            font("<i/>", 10, "FF7F7F7F") + font("<b/>", 11, "FF000000") + "</fonts>" +
            "<fills count=\"3\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill>" +
            "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF2B2D33\"/><bgColor indexed=\"64\"/></patternFill></fill></fills>" +
            "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
            "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"12\">" +
            xf(0) + xf(0, 1, 2) + xf(164) + xf(165) + xf(166) + xf(167) + xf(0, 2) + xf(0, 3) + xf(168) + xf(0, 4) + xf(0, 4) + xf(1) +
            "</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
    }
}
