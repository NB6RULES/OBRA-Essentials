package com.nb6rules.obraessentials.gps

import kotlin.math.*

// Port of FusionEngine.swift: 1 Hz GPS fused with ~100 Hz motion data into a 10 Hz trace.

data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = V3(x * k, y * k, z * k)
    operator fun unaryMinus() = V3(-x, -y, -z)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length get() = sqrt(dot(this))
    fun unit() = this * (1 / length)
}

data class V2(val x: Double, val y: Double) {
    operator fun plus(o: V2) = V2(x + o.x, y + o.y)
    operator fun times(k: Double) = V2(x * k, y * k)
    fun dot(o: V2) = x * o.x + y * o.y
    val length get() = sqrt(dot(this))
    companion object { val zero = V2(0.0, 0.0) }
}

sealed class ImuState {
    object Off : ImuState()
    object Waiting : ImuState()
    data class Calibrating(val progress: Double) : ImuState()
    object Fused : ImuState()
    object Moved : ImuState()
    val label: String get() = when (this) {
        Off -> "GPS only"
        Waiting -> "IMU starting"
        is Calibrating -> "IMU calibrating ${(progress * 100).toInt()}%"
        Fused -> "GPS + IMU 10 Hz"
        Moved -> "Phone moved · recalibrating"
    }
}

/**
 * The phone must be fixed to the car. The car's forward axis, as seen by the phone, is learned by
 * least squares from GPS speed changes and yaw rate × speed, so any mounting orientation works.
 */
class FusionEngine(val useIMU: Boolean) {
    val samples = ArrayList<SpeedSample>()
    val fixes = ArrayList<GPSFix>()
    val baro = ArrayList<BaroSample>()
    var state: ImuState = if (useIMU) ImuState.Waiting else ImuState.Off
        private set
    var liveSpeed = 0.0; private set
    var liveLongAccel = 0.0; private set
    var liveLatAccel = 0.0; private set
    var liveDistance = 0.0; private set
    var topSpeed = 0.0; private set

    private val warmup = ArrayList<V3>()
    private var gRef: V3? = null
    private var gLP: V3? = null
    private var tiltedFor = 0.0
    private var e1 = V3(1.0, 0.0, 0.0)
    private var e2 = V3(0.0, 1.0, 0.0)
    private var n11 = 0.0; private var n12 = 0.0; private var n22 = 0.0
    private var rhs = V2.zero
    private var longExcitation = 0.0
    private var latExcitation = 0.0
    var forward: V2? = null; private set
    private var badInnovations = 0
    private var vF = 0.0
    private var bias = 0.0
    private var lastMotionT: Double? = null

    private class Hist(val t: Double, val dt: Double, val h: V2, val v: Double)
    private val history = ArrayList<Hist>()
    private var latWinH = V2.zero
    private var latWinTarget = 0.0
    private var latWinDt = 0.0
    private var longLP = 0.0
    private var latLP = 0.0
    private var emitAccum = 0.0
    private var prevSpeedFix: Pair<Double, Double>? = null
    private var gpsSpeed: Pair<Double, Double>? = null

    private class Rec(val t: Double, val dt: Double, val hx: Double, val hy: Double, val yaw: Double, val seg: Int)
    private val records = ArrayList<Rec>()
    private var segment = 0
    private val segmentForward = HashMap<Int, V2>()

