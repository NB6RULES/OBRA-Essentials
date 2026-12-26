package com.nb6rules.obraessentials.gps

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.*

// Same data model and file formats as the iPhone app, so zips move freely between
// the phones and the Windows Run Analyzer.

/** Android colour for the 0…1 heat scale. */
fun heatColor(t: Double): Int = (0xFF000000L or HeatColor.hex(t).toLong(16)).toInt()

// MARK: JSON backup (iOS Codable layout, ISO-8601 dates)

object RunJson {
    private fun iso(ms: Long) = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(ms / 1000 * 1000))

    fun encode(r: SpeedRun): String {
        val o = JSONObject()
        o.put("id", r.id); o.put("name", r.name); o.put("startDate", iso(r.startMs))
        o.put("imuUsed", r.imuUsed); o.put("notes", r.notes)
        r.driver?.let { o.put("driver", it) }; r.runType?.let { o.put("runType", it) }
        o.put("samples", JSONArray().apply {
            r.samples.forEach { p ->
                put(JSONObject().put("t", p.t).put("lat", p.lat).put("lon", p.lon).put("alt", p.alt).put("speed", p.speed)
                    .put("longAccel", p.longAccel).put("latAccel", p.latAccel).put("heading", p.heading)
                    .put("distance", p.distance).put("hAcc", p.hAcc).put("fused", p.fused))
            }
        })
        o.put("fixes", JSONArray().apply {
            r.fixes.forEach { f ->
                put(JSONObject().put("t", f.t).put("lat", f.lat).put("lon", f.lon).put("alt", f.alt).put("hAcc", f.hAcc)
                    .put("vAcc", f.vAcc).put("speed", f.speed).put("speedAcc", f.speedAcc).put("course", f.course).put("courseAcc", f.courseAcc))
            }
        })
        r.baro?.let { b -> o.put("baro", JSONArray().apply { b.forEach { put(JSONObject().put("t", it.t).put("rel", it.rel)) } }) }
        return o.toString()
    }

    fun decode(text: String): SpeedRun {
        val o = JSONObject(text)
        val sa = o.getJSONArray("samples"); val fa = o.optJSONArray("fixes") ?: JSONArray()
        val samples = (0 until sa.length()).map { i ->
            val p = sa.getJSONObject(i)
            SpeedSample(p.getDouble("t"), p.getDouble("lat"), p.getDouble("lon"), p.optDouble("alt", 0.0), p.optDouble("speed", 0.0),
                p.optDouble("longAccel", 0.0), p.optDouble("latAccel", 0.0), p.optDouble("heading", 0.0),
                p.optDouble("distance", 0.0), p.optDouble("hAcc", 0.0), p.optBoolean("fused"))
        }
        val fixes = (0 until fa.length()).map { i ->
            val f = fa.getJSONObject(i)
            GPSFix(f.getDouble("t"), f.getDouble("lat"), f.getDouble("lon"), f.optDouble("alt"), f.optDouble("hAcc"), f.optDouble("vAcc", -1.0),
                f.optDouble("speed", -1.0), f.optDouble("speedAcc", -1.0), f.optDouble("course", -1.0), f.optDouble("courseAcc", -1.0))
        }
        val ba = o.optJSONArray("baro")
        val baro = ba?.let { (0 until it.length()).map { i -> it.getJSONObject(i).let { b -> BaroSample(b.getDouble("t"), b.getDouble("rel")) } } }
        require(samples.size >= 2) { "not a run backup" }
        return SpeedRun(o.getString("id"), o.getString("name"), parseIso(o.getString("startDate")) ?: System.currentTimeMillis(),
            samples, fixes, o.optBoolean("imuUsed"), o.optString("notes", ""), baro,
            o.optString("driver").ifEmpty { null }, o.optString("runType").ifEmpty { null })
    }

    fun parseIso(s: String): Long? = runCatching { Instant.parse(s.trim()).toEpochMilli() }.getOrNull()
}

// MARK: CSV / GPX / zip

