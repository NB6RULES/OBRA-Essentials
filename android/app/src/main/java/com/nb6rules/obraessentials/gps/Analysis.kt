package com.nb6rules.obraessentials.gps

import java.util.Locale
import kotlin.math.*

// Port of RunAnalysis.swift.

data class RunStats(
    var duration: Double = 0.0, var distance: Double = 0.0, var topSpeed: Double = 0.0, var topSpeedTime: Double = 0.0,
    var avgSpeed: Double = 0.0, var movingAvgSpeed: Double = 0.0, var movingTime: Double = 0.0,
    var maxAccel: Double = 0.0, var maxBraking: Double = 0.0, var maxLateral: Double = 0.0,
    var zeroTo100: Double? = null, var best75m: Double? = null, var best75mTrapSpeed: Double? = null,
    var sampleCount: Int = 0, var fixCount: Int = 0, var fusedFraction: Double = 0.0, var sampleRate: Double = 0.0,
    var minElevation: Double? = null, var maxElevation: Double? = null, var climb: Double = 0.0, var descent: Double = 0.0,
    var barometer: Boolean = false,
)

data class SpeedBand(val index: Int, val lower: Double, val upper: Double, val heat: Double)

object RunAnalysis {
    private const val MOVING = 1.0
    private const val LAUNCH = 0.5

    fun stats(run: SpeedRun): RunStats {
        val r = RunStats()
        val s = run.samples
        r.sampleCount = s.size; r.fixCount = run.fixes.size
        if (s.isEmpty()) return r
        val first = s.first(); val last = s.last()
        r.duration = max(last.t - first.t, 0.0)
        r.distance = last.distance - first.distance
        if (r.duration > 0) { r.avgSpeed = r.distance / r.duration; r.sampleRate = (s.size - 1) / r.duration }
        r.fusedFraction = s.count { it.fused }.toDouble() / s.size
        var movingDist = 0.0
        for (i in s.indices) {
            if (s[i].speed > r.topSpeed) { r.topSpeed = s[i].speed; r.topSpeedTime = s[i].t }
            if (i > 0) {
                val dt = s[i].t - s[i - 1].t
                if (dt > 0 && dt < 5 && max(s[i].speed, s[i - 1].speed) >= MOVING) {
                    r.movingTime += dt; movingDist += s[i].distance - s[i - 1].distance
                }
            }
        }
        if (r.movingTime > 0) r.movingAvgSpeed = movingDist / r.movingTime
        val w = if (r.sampleRate > 5) 3 else 1
        val lo = movingAverage(DoubleArray(s.size) { s[it].longAccel }, w)
        val la = movingAverage(DoubleArray(s.size) { s[it].latAccel }, w)
        r.maxAccel = max(0.0, lo.max())
        r.maxBraking = max(0.0, -lo.min())
        r.maxLateral = la.maxOf { abs(it) }
        val alts = s.map { it.alt }.filter { it.isFinite() }
        r.barometer = (run.baro?.size ?: 0) > 1
        if (alts.isNotEmpty()) {
            r.minElevation = alts.min(); r.maxElevation = alts.max()
            val th = if (r.barometer) 0.3 else 2.0
            var ref = alts[0]
            for (a in alts) {
                if (a - ref >= th) { r.climb += a - ref; ref = a } else if (ref - a >= th) { r.descent += ref - a; ref = a }
            }
        }
        val ts = DoubleArray(s.size) { s[it].t }
        val ds = DoubleArray(s.size) { s[it].distance }
        for (t0 in launches(s)) {
            timeToSpeed(s, t0, 100 / 3.6)?.let { r.zeroTo100 = min(r.zeroTo100 ?: Double.MAX_VALUE, it) }
            timeToDistance(s, ts, ds, t0, 75.0)?.let { (t, v) ->
                if (t < (r.best75m ?: Double.MAX_VALUE)) { r.best75m = t; r.best75mTrapSpeed = v }
            }
        }
        return r
    }

    fun launches(s: List<SpeedSample>): List<Double> {
        val out = ArrayList<Double>()
        for (i in 1 until s.size) if (s[i - 1].speed < LAUNCH && s[i].speed >= LAUNCH) {
            val a = s[i - 1]; val b = s[i]
            out += a.t + (b.t - a.t) * ((LAUNCH - a.speed) / max(b.speed - a.speed, 1e-6))
        }
        return out
    }

    private fun timeToSpeed(s: List<SpeedSample>, t0: Double, target: Double): Double? {
        val start = s.indexOfFirst { it.t >= t0 }
        if (start < 0) return null
        for (i in max(start, 1) until s.size) {
            if (s[i].t - t0 > 30 || s[i].speed < LAUNCH * 0.5) return null
            if (s[i].speed >= target) {
                val a = s[i - 1]; val b = s[i]
                val f = (target - a.speed) / max(b.speed - a.speed, 1e-6)
                return a.t + (b.t - a.t) * f.coerceIn(0.0, 1.0) - t0
            }
        }
        return null
    }