    /**
     * @param gravity points DOWN, in g (device frame)
     * @param userAccel acceleration of the device without gravity, in g
     * @param rotation rad/s, device frame
     */
    fun addMotion(t: Double, gravity: V3, userAccel: V3, rotation: V3) {
        if (!useIMU) return
        val gLen = gravity.length
        if (!(gLen > 0.3) || !gLen.isFinite()) return
        val gUnit = gravity * (1 / gLen)
        val last = lastMotionT
        val dt = if (last != null) { val d = t - last; if (d <= 0) return; d } else 0.0
        lastMotionT = t
        val step = min(dt, 0.1)

        val ref = gRef
        if (ref == null) {
            warmup += gUnit
            if (warmup.size >= 25) {
                setBasis(warmup.reduce { a, b -> a + b }.unit())
                warmup.clear()
                state = ImuState.Calibrating(0.0)
            }
            return
        }

        val a = step / (1 + step)
        val lp = ((gLP ?: ref) * (1 - a) + gUnit * a).unit()
        gLP = lp
        val tiltCos = lp.dot(ref)
        val slow = (gpsSpeed?.second ?: 0.0) < 2
        tiltedFor = if (slow && tiltCos < cos(20 * PI / 180)) tiltedFor + step else 0.0
        if (tiltedFor > 3 || tiltCos < cos(55 * PI / 180)) {
            tiltedFor = 0.0
            setBasis(lp)
            resetCalibration()
            state = ImuState.Moved
            return
        }

        val up = -ref
        val a3 = userAccel * Geo.g
        val h = V2(a3.dot(e1), a3.dot(e2))
        val yawRate = rotation.dot(up)
        val vNow = if (forward != null) vF else gpsSpeed?.second ?: 0.0
        if (step > 0) records += Rec(t, step, h.x, h.y, yawRate, segment)

        latWinH += h * step
        latWinTarget += vNow * yawRate * step
        latWinDt += step
        if (latWinDt >= 0.1) {
            val avg = latWinH * (1 / latWinDt)
            val target = latWinTarget / latWinDt
            if (vNow > 3 && abs(target) > 0.4) {
                addRow(V2(avg.y, -avg.x), target, latWinDt)
                latExcitation += abs(target) * latWinDt
            }
            latWinH = V2.zero; latWinTarget = 0.0; latWinDt = 0.0
            solveCalibration()
        }

        var aLong = 0.0
        val f = forward
        if (f != null) { aLong = h.dot(f) - bias; vF = max(0.0, vF + aLong * step) } else vF = gpsSpeed?.second ?: 0.0

        history += Hist(t, step, h, vF)
        if (t - history[0].t > 8) history.subList(0, min(history.size, 50)).clear()

        val k = step / (0.12 + step)
        if (forward != null) longLP += (aLong - longLP) * k
        latLP += (vNow * yawRate - latLP) * k

        liveSpeed = vF
        liveLongAccel = if (forward != null) longLP else 0.0
        liveLatAccel = latLP
        liveDistance += vF * step
        topSpeed = max(topSpeed, vF)

        emitAccum += step
        if (emitAccum >= 0.1) {
            emitAccum %= 0.1
            emitSample(t, forward != null)
        }
    }

    fun addBaro(t: Double, rel: Double) {
        if (!rel.isFinite()) return
        if (baro.isNotEmpty() && t <= baro.last().t) return
        baro += BaroSample(t, rel)
    }

    fun addFix(fix: GPSFix) {
        if (!(fix.hAcc >= 0 && fix.hAcc <= 50)) return
        val prev = fixes.lastOrNull()
        if (prev != null && fix.t <= prev.t) return
        var v: Double? = null
        if (fix.hasSpeed) v = fix.speed
        else if (prev != null) {
            val dt = fix.t - prev.t
            if (dt > 0.2 && dt < 5 && fix.hAcc < 15 && prev.hAcc < 15) v = Geo.haversine(prev.lat, prev.lon, fix.lat, fix.lon) / dt
        }
        fixes += fix
        val vg = v
        if (vg == null) {
            if (!useIMU || lastMotionT == null) emitGPSSample(fix, gpsSpeed?.second ?: 0.0)
            return
        }
        if (useIMU && lastMotionT != null) {
            if (forward != null) {
                val e = vg - speedInHistory(fix.t)
                val dtFix = prevSpeedFix?.let { fix.t - it.first } ?: 1.0
                vF = max(0.0, vF + 0.6 * e)
                bias = (bias - 0.12 * e / max(dtFix, 0.3)).coerceIn(-1.5, 1.5)
                if (abs(e) > 4) {
                    badInnovations++
                    if (badInnovations >= 3) { resetCalibration(); state = ImuState.Calibrating(0.0) }
                } else badInnovations = 0
            }
            val p = prevSpeedFix
            if (p != null && gRef != null) {
                val dt = fix.t - p.first
                if (dt > 0.3 && dt < 3 && max(p.second, vg) > 1.5 && history.isNotEmpty() && history[0].t <= p.first + 0.05) {
                    val dv = vg - p.second
                    addRow(integrateH(p.first, fix.t), dv, 1.0)
                    longExcitation += abs(dv)
                    solveCalibration()
                }
            }
        }
        prevSpeedFix = fix.t to vg
        gpsSpeed = fix.t to vg
        if (!useIMU || lastMotionT == null) {
            val a = if (fixes.size >= 2) fixes[fixes.size - 2] else null
            if (a != null && vg > 0.5) liveDistance += Geo.haversine(a.lat, a.lon, fix.lat, fix.lon)
            emitGPSSample(fix, vg)
            liveSpeed = vg
            topSpeed = max(topSpeed, vg)
        }
    }