object RunExport {
    private fun isoMs(ms: Long) = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(ms))
    private fun f(fmt: String, v: Double) = String.format(Locale.US, fmt, v)

    fun csv(r: SpeedRun, u: SpeedUnit): String {
        val sb = StringBuilder("time_utc,elapsed_s,lat,lon,alt_m,speed_${u.name},speed_ms,long_accel_ms2,lat_accel_ms2,distance_m,heading_deg,gps_acc_m,source\n")
        for (p in r.samples) {
            sb.append(isoMs(r.startMs + (p.t * 1000).roundToLong())).append(',')
                .append(listOf(f("%.3f", p.t), f("%.8f", p.lat), f("%.8f", p.lon), f("%.1f", p.alt), f("%.2f", u.convert(p.speed)),
                    f("%.3f", p.speed), f("%.3f", p.longAccel), f("%.3f", p.latAccel), f("%.2f", p.distance), f("%.1f", p.heading),
                    f("%.1f", p.hAcc), if (p.fused) "fused" else "gps").joinToString(",")).append('\n')
        }
        return sb.toString()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun gpx(r: SpeedRun): String {
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"OBRA Essentials\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("<trk><name>${esc(r.name)}</name>")
        val desc = listOfNotNull(r.driver?.let { "Driver: $it" }, r.runType?.let { "Type: $it" }, r.notes.ifBlank { null })
        if (desc.isNotEmpty()) sb.append("<desc>${esc(desc.joinToString(" | "))}</desc>")
        sb.append("<trkseg>\n")
        for (p in r.samples) {
            sb.append(String.format(Locale.US, "<trkpt lat=\"%.8f\" lon=\"%.8f\"><ele>%.1f</ele>", p.lat, p.lon, p.alt))
            sb.append("<time>${isoMs(r.startMs + (p.t * 1000).roundToLong())}</time>")
            sb.append(String.format(Locale.US, "<extensions><speed>%.3f</speed></extensions></trkpt>\n", p.speed))
        }
        return sb.append("</trkseg></trk>\n</gpx>\n").toString()
    }

    fun fileBase(r: SpeedRun): String {
        val raw = listOf(r.name, r.driverText, r.runTypeText).filter { it.isNotEmpty() }.joinToString(" - ")
        val clean = raw.map { if (it in "/\\:·?*\"<>|\n") '-' else it }.joinToString("").replace(Regex(" +"), " ").trim(' ', '.', '-')
        return clean.take(90).ifEmpty { "Run" }
    }

    private fun field(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun indexCSV(runs: List<SpeedRun>, files: List<String>, u: SpeedUnit): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val lines = mutableListOf("file,name,recorded_local,driver,run_type,notes,duration_s,distance_m,top_speed_${u.name},avg_speed_${u.name},max_accel_g,max_braking_g,max_lateral_g,zero_to_100_kmh_s,75m_s,source")
        runs.forEachIndexed { i, r ->
            val st = RunAnalysis.stats(r)
            lines += listOf(field(files[i]), field(r.name), df.format(Date(r.startMs)), field(r.driverText), field(r.runTypeText),
                field(r.notes.trim()), f("%.1f", st.duration), f("%.1f", st.distance), f("%.2f", u.convert(st.topSpeed)),
                f("%.2f", u.convert(st.avgSpeed)), f("%.3f", st.maxAccel / Geo.g), f("%.3f", st.maxBraking / Geo.g),
                f("%.3f", st.maxLateral / Geo.g), st.zeroTo100?.let { f("%.3f", it) } ?: "", st.best75m?.let { f("%.3f", it) } ?: "",
                if (st.fusedFraction > 0.5) "fused" else "gps").joinToString(",")
        }
        return lines.joinToString("\r\n") + "\r\n"
    }

    /** formats: any of "csv", "gpx", "xlsx", "json". */
    fun zip(runs: List<SpeedRun>, formats: Set<String>, u: SpeedUnit): ByteArray {
        val taken = HashSet<String>(); val bases = ArrayList<String>()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, data: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() }
            val files = ArrayList<Pair<String, ByteArray>>()
            for (r in runs) {
                var b = fileBase(r); var n = 2
                while (!taken.add(b.lowercase())) b = "${fileBase(r)} (${n++})"
                bases += b
                if ("csv" in formats) files += "$b.csv" to csv(r, u).toByteArray()
                if ("gpx" in formats) files += "$b.gpx" to gpx(r).toByteArray()
                if ("xlsx" in formats) files += "$b.xlsx" to ExcelExport.workbook(r, u)
                if ("json" in formats) files += "$b.json" to RunJson.encode(r).toByteArray()
            }
            put("Runs.csv", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + indexCSV(runs, bases, u).toByteArray())
            files.forEach { put(it.first, it.second) }
        }
        return out.toByteArray()
    }
}

