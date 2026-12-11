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

data class SpeedSample(
    val t: Double, var lat: Double, var lon: Double, var alt: Double, var speed: Double,
    var longAccel: Double, var latAccel: Double, var heading: Double, var distance: Double,
    var hAcc: Double, var fused: Boolean,
)

data class GPSFix(
    val t: Double, val lat: Double, val lon: Double, val alt: Double, val hAcc: Double, val vAcc: Double,
    val speed: Double, val speedAcc: Double, val course: Double, val courseAcc: Double,
) {
    val hasSpeed get() = speed >= 0 && speedAcc >= 0 && speedAcc < 3
    val hasCourse get() = course >= 0 && courseAcc >= 0 && courseAcc < 45
}

data class BaroSample(val t: Double, val rel: Double)

data class SpeedRun(
    val id: String, var name: String, val startMs: Long, var samples: List<SpeedSample>,
    val fixes: List<GPSFix>, val imuUsed: Boolean, var notes: String = "", val baro: List<BaroSample>? = null,
    var driver: String? = null, var runType: String? = null,
) {
    val driverText get() = driver?.trim().orEmpty()
    val runTypeText get() = runType?.trim().orEmpty()
}

val RUN_TYPES = listOf("Acceleration", "Skidpad", "Autocross", "Trackdrive", "Endurance", "Brake test", "Shakedown", "Practice")

enum class SpeedUnit(val label: String, val factor: Double) {
    kmh("km/h", 3.6), mph("mph", 2.2369362921), ms("m/s", 1.0);
    fun convert(v: Double) = v * factor
}

object Geo {
    const val R = 6_371_008.8
    const val g = 9.80665
    fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * R * atan2(sqrt(a), sqrt(1 - a))
    }
}

fun heatColor(t: Double): Int {
    val x = t.coerceIn(0.0, 1.0)
    return android.graphics.Color.HSVToColor(floatArrayOf(((1 - x) * 240).toFloat(), 0.92f, 1f))
}

data class RunStats(
    val duration: Double, val distance: Double, val topSpeed: Double, val avgSpeed: Double,
    val maxAccel: Double, val maxBraking: Double, val maxLateral: Double, val zeroTo100: Double?, val fusedFraction: Double,
)

object RunAnalysis {
    fun stats(r: SpeedRun): RunStats {
        val s = r.samples
        if (s.isEmpty()) return RunStats(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, null, 0.0)
        val dur = max(s.last().t - s.first().t, 0.0)
        val dist = s.last().distance - s.first().distance
        var z100: Double? = null
        for (i in 1 until s.size) if (s[i - 1].speed < 0.5 && s[i].speed >= 0.5) {
            val t0 = s[i].t
            val hit = (i until s.size).takeWhile { s[it].t - t0 < 30 }.firstOrNull { s[it].speed >= 100 / 3.6 }
            if (hit != null) z100 = min(z100 ?: Double.MAX_VALUE, s[hit].t - t0)
        }
        return RunStats(
            dur, dist, s.maxOf { it.speed }, if (dur > 0) dist / dur else 0.0,
            max(0.0, s.maxOf { it.longAccel }), max(0.0, -s.minOf { it.longAccel }), s.maxOf { abs(it.latAccel) },
            z100, s.count { it.fused }.toDouble() / s.size,
        )
    }

    fun formatDuration(sec: Double): String {
        val t = max(0.0, sec); val h = t.toInt() / 3600; val m = (t.toInt() % 3600) / 60
        val s = t - h * 3600 - m * 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%04.1f", h, m, s) else String.format(Locale.US, "%d:%04.1f", m, s)
    }
}

/** Fills speed, distance and accelerations from GPS fixes (GPS-only path, as on iOS). */
object PostProcessor {
    fun interp(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
        if (xs.isEmpty()) return 0.0
        if (x <= xs[0]) return ys[0]
        if (x >= xs.last()) return ys.last()
        var lo = 0; var hi = xs.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (xs[m] <= x) lo = m else hi = m }
        val span = xs[hi] - xs[lo]
        return if (span > 0) ys[lo] + (ys[hi] - ys[lo]) * (x - xs[lo]) / span else ys[lo]
    }

    fun process(samples: List<SpeedSample>, fixes: List<GPSFix>): List<SpeedSample> {
        val s = samples.sortedBy { it.t }
        if (s.isEmpty() || fixes.isEmpty()) return s
        val st = ArrayList<Double>(); val sv = ArrayList<Double>()
        fixes.forEachIndexed { i, f ->
            if (f.hasSpeed) { st += f.t; sv += f.speed } else if (i > 0) {
                val p = fixes[i - 1]; val dt = f.t - p.t
                if (dt > 0.2) { st += f.t; sv += Geo.haversine(p.lat, p.lon, f.lat, f.lon) / dt }
            }
        }
        val ts = st.toDoubleArray(); val vs = sv.toDoubleArray()
        if (ts.isNotEmpty()) s.forEach { if (!it.fused) it.speed = interp(ts, vs, it.t) }
        var d = 0.0; s[0].distance = 0.0
        for (i in 1 until s.size) {
            val dt = s[i].t - s[i - 1].t
            if (dt > 0 && dt < 5) d += 0.5 * (s[i].speed + s[i - 1].speed) * dt
            s[i].distance = d
        }
        if (ts.size >= 3) {
            val at = ArrayList<Double>(); val av = ArrayList<Double>()
            for (i in 1 until ts.size - 1) {
                val dt = ts[i + 1] - ts[i - 1]
                if (dt > 0.2 && dt < 6) { at += ts[i]; av += (vs[i + 1] - vs[i - 1]) / dt }
            }
            if (at.isNotEmpty()) s.forEach { if (!it.fused) it.longAccel = interp(at.toDoubleArray(), av.toDoubleArray(), it.t) }
        }
        return s
    }
}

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
                f("%.3f", st.maxLateral / Geo.g), st.zeroTo100?.let { f("%.3f", it) } ?: "", "",
                if (st.fusedFraction > 0.5) "fused" else "gps").joinToString(",")
        }
        return lines.joinToString("\r\n") + "\r\n"
    }

    /** formats: any of "csv", "gpx", "json". */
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