    private fun setBasis(g: V3) {
        gRef = g; gLP = g
        val up = -g
        val helper = listOf(V3(1.0, 0.0, 0.0), V3(0.0, 1.0, 0.0), V3(0.0, 0.0, 1.0)).minBy { abs(it.dot(up)) }
        e1 = (helper - up * helper.dot(up)).unit()
        e2 = up.cross(e1)
    }

    private fun resetCalibration() {
        forward?.let { segmentForward[segment] = it }
        segment++
        n11 = 0.0; n12 = 0.0; n22 = 0.0; rhs = V2.zero
        longExcitation = 0.0; latExcitation = 0.0
        forward = null; bias = 0.0; badInnovations = 0
        history.clear()
        latWinH = V2.zero; latWinTarget = 0.0; latWinDt = 0.0
    }

    private fun addRow(q: V2, target: Double, weight: Double) {
        if (!q.x.isFinite() || !q.y.isFinite() || !target.isFinite()) return
        n11 += q.x * q.x * weight; n12 += q.x * q.y * weight; n22 += q.y * q.y * weight
        rhs += q * (target * weight)
    }

    private fun solveCalibration() {
        val excitation = longExcitation + latExcitation
        if (forward == null && !(state == ImuState.Moved && excitation < 0.5))
            state = ImuState.Calibrating(min(0.99, excitation / CALIBRATION_TARGET))
        if (excitation < CALIBRATION_TARGET || longExcitation < 3) return
        val trace = n11 + n22
        if (trace <= 0) return
        val l = 0.02 * trace
        val a = n11 + l; val d = n22 + l
        val det = a * d - n12 * n12
        if (abs(det) <= 1e-12) return
        val f = V2((d * rhs.x - n12 * rhs.y) / det, (a * rhs.y - n12 * rhs.x) / det)
        val n = f.length
        if (!(n > 0.7 && n < 1.3)) return
        val wasNull = forward == null
        val fu = f * (1 / n)
        forward = fu
        if (wasNull) {
            gpsSpeed?.let { g ->
                var dv = 0.0
                for (e in history) if (e.t > g.first) dv += e.h.dot(fu) * e.dt
                vF = max(0.0, g.second + dv)
            }
            bias = 0.0; longLP = 0.0
        }
        state = ImuState.Fused
    }

    private fun speedInHistory(t: Double): Double = history.lastOrNull { it.t <= t }?.v ?: vF

    private fun integrateH(t0: Double, t1: Double): V2 {
        var s = V2.zero
        for (e in history) if (e.t > t0 && e.t <= t1) s += e.h * e.dt
        return s
    }

    private fun emitSample(t: Double, fused: Boolean) {
        val f = fixes.lastOrNull() ?: return
        samples += SpeedSample(t, f.lat, f.lon, f.alt, vF, if (fused) longLP else 0.0, latLP,
            if (f.hasCourse) f.course else 0.0, liveDistance, f.hAcc, fused)
    }

    private fun emitGPSSample(f: GPSFix, speed: Double) {
        samples += SpeedSample(f.t, f.lat, f.lon, f.alt, speed, 0.0, 0.0, if (f.hasCourse) f.course else 0.0, liveDistance, f.hAcc, false)
    }

    /** Whole-run re-fusion, gap filling, position interpolation and elevation. */
    fun finalizeRun(): List<SpeedSample> {
        forward?.let { segmentForward[segment] = it }
        val s = samples.map { it.copy() }
        if (useIMU && segmentForward.isNotEmpty()) refineOffline(s)
        return RunPostProcessor.process(s, fixes, baro)
    }

