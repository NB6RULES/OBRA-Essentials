package com.nb6rules.obraessentials.gps

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.*

// Port of RunExcelExporter.swift.
object ExcelExport {
    private const val BANDS = 6

    fun workbook(run: SpeedRun, unit: SpeedUnit, skip: IdleSkip = IdleSkip()): ByteArray {
        val wb = XlsxWorkbook(run.name)
        val stats = RunAnalysis.stats(run)
        val u = unit.label
        val s = run.samples
        val lat0 = s.firstOrNull()?.lat ?: run.fixes.firstOrNull()?.lat ?: 0.0
        val lon0 = s.firstOrNull()?.lon ?: run.fixes.firstOrNull()?.lon ?: 0.0
        val frame = Geo.LocalFrame(lat0, lon0)
        fun conv(v: Double) = unit.convert(v)
        fun f0(v: Double) = String.format(Locale.US, "%.0f", v)
        fun round3(v: Double) = (v * 1000).roundToLong() / 1000.0
        fun serial(ms: Double) = (ms + TimeZone.getDefault().getOffset(ms.toLong())) / 86_400_000.0 + 25569

        val sum = wb.addSheet("Summary")
        sum.widths.putAll(mapOf(0 to 34.0, 1 to 24.0, 2 to 10.0))
        sum.set(0, xt("OBRA Essentials · Speed run", XStyle.TITLE))
        sum.set(1, xt(run.name, XStyle.SUBTITLE))
        sum.set(2, xt("Recorded", XStyle.BOLD), xn(serial(run.startMs.toDouble()), XStyle.DATETIME))
        sum.set(3, xt("Data source", XStyle.BOLD), xt(if (stats.fusedFraction > 0.5) "GPS + IMU fusion (10 Hz)" else "GPS only"))
        var r = 4
        fun info(label: String, v: String) { sum.set(r++, xt(label, XStyle.BOLD), xt(v)) }
        if (run.driverText.isNotEmpty()) info("Driver", run.driverText)
        if (run.runTypeText.isNotEmpty()) info("Run type", run.runTypeText)
        if (run.notesText.isNotEmpty()) info("Notes", run.notesText.lines().filter { it.isNotBlank() }.joinToString("; "))
        r++
        sum.set(r++, xt("Statistic", XStyle.HEADER), xt("Value", XStyle.HEADER), xt("Unit", XStyle.HEADER))
        fun stat(label: String, v: Double?, unitLabel: String, st: XStyle = XStyle.DP2) {
            sum.set(r++, xt(label, XStyle.BOLD), if (v != null && v.isFinite()) xn(v, st) else xt("—"), xt(unitLabel))
        }
        stat("Duration", stats.duration, "s", XStyle.DP1)
        info("Duration (h:mm:ss)", RunAnalysis.formatDuration(stats.duration))
        stat("Distance", stats.distance, "m", XStyle.DP1)
        stat("Distance", stats.distance / 1000, "km", XStyle.DP3)
        stat("Top speed", conv(stats.topSpeed), u)
        stat("Top speed at", stats.topSpeedTime, "s", XStyle.DP1)
        stat("Average speed", conv(stats.avgSpeed), u)
        stat("Moving average speed", conv(stats.movingAvgSpeed), u)
        stat("Moving time", stats.movingTime, "s", XStyle.DP1)
        stat("Max acceleration", stats.maxAccel / Geo.g, "g", XStyle.DP3)
        stat("Max braking", stats.maxBraking / Geo.g, "g", XStyle.DP3)
        stat("Max lateral", stats.maxLateral / Geo.g, "g", XStyle.DP3)
        stat("Min elevation", stats.minElevation, "m", XStyle.DP1)
        stat("Max elevation", stats.maxElevation, "m", XStyle.DP1)
        stat("Total climb", stats.climb, "m", XStyle.DP1)
        stat("Total descent", stats.descent, "m", XStyle.DP1)
        info("Elevation source", if (stats.barometer) "Barometer, anchored to GPS" else "GPS altitude (smoothed)")
        stat("0–100 km/h", stats.zeroTo100, "s", XStyle.DP3)
        stat("75 m from launch", stats.best75m, "s", XStyle.DP3)
        stat("75 m trap speed", stats.best75mTrapSpeed?.let { conv(it) }, u)
        stat("Samples", stats.sampleCount.toDouble(), "", XStyle.DP0)
        stat("Sample rate", stats.sampleRate, "Hz", XStyle.DP1)
        stat("GPS fixes", stats.fixCount.toDouble(), "", XStyle.DP0)
        val idle = IdleFilter.apply(s, skip)
        if (skip.enabled) stat("Stops skipped in charts", idle.skippedTime, "s", XStyle.DP1)
        r++
        sum.set(r++, xt("Speed bands (track colours)", XStyle.HEADER), xt("From ($u)", XStyle.HEADER), xt("To ($u)", XStyle.HEADER))
        val bands = RunAnalysis.bands(stats.topSpeed, BANDS)
        for (b in bands) sum.set(r++, xt("Band ${b.index + 1} · #${HeatColor.hex(b.heat)}"), xn(conv(b.lower), XStyle.DP1), xn(conv(b.upper), XStyle.DP1))
        r++
        listOf(
            "Sheets: Charts (native Excel charts) · Data (every sample) · GPS fixes (raw phone GPS) · Chart data (series behind the charts).",
            "Coordinates are WGS84. X/Y are metres east/north of the first point. Elevation is metres above sea level.",
            "Long accel: + = speeding up. Lat accel: + = to the left. 1 g = 9.80665 m/s².",
            "75 m / 0–100 times are measured from the moment the car pulls away (0.5 m/s).",
        ).forEach { sum.set(r++, xt(it, XStyle.NOTE)) }

        val cd = wb.addSheet("Chart data")
        cd.freezeRows = 1
        val keptIdx = s.indices.filter { idle.kept[it] }
        val idx = RunAnalysis.strideIndices(keptIdx.size, 3000).map { keptIdx[it] }
        val timeLabel = if (skip.enabled) "Time, stops skipped (s)" else "Time (s)"
        cd.set(0, *listOf(timeLabel, "Speed ($u)", "Long accel (g)", "Lat accel (g)", "Distance (m)", "Elevation (m)", "Real time (s)")
            .map { xt(it, XStyle.HEADER) }.toTypedArray())
        val w = if (stats.sampleRate > 5) 3 else 1
        val smoothLong = RunAnalysis.movingAverage(DoubleArray(s.size) { s[it].longAccel }, w)
        val smoothLat = RunAnalysis.movingAverage(DoubleArray(s.size) { s[it].latAccel }, w)
        val tV = idx.map { round3(idle.activeT[it]) }
        val vV = idx.map { round3(conv(s[it].speed)) }
        val lV = idx.map { round3(smoothLong[it] / Geo.g) }
        val aV = idx.map { round3(smoothLat[it] / Geo.g) }
        val dV = idx.map { round3(s[it].distance) }
        val eV = idx.map { round3(s[it].alt) }
        idx.forEachIndexed { k, i ->
            cd.set(k + 1, xn(tV[k], XStyle.DP3), xn(vV[k]), xn(lV[k], XStyle.DP3), xn(aV[k], XStyle.DP3), xn(dV[k]), xn(eV[k]), xn(round3(s[i].t), XStyle.DP3))
        }
        listOf(14.0, 12.0, 13.0, 13.0, 13.0, 13.0, 12.0).forEachIndexed { i, v -> cd.widths[i] = v }

        val bandX = List(BANDS) { ArrayList<Double>() }
        val bandY = List(BANDS) { ArrayList<Double>() }
        var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (i in RunAnalysis.strideIndices(s.size, 5000)) {
            val x = frame.x(s[i].lon); val y = frame.y(s[i].lat)
            val b = RunAnalysis.bandIndex(s[i].speed, stats.topSpeed, BANDS)
            bandX[b] += round3(x); bandY[b] += round3(y)
            minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
        }
        fun range(b: Int) = "${f0(conv(bands[b].lower))}–${f0(conv(bands[b].upper))} $u"
        val col0 = 8
        for (b in 0 until BANDS) {
            val c = col0 + 2 * b
            cd.setAt(0, c, xt("Band ${b + 1} X (m) · ${range(b)}", XStyle.HEADER))
            cd.setAt(0, c + 1, xt("Band ${b + 1} Y (m)", XStyle.HEADER))
            cd.widths[c] = 12.0; cd.widths[c + 1] = 12.0
            bandX[b].forEachIndexed { k, v -> cd.setAt(k + 1, c, xn(v)); cd.setAt(k + 1, c + 1, xn(bandY[b][k])) }
        }

        val ch = wb.addSheet("Charts")
        ch.widths[0] = 2.0
        ch.set(0, XCell.Empty, xt("Charts use the 'Chart data' sheet. Track: X/Y metres from the start, coloured by speed band.", XStyle.NOTE))
        val last = max(idx.size, 1)
        fun ref(col: Int) = XRef("Chart data", col, 1, last)
        val tMax = tV.lastOrNull()?.takeIf { it > 0 } ?: 1.0
        val dMax = max(dV.lastOrNull() ?: 1.0, 1.0)
        val tail = if (skip.enabled) " (stops skipped)" else ""
        ch.charts += XChart("Speed vs time$tail", timeLabel, "Speed ($u)",
            listOf(XSeries("Speed ($u)", ref(0), ref(1), tV, vV, "FF6A12", 2.0)),
            1, 2, 960, 380, xMin = 0.0, xMax = tMax, yMin = 0.0, legend = false)
        ch.charts += XChart("Acceleration vs time$tail", timeLabel, "Acceleration (g)",
            listOf(XSeries("Longitudinal (g)", ref(0), ref(2), tV, lV, "1F77FF", 1.5),
                   XSeries("Lateral (g)", ref(0), ref(3), tV, aV, "21B573", 1.5)),
            1, 22, 960, 380, xMin = 0.0, xMax = tMax)
        ch.charts += XChart("Speed vs distance", "Distance (m)", "Speed ($u)",
            listOf(XSeries("Speed ($u)", ref(4), ref(1), dV, vV, "C2185B", 2.0)),
            1, 42, 960, 380, xMin = 0.0, xMax = dMax, yMin = 0.0, legend = false)
        if (eV.isNotEmpty()) {
            val lo = eV.min(); val hi = eV.max(); val pad = max((hi - lo) * 0.15, 1.0)
            ch.charts += XChart("Elevation vs distance", "Distance (m)", "Elevation (m)",
                listOf(XSeries("Elevation (m)", ref(4), ref(5), dV, eV, "6D4C41", 2.0)),
                1, 62, 960, 380, xMin = 0.0, xMax = dMax, yMin = floor(lo - pad), yMax = ceil(hi + pad), legend = false)
        }
        val track = (0 until BANDS).filter { bandX[it].isNotEmpty() }.map { b ->
            val c = col0 + 2 * b; val n = bandX[b].size
            XSeries(range(b), XRef("Chart data", c, 1, n), XRef("Chart data", c + 1, 1, n), bandX[b], bandY[b], HeatColor.hex(bands[b].heat), markerSize = 4)
        }
        if (track.isNotEmpty()) {
            val half = maxOf(maxX - minX, maxY - minY, 10.0) * 1.08 / 2
            val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
            val raw = max(half * 2, 1.0) / 8
            val mag = 10.0.pow(floor(log10(raw)))
            val n = raw / mag
            val step = mag * (if (n < 1.5) 1 else if (n < 3.5) 2 else if (n < 7.5) 5 else 10)
            ch.charts += XChart("Track · path travelled (coloured by speed)", "East (m)", "North (m)", track, 1, 82, 760, 760,
                markersOnly = true, xMin = floor((cx - half) / step) * step, xMax = ceil((cx + half) / step) * step,
                yMin = floor((cy - half) / step) * step, yMax = ceil((cy + half) / step) * step)
        }

        val data = wb.addSheet("Data")
        data.freezeRows = 1
        val headers = listOf("Time", "Elapsed (s)", "Latitude", "Longitude", "Altitude (m)", "Speed ($u)", "Speed (m/s)",
            "Long accel (m/s²)", "Lat accel (m/s²)", "Long accel (g)", "Lat accel (g)", "Distance (m)",
            "X east (m)", "Y north (m)", "Heading (°)", "GPS accuracy (m)", "Source") +
            (if (skip.enabled) listOf("Active time (s)", "In charts") else emptyList())
        data.set(0, *headers.map { xt(it, XStyle.HEADER) }.toTypedArray())
        listOf(23.0, 11.0, 13.0, 13.0, 11.0, 11.0, 11.0, 14.0, 14.0, 12.0, 12.0, 12.0, 11.0, 11.0, 11.0, 14.0, 8.0).forEachIndexed { i, v -> data.widths[i] = v }
        s.forEachIndexed { i, p ->
            data.set(i + 1,
                xn(serial(run.startMs + p.t * 1000), XStyle.DATETIME),
                xn(p.t, XStyle.DP3), xn(p.lat, XStyle.DP7), xn(p.lon, XStyle.DP7), xn(p.alt, XStyle.DP1),
                xn(conv(p.speed)), xn(p.speed, XStyle.DP3),
                xn(p.longAccel, XStyle.DP3), xn(p.latAccel, XStyle.DP3),
                xn(p.longAccel / Geo.g, XStyle.DP3), xn(p.latAccel / Geo.g, XStyle.DP3),
                xn(p.distance), xn(frame.x(p.lon)), xn(frame.y(p.lat)),
                xn(p.heading, XStyle.DP1), xn(p.hAcc, XStyle.DP1), xt(if (p.fused) "fused" else "gps"))
            if (skip.enabled) {
                data.setAt(i + 1, 17, xn(idle.activeT[i], XStyle.DP3))
                data.setAt(i + 1, 18, xt(if (idle.kept[i]) "yes" else "skipped"))
            }
        }

        val gps = wb.addSheet("GPS fixes")
        gps.freezeRows = 1
        gps.set(0, *listOf("Time", "Elapsed (s)", "Latitude", "Longitude", "Altitude (m)", "H accuracy (m)", "V accuracy (m)",
            "Speed (m/s)", "Speed ($u)", "Speed accuracy (m/s)", "Course (°)", "Course accuracy (°)").map { xt(it, XStyle.HEADER) }.toTypedArray())
        listOf(23.0, 11.0, 13.0, 13.0, 11.0, 13.0, 13.0, 11.0, 11.0, 16.0, 10.0, 16.0).forEachIndexed { i, v -> gps.widths[i] = v }
        fun valid(v: Double, st: XStyle) = if (v >= 0) xn(v, st) else XCell.Empty
        run.fixes.forEachIndexed { i, f ->
            gps.set(i + 1, xn(serial(run.startMs + f.t * 1000), XStyle.DATETIME),
                xn(f.t, XStyle.DP3), xn(f.lat, XStyle.DP7), xn(f.lon, XStyle.DP7), xn(f.alt, XStyle.DP1),
                xn(f.hAcc, XStyle.DP1), xn(f.vAcc, XStyle.DP1),
                valid(f.speed, XStyle.DP3), if (f.speed >= 0) xn(conv(f.speed)) else XCell.Empty,
                valid(f.speedAcc, XStyle.DP2), valid(f.course, XStyle.DP1), valid(f.courseAcc, XStyle.DP1))
        }

        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return wb.data(iso.format(Date()))
    }
}