    private fun timeToDistance(s: List<SpeedSample>, ts: DoubleArray, ds: DoubleArray, t0: Double, metres: Double): Pair<Double, Double>? {
        val start = s.indexOfFirst { it.t >= t0 }
        if (start <= 0) return null
        val d0 = RunPostProcessor.interp(ts, ds, t0)
        for (i in start until s.size) {
            if (s[i].t - t0 > 30 || s[i].speed < LAUNCH * 0.5) return null
            if (s[i].distance - d0 >= metres) {
                val a = s[i - 1]; val b = s[i]
                val f = ((d0 + metres - a.distance) / max(b.distance - a.distance, 1e-6)).coerceIn(0.0, 1.0)
                return (a.t + (b.t - a.t) * f - t0) to (a.speed + (b.speed - a.speed) * f)
            }
        }
        return null
    }

    fun movingAverage(x: DoubleArray, w: Int): DoubleArray {
        if (w <= 1 || x.size <= w) return x
        val out = DoubleArray(x.size)
        val half = w / 2
        var sum = 0.0; var lo = 0; var hi = -1
        for (i in x.indices) {
            val a = max(0, i - half); val b = min(x.size - 1, i + half)
            while (hi < b) { hi++; sum += x[hi] }
            while (lo < a) { sum -= x[lo]; lo++ }
            out[i] = sum / (hi - lo + 1)
        }
        return out
    }

    fun strideIndices(count: Int, max: Int): List<Int> {
        if (count <= max || max <= 1) return (0 until count).toList()
        val step = (count - 1).toDouble() / (max - 1)
        return (0 until max).map { (it * step).roundToInt() }.distinct()
    }

    fun bands(top: Double, count: Int = 6): List<SpeedBand> {
        val v = max(top, 1.0)
        return (0 until count).map { SpeedBand(it, v * it / count, v * (it + 1) / count, if (count > 1) it.toDouble() / (count - 1) else 1.0) }
    }

    fun bandIndex(speed: Double, top: Double, count: Int = 6) = (speed / max(top, 1.0) * count).toInt().coerceIn(0, count - 1)

    fun formatDuration(sec: Double): String {
        val t = max(0.0, sec); val h = t.toInt() / 3600; val m = (t.toInt() % 3600) / 60
        val s = t - h * 3600 - m * 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%04.1f", h, m, s) else String.format(Locale.US, "%d:%04.1f", m, s)
    }
}

/** Options for hiding stationary periods when viewing or exporting a run. */
data class IdleSkip(val enabled: Boolean = false, val speedBelow: Double = 1.0, val minDuration: Double = 3.0, val padding: Double = 1.0)

class IdleResult(val kept: BooleanArray, val activeT: DoubleArray, val skippedTime: Double)

object IdleFilter {
    fun apply(s: List<SpeedSample>, o: IdleSkip): IdleResult {
        val n = s.size
        if (!o.enabled || n <= 1) return IdleResult(BooleanArray(n) { true }, DoubleArray(n) { s[it].t }, 0.0)
        var kept = BooleanArray(n) { true }
        var i = 0
        while (i < n) {
            if (s[i].speed >= o.speedBelow) { i++; continue }
            var j = i
            while (j + 1 < n && s[j + 1].speed < o.speedBelow) j++
            val ta = s[i].t; val tb = s[j].t
            if (tb - ta >= o.minDuration) {
                val lo = if (i == 0) ta - 1 else ta + o.padding
                val hi = if (j == n - 1) tb + 1 else tb - o.padding
                if (hi > lo) for (k in i..j) if (s[k].t > lo && s[k].t < hi) kept[k] = false
            }
            i = j + 1
        }
        if (kept.none { it }) kept = BooleanArray(n) { true }
        val activeT = DoubleArray(n)
        var skipped = 0.0; var lastKept = -1; var acc = 0.0; var gap = false
        for (k in 0 until n) {
            if (kept[k]) {
                if (lastKept >= 0) {
                    if (gap) { skipped += s[k].t - s[lastKept].t; gap = false } else acc += s[k].t - s[lastKept].t
                } else if (k > 0) skipped += s[k].t - s[0].t
                activeT[k] = acc; lastKept = k
            } else { gap = true; activeT[k] = acc }
        }
        if (lastKept in 0 until n - 1) skipped += s[n - 1].t - s[lastKept].t
        return IdleResult(kept, activeT, skipped)
    }
}

object HeatColor {
    /** 0 → blue, 0.5 → green, 1 → red. */
    fun hex(t: Double): String {
        val x = if (t.isFinite()) t.coerceIn(0.0, 1.0) else 0.0
        val hue = (1 - x) * 240 / 360.0
        val s = 0.92; val v = 1.0
        val hh = (hue - floor(hue)) * 6
        val i = hh.toInt() % 6
        val f = hh - floor(hh)
        val p = v * (1 - s); val q = v * (1 - s * f); val u = v * (1 - s * (1 - f))
        val (r, g, b) = when (i) {
            0 -> Triple(v, u, p); 1 -> Triple(q, v, p); 2 -> Triple(p, v, u)
            3 -> Triple(p, q, v); 4 -> Triple(u, p, v); else -> Triple(v, p, q)
        }
        return String.format(Locale.US, "%02X%02X%02X", (r * 255).roundToInt(), (g * 255).roundToInt(), (b * 255).roundToInt())
    }
}