    /** v(t) = ∫IMU + e(t), with e the GPS − IMU difference at each fix, interpolated between fixes. */
    private fun refineOffline(s: List<SpeedSample>) {
        s.forEach { it.fused = false }
        val (gT, gV) = RunPostProcessor.fixSpeeds(fixes)
        if (gT.size < 2 || records.isEmpty()) return
        val interp = RunPostProcessor::interp
        var start = 0
        while (start < records.size) {
            val seg = records[start].seg
            var end = start
            while (end + 1 < records.size && records[end + 1].seg == seg) end++
            val from = start
            start = end + 1
            val f = segmentForward[seg] ?: continue
            val n = end - from + 1
            val tr = DoubleArray(n); val vi = DoubleArray(n); val ps = DoubleArray(n)
            var accV = 0.0; var accP = 0.0
            for (k in 0 until n) {
                val r = records[from + k]
                accV += (r.hx * f.x + r.hy * f.y) * r.dt
                accP += r.yaw * r.dt
                tr[k] = r.t; vi[k] = accV; ps[k] = accP
            }
            val t0 = tr[0]; val t1 = tr[n - 1]
            val et = ArrayList<Double>(); val ev = ArrayList<Double>(); val eg = ArrayList<Double>()
            for (j in gT.indices) if (gT[j] >= t0 && gT[j] <= t1) { et += gT[j]; eg += gV[j]; ev += gV[j] - interp(tr, vi, gT[j]) }
            if (et.size < 2) continue
            val slopes = (1 until et.size).filter { et[it] > et[it - 1] }.map { abs((ev[it] - ev[it - 1]) / (et[it] - et[it - 1])) }.sorted()
            if (slopes.isNotEmpty() && slopes[slopes.size / 2] > 1.0) continue
            val eT = et.toDoubleArray(); val eV = ev.toDoubleArray()
            val lo = max(t0, eT[0]) - 0.5; val hi = min(t1, eT.last()) + 0.5
            val w = 0.1
            for (x in s) {
                val t = x.t
                if (t < lo || t > hi) continue
                var j = 0; var k = eT.size - 1
                if (t <= eT[0]) k = 0 else if (t >= eT.last()) j = eT.size - 1
                else while (k - j > 1) { val m = (j + k) / 2; if (eT[m] <= t) j = m else k = m }
                val slope = if (k > j) (eV[k] - eV[j]) / (eT[k] - eT[j]) else 0.0
                val stationary = eg[j] < 0.25 && eg[k] < 0.25
                var v = interp(tr, vi, t) + interp(eT, eV, t)
                var a = (interp(tr, vi, t + w) - interp(tr, vi, t - w)) / (2 * w) + slope
                if (stationary) { v = 0.0; a = 0.0 }
                v = max(0.0, v)
                x.speed = v; x.longAccel = a
                x.latAccel = v * (interp(tr, ps, t + w) - interp(tr, ps, t - w)) / (2 * w)
                x.fused = true
            }
        }
    }

    companion object { const val CALIBRATION_TARGET = 8.0 }
}