object RunImport {
    fun parseCSV(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val f = StringBuilder()
        var q = false; var i = if (text.startsWith("﻿")) 1 else 0
        fun endRow() { row.add(f.toString()); f.clear(); if (!(row.size == 1 && row[0].isEmpty())) rows.add(row); row = ArrayList() }
        while (i < text.length) {
            val c = text[i]
            if (q) { if (c == '"') { if (i + 1 < text.length && text[i + 1] == '"') { f.append('"'); i++ } else q = false } else f.append(c) }
            else when (c) {
                '"' -> q = true
                ',' -> { row.add(f.toString()); f.clear() }
                '\n' -> endRow()
                '\r' -> { if (i + 1 < text.length && text[i + 1] == '\n') i++; endRow() }
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    fun fromCSV(text: String, name: String): SpeedRun {
        val rows = parseCSV(text)
        require(rows.size >= 3) { "no samples" }
        val col = rows[0].withIndex().associate { it.value.trim().lowercase() to it.index }
        val cT = col["elapsed_s"] ?: error("not a run CSV"); val cLat = col["lat"] ?: error("not a run CSV"); val cLon = col["lon"] ?: error("not a run CSV")
        fun num(r: List<String>, c: Int?) = c?.let { r.getOrNull(it)?.trim()?.toDoubleOrNull() }
        val samples = ArrayList<SpeedSample>(); var last = Double.NEGATIVE_INFINITY
        for (r in rows.drop(1)) {
            val t = num(r, cT) ?: continue; val lat = num(r, cLat) ?: continue; val lon = num(r, cLon) ?: continue
            if (t <= last) continue
            val sp = num(r, col["speed_ms"]) ?: num(r, col["speed_kmh"])?.div(3.6) ?: 0.0
            samples += SpeedSample(t, lat, lon, num(r, col["alt_m"]) ?: 0.0, sp, num(r, col["long_accel_ms2"]) ?: 0.0,
                num(r, col["lat_accel_ms2"]) ?: 0.0, num(r, col["heading_deg"]) ?: 0.0, num(r, col["distance_m"]) ?: 0.0,
                num(r, col["gps_acc_m"]) ?: 0.0, col["source"]?.let { r.getOrNull(it)?.trim() == "fused" } ?: false)
            last = t
        }
        require(samples.size >= 2) { "no usable samples" }
        var start = System.currentTimeMillis()
        col["time_utc"]?.let { c -> RunJson.parseIso(rows[1][c])?.let { start = it - (samples[0].t * 1000).toLong() } }
        return SpeedRun(UUID.randomUUID().toString().uppercase(), name, start, samples, emptyList(), samples.any { it.fused })
    }

    /** Returns runs and problems from a zip, .csv or .json. */
    fun fromFile(data: ByteArray, fileName: String): Pair<List<SpeedRun>, List<String>> {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val base = fileName.substringBeforeLast('.')
        return try {
            when (ext) {
                "csv" -> listOf(fromCSV(String(data), base)) to emptyList()
                "json" -> listOf(RunJson.decode(String(data))) to emptyList()
                else -> fromZip(data)
            }
        } catch (e: Exception) { emptyList<SpeedRun>() to listOf("$fileName: ${e.message}") }
    }

    private fun fromZip(data: ByteArray): Pair<List<SpeedRun>, List<String>> {
        val members = LinkedHashMap<String, MutableMap<String, ByteArray>>()
        var index = emptyMap<String, Map<String, String>>()
        ZipInputStream(data.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || e.name.contains("__MACOSX")) continue
                val file = e.name.substringAfterLast('/')
                if (file.startsWith(".")) continue
                val bytes = z.readBytes()
                if (file.equals("runs.csv", true)) {
                    val rows = parseCSV(String(bytes)); val h = rows.firstOrNull() ?: continue; val fc = h.indexOf("file")
                    if (fc >= 0) index = rows.drop(1).filter { fc < it.size }.associate { r -> r[fc] to h.withIndex().associate { it.value to (r.getOrNull(it.index) ?: "") } }
                } else {
                    val ext = file.substringAfterLast('.', "").lowercase()
                    if (ext in setOf("json", "csv", "xlsx", "gpx")) members.getOrPut(file.substringBeforeLast('.')) { HashMap() }[ext] = bytes
                }
            }
        }
        require(members.isNotEmpty()) { "There are no runs in this zip." }
        val runs = ArrayList<SpeedRun>(); val problems = ArrayList<String>()
        for ((base, ex) in members) {
            try {
                val r = ex["json"]?.let { RunJson.decode(String(it)) } ?: ex["csv"]?.let { fromCSV(String(it), base) }
                if (r == null) { problems += "$base: only Excel or GPX in the zip. Save it again as CSV or full backup."; continue }
                index[base]?.let { row ->
                    row["name"]?.ifBlank { null }?.let { r.name = it }
                    r.driver = row["driver"]?.ifBlank { null } ?: r.driver
                    r.runType = row["run_type"]?.ifBlank { null } ?: r.runType
                    row["notes"]?.ifBlank { null }?.let { r.notes = it }
                }
                runs += r
            } catch (e: Exception) { problems += "$base: ${e.message}" }
        }
        return runs to problems
    }
}