object RunPostProcessor {
    fun interp(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
        if (xs.isEmpty()) return 0.0
        if (x <= xs[0]) return ys[0]
        if (x >= xs.last()) return ys.last()
        var lo = 0; var hi = xs.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (xs[m] <= x) lo = m else hi = m }
        val span = xs[hi] - xs[lo]
        return if (span > 0) ys[lo] + (ys[hi] - ys[lo]) * (x - xs[lo]) / span else ys[lo]
    }

    /** Speed at each fix: Doppler if valid, else from positions. */
    fun fixSpeeds(fixes: List<GPSFix>): Pair<DoubleArray, DoubleArray> {
        val t = ArrayList<Double>(); val v = ArrayList<Double>()
        fixes.forEachIndexed { i, f ->
            if (f.hasSpeed) { t += f.t; v += f.speed } else if (i > 0) {
                val p = fixes[i - 1]; val dt = f.t - p.t
                if (dt > 0.2) { t += f.t; v += Geo.haversine(p.lat, p.lon, f.lat, f.lon) / dt }
            }
        }
        return t.toDoubleArray() to v.toDoubleArray()
    }

    fun process(input: List<SpeedSample>, fixes: List<GPSFix>, baro: List<BaroSample> = emptyList()): List<SpeedSample> {
        val s = input.sortedBy { it.t }
        if (s.isEmpty() || fixes.isEmpty()) return s
        val (spT, spV) = fixSpeeds(fixes)
        val anyFused = s.any { it.fused }
        if (spT.isNotEmpty()) s.forEach { if (!it.fused) it.speed = interp(spT, spV, it.t) }

        var dist = 0.0
        s[0].distance = 0.0
        for (i in 1 until s.size) {
            val dt = s[i].t - s[i - 1].t
            if (dt > 0 && dt < 5) dist += 0.5 * (s[i].speed + s[i - 1].speed) * dt
            s[i].distance = dist
        }

        val ts = DoubleArray(s.size) { s[it].t }
        val ds = DoubleArray(s.size) { s[it].distance }
        val fixD = fixes.map { interp(ts, ds, it.t) }
        var k = 0
        for (x in s) {
            while (k + 1 < fixes.size && fixes[k + 1].t < x.t) k++
            val a = fixes[k]
            val only = if (x.t <= fixes[0].t) fixes[0] else if (k + 1 >= fixes.size) fixes.last() else null
            if (only != null) { x.lat = only.lat; x.lon = only.lon; x.alt = only.alt; x.hAcc = only.hAcc; continue }
            val b = fixes[k + 1]
            val span = fixD[k + 1] - fixD[k]
            val frac = (if (span > 0.05) (x.distance - fixD[k]) / span else (x.t - a.t) / max(b.t - a.t, 1e-6)).coerceIn(0.0, 1.0)
            x.lat = a.lat + (b.lat - a.lat) * frac
            x.lon = a.lon + (b.lon - a.lon) * frac
            x.alt = a.alt + (b.alt - a.alt) * frac
            x.hAcc = if (frac < 0.5) a.hAcc else b.hAcc
        }

        // Heading: course when moving, else bearing of travel; held when stopped.
        val cT = ArrayList<Double>(); val cD = ArrayList<Double>()
        var unwrapped = 0.0
        var prev: Double? = null
        fixes.forEachIndexed { i, f ->
            var c: Double? = null
            if (f.hasCourse && (f.speed < 0 || f.speed > 1)) c = f.course
            else if (i > 0) { val p = fixes[i - 1]; if (Geo.haversine(p.lat, p.lon, f.lat, f.lon) > 2) c = Geo.bearing(p.lat, p.lon, f.lat, f.lon) }
            val cc = c ?: return@forEachIndexed
            unwrapped = prev?.let { unwrapped + Geo.angleDiff(it, cc) } ?: cc
            prev = cc
            cT += f.t; cD += unwrapped
        }
        val courseT = cT.toDoubleArray(); val courseD = cD.toDoubleArray()
        if (courseT.isNotEmpty()) s.forEach { it.heading = Geo.normDeg(interp(courseT, courseD, it.t)) }

        if (spT.size >= 3) {
            val at = ArrayList<Double>(); val av = ArrayList<Double>()
            for (i in 1 until spT.size - 1) {
                val dt = spT[i + 1] - spT[i - 1]
                if (dt > 0.2 && dt < 6) { at += spT[i]; av += (spV[i + 1] - spV[i - 1]) / dt }
            }
            if (at.isNotEmpty()) { val x = at.toDoubleArray(); val y = av.toDoubleArray(); s.forEach { if (!it.fused) it.longAccel = interp(x, y, it.t) } }
        }
        if (!anyFused && courseT.size >= 3) {
            val lt = ArrayList<Double>(); val lv = ArrayList<Double>()
            for (i in 1 until courseT.size - 1) {
                val dt = courseT[i + 1] - courseT[i - 1]
                if (dt > 0.2 && dt < 6) {
                    val yaw = -(courseD[i + 1] - courseD[i - 1]) * PI / 180 / dt
                    lt += courseT[i]; lv += interp(spT, spV, courseT[i]) * yaw
                }
            }
            if (lt.isNotEmpty()) { val x = lt.toDoubleArray(); val y = lv.toDoubleArray(); s.forEach { it.latAccel = interp(x, y, it.t) } }
        }

        // Elevation: barometer anchored to the median GPS altitude, else smoothed GPS.
        if (baro.size >= 2) {
            val bt = DoubleArray(baro.size) { baro[it].t }; val br = DoubleArray(baro.size) { baro[it].rel }
            val good = fixes.filter { it.vAcc >= 0 && it.vAcc < 30 }.ifEmpty { fixes }
            val off = good.map { it.alt - interp(bt, br, it.t) }.sorted()[good.size / 2]
            s.forEach { it.alt = off + interp(bt, br, it.t) }
        } else {
            val ft = DoubleArray(fixes.size) { fixes[it].t }
            val fa = RunAnalysis.movingAverage(DoubleArray(fixes.size) { fixes[it].alt }, 5)
            s.forEach { it.alt = interp(ft, fa, it.t) }
        }
        return s
    }
}
