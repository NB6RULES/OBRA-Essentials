package com.nb6rules.obraessentials.cones

import java.util.Locale
import kotlin.math.*

// Placement logic, ported from the iPhone app's PlacementController. No Android or ARCore types here.

data class P2(val x: Double, val y: Double) {
    operator fun plus(o: P2) = P2(x + o.x, y + o.y)
    operator fun minus(o: P2) = P2(x - o.x, y - o.y)
    operator fun times(k: Double) = P2(x * k, y * k)
    fun dot(o: P2) = x * o.x + y * o.y
    fun cross(o: P2) = x * o.y - y * o.x
    val length get() = hypot(x, y)
    fun dist(o: P2) = (this - o).length
    fun rotate(th: Double) = P2(cos(th) * x - sin(th) * y, sin(th) * x + cos(th) * y)
}

/** AR world point: y is up. */
data class P3(val x: Float, val y: Float, val z: Float) {
    val ground get() = P2(x.toDouble(), -z.toDouble())
}
fun worldPoint(p: P2, height: Float) = P3(p.x.toFloat(), height, -p.y.toFloat())

data class Transform2D(val theta: Double, val t: P2) {
    fun apply(p: P2) = p.rotate(theta) + t
    fun inverse(q: P2) = (q - t).rotate(-theta)
    fun inverseVector(v: P2) = v.rotate(-theta)
}

data class FitPair(val layout: P2, val world: P2, val weight: Double)

/** Weighted least-squares rigid fit (2D Kabsch) mapping layout points onto measured world points. */
fun rigidFit(pairs: List<FitPair>): Transform2D? {
    val total = pairs.sumOf { it.weight }
    if (pairs.size < 2 || total <= 0) return null
    var pc = P2(0.0, 0.0); var qc = P2(0.0, 0.0)
    pairs.forEach { pc += it.layout * it.weight; qc += it.world * it.weight }
    pc *= 1 / total; qc *= 1 / total
    var sc = 0.0; var ss = 0.0
    pairs.forEach { val a = it.layout - pc; val b = it.world - qc; sc += it.weight * a.dot(b); ss += it.weight * a.cross(b) }
    if (abs(sc) + abs(ss) <= 1e-9) return null
    val th = atan2(ss, sc)
    return Transform2D(th, qc - pc.rotate(th))
}

val ConeColor.height get() = if (this == ConeColor.bigOrange) 0.505f else 0.325f
val ConeColor.baseRadius get() = if (this == ConeColor.bigOrange) 0.1425f else 0.114f

/** Anchors and ground, supplied by the AR layer. */
interface ArWorld {
    fun add(key: String, p: P3)
    fun remove(key: String)
    fun position(key: String): P3?
    /** Height of a detected ground plane under p, if any. */
    fun planeHeight(p: P2, guess: Float): Float?
}

enum class Phase { alignA, alignB, placing, finished }
enum class Status { pending, placed, accepted, skipped }
enum class Buzz { tap, tick, success, warning, error }
data class Progress(val status: Status = Status.pending, val anchor: String? = null, val measured: P2? = null)
data class Settings(
    val toleranceCm: Int = 3, val chain: Boolean = true, val nearest: Boolean = true, val tip: Boolean = true,
    val showAll: Boolean = true, val showGround: Boolean = false,
)

/** kind: ref A/B, cursor, pending, accepted, skipped, placed, flag, ghost. */
data class Marker(val kind: String, val pos: P3, val color: ConeColor = ConeColor.orange)

data class Hud(
    val phase: Phase = Phase.alignA, val target: Int? = null, val done: Int = 0, val statuses: List<Status> = emptyList(),
    val crosshairHit: Boolean = false, val distance: Double? = null, val bearing: Double = 0.0,
    val forward: Double? = null, val left: Double? = null, val total: Double? = null, val within: Boolean = false,
    val rms: Double? = null, val worst: Double? = null, val measuredAB: Double? = null,
    val camera: P2? = null, val heading: Double? = null,
)

class PlacementEngine(
    val layout: Layout, private val world: ArWorld, saved: Map<Int, Progress> = emptyMap(), settings: Settings = Settings(),
    private val say: (String) -> Unit, private val buzz: (Buzz) -> Unit,
) {
    var settings = settings
        set(v) { val old = field; field = v; if (old.nearest != v.nearest && phase == Phase.placing) advance() }
    var phase = Phase.alignA; private set
    var target: Int? = null; private set
    private val progress = HashMap<Int, Progress>(saved.mapValues { it.value.copy(anchor = null) })
    private val history = ArrayList(progress.filter { it.value.status != Status.pending }.keys.sorted())
    private var camPos = P3(0f, 1.4f, 0f)
    private var forward = P3(0f, 0f, -1f)
    private var hit: P3? = null
    private var lastWithin = false
    private var lastBand = 99
    private var cameraLayout: P2? = null

    private val refA get() = world.position("ref-A")
    private val refB get() = world.position("ref-B")
    private fun pos(i: Int) = P2(layout.cones[i].x, layout.cones[i].y)
    private val layoutA get() = P2(layout.refA.first, layout.refA.second)
    private val layoutB get() = P2(layout.refB.first, layout.refB.second)
    private fun of(i: Int) = progress[i] ?: Progress()
    val doneCount get() = progress.values.count { it.status == Status.placed || it.status == Status.accepted }
    val baseline get() = layoutA.dist(layoutB)

    fun saved(): Map<Int, Progress> { refreshMeasured(); return HashMap(progress) }

    fun setReference() {
        val h = hit ?: run { say("Aim the crosshair at the mark on the ground"); buzz(Buzz.error); return }
        val key = if (phase == Phase.alignA) "ref-A" else "ref-B"
        world.remove(key); world.add(key, h); buzz(Buzz.tap)
        if (phase == Phase.alignA) phase = Phase.alignB else finishAlignment()
    }

    private fun finishAlignment() {
        val a = refA ?: return; val b = refB ?: return
        val measured = a.ground.dist(b.ground)
        if (abs(measured - baseline) > 0.10) {
            say(String.format(Locale.US, "A–B measures %.2f m but the plan says %.2f m — check the tape marks", measured, baseline)); buzz(Buzz.warning)
        } else {
            say(String.format(Locale.US, "Aligned · A–B %.2f m (plan %.2f m)", measured, baseline)); buzz(Buzz.success)
        }
        restoreAnchors()
        phase = Phase.placing
        advance()
    }

    private fun restoreAnchors() {
        val a = refA ?: return; val b = refB ?: return
        val base = rigidFit(listOf(FitPair(layoutA, a.ground, 1.0), FitPair(layoutB, b.ground, 1.0))) ?: return
        for ((i, pr) in progress.toMap()) {
            if (pr.status != Status.placed || pr.anchor != null) continue
            val m = pr.measured
            if (m == null) { progress[i] = pr.copy(status = Status.accepted); continue }
            val w = base.apply(m)
            world.add("cone-$i", worldPoint(w, interpolatedHeight(w)))
            progress[i] = pr.copy(anchor = "cone-$i")
        }
    }

    fun restartAlignment() {
        refreshMeasured()
        // Cone anchors are rebuilt from their measured layout positions once A and B are set again.
        for ((i, pr) in progress.toMap()) pr.anchor?.let { world.remove(it); progress[i] = pr.copy(anchor = null) }
        world.remove("ref-A"); world.remove("ref-B")
        phase = Phase.alignA
    }

    private fun placedPairs() = progress.mapNotNull { (i, pr) ->
        val w = pr.anchor?.takeIf { pr.status == Status.placed }?.let { world.position(it) } ?: return@mapNotNull null
        Triple(i, pos(i), w.ground)
    }

    fun globalFit(): Transform2D? {
        val a = refA ?: return null; val b = refB ?: return null
        return rigidFit(listOf(FitPair(layoutA, a.ground, 2.0), FitPair(layoutB, b.ground, 2.0)) +
            placedPairs().map { FitPair(it.second, it.third, 1.0) })
    }

    private fun localFit(p: P2): Transform2D? {
        val a = refA ?: return null; val b = refB ?: return null
        fun w(q: P2, base: Double) = (q.dist(p) / 4.0).let { base / (1 + it * it) }
        return rigidFit(listOf(FitPair(layoutA, a.ground, w(layoutA, 3.0)), FitPair(layoutB, b.ground, w(layoutB, 3.0))) +
            placedPairs().map { FitPair(it.second, it.third, w(it.second, 1.0)) })
    }

    private fun targetWorld(i: Int, global: Transform2D) =
        (if (settings.chain) localFit(pos(i)) ?: global else global).apply(pos(i))

    private fun refreshMeasured() {
        val g = globalFit() ?: return
        for ((i, pr) in progress.toMap()) {
            val w = pr.anchor?.takeIf { pr.status == Status.placed }?.let { world.position(it) } ?: continue
            progress[i] = pr.copy(measured = g.inverse(w.ground))
        }
    }

    fun markPlaced() {
        val i = target; val g = globalFit()
        if (phase != Phase.placing || i == null || g == null) return
        val near = targetWorld(i, g)
        val measured = if (settings.tip) tipPosition(layout.cones[i].color.height, near) else hit
        if (measured == null) {
            say(if (settings.tip) "Couldn't measure — look down at the cone and put the crosshair on its tip"
                else "Aim the crosshair at the ground where the cone sits")
            buzz(Buzz.error); return
        }
        val err = measured.ground.dist(near)
        if (err >= 1.0) { say("That spot is ${distanceText(err)} from the target — aim at the cone you just placed"); buzz(Buzz.error); return }
        world.remove("cone-$i"); world.add("cone-$i", measured)
        progress[i] = Progress(Status.placed, "cone-$i", g.inverse(measured.ground))
        pushHistory(i)
        buzz(if (err * 100 <= settings.toleranceCm) Buzz.success else Buzz.warning)
        say("Cone ${i + 1} marked · ${cm(err)} from target")
        advance()
    }

    fun acceptAsPlanned() = finish(Status.accepted)
    fun skip() = finish(Status.skipped)
    private fun finish(s: Status) {
        val i = target ?: return
        if (phase != Phase.placing) return
        of(i).anchor?.let { world.remove(it) }
        progress[i] = Progress(s)
        pushHistory(i)
        buzz(Buzz.tap)
        advance()
    }

    private fun pushHistory(i: Int) { history.remove(i); history.add(i) }

    fun undo() {
        val last = history.removeLastOrNull() ?: return
        of(last).anchor?.let { world.remove(it) }
        progress[last] = Progress()
        if (phase == Phase.finished) phase = Phase.placing
        if (phase == Phase.placing) setTarget(last)
        say("Undid cone ${last + 1}")
    }

    fun select(i: Int) {
        if ((phase != Phase.placing && phase != Phase.finished) || i !in layout.cones.indices) return
        phase = Phase.placing
        setTarget(i)
    }

    private fun setTarget(i: Int?) { target = i; lastWithin = false; lastBand = 99 }

    private fun advance() {
        val pending = layout.cones.indices.filter { of(it).status == Status.pending }
        if (pending.isEmpty()) { setTarget(null); phase = Phase.finished; buzz(Buzz.success); return }
        setTarget(if (!settings.nearest) pending.first() else {
            val from = history.lastOrNull()?.let { pos(it) } ?: cameraLayout ?: layoutA
            pending.minBy { pos(it).dist(from) }
        })
    }

    private fun interpolatedHeight(p: P2): Float {
        val samples = listOfNotNull(refA, refB) + progress.values.mapNotNull { pr -> pr.anchor?.let { world.position(it) } }
        if (samples.isEmpty()) return camPos.y - 1.4f
        var sw = 0.0; var sy = 0.0
        samples.forEach { val d = it.ground.dist(p); val w = 1 / (d * d + 0.25); sw += w; sy += w * it.y }
        return (sy / sw).toFloat()
    }

    private fun groundHeight(p: P2): Float {
        val guess = interpolatedHeight(p)
        val y = world.planeHeight(p, guess) ?: return guess
        return if (abs(y - guess) < 0.25f) y else guess
    }

    /** Where the screen-centre ray meets the plane at cone-tip height, dropped to the ground. */
    private fun tipPosition(coneHeight: Float, near: P2): P3? {
        val gy = groundHeight(near)
        if (forward.y >= -0.08f) return null
        val t = (gy + coneHeight - camPos.y) / forward.y
        if (t <= 0.05f || t >= 8f) return null
        return P3(camPos.x + forward.x * t, gy, camPos.z + forward.z * t)
    }

    /** One AR frame. forward is the unit view direction; groundHit is where the crosshair meets the ground. */
    fun update(position: P3, viewForward: P3, groundHit: P3?): Pair<Hud, List<Marker>> {
        camPos = position; forward = viewForward; hit = groundHit
        val markers = ArrayList<Marker>()
        groundHit?.let { markers += Marker("cursor", it) }
        refA?.let { markers += Marker("refA", it) }
        refB?.let { markers += Marker("refB", it) }
        var f = forward.ground
        f = if (f.length > 1e-4) f * (1 / f.length) else P2(0.0, 1.0)
        var hud = Hud(phase, target, doneCount, layout.cones.indices.map { of(it).status }, groundHit != null)

        if (phase == Phase.alignA || phase == Phase.alignB) {
            val a = refA
            if (phase == Phase.alignB && a != null && groundHit != null) hud = hud.copy(measuredAB = a.ground.dist(groundHit.ground))
            return hud to markers
        }
        val g = globalFit() ?: return hud to markers
        cameraLayout = g.inverse(position.ground)
        val hv = g.inverseVector(f)
        hud = hud.copy(camera = cameraLayout, heading = atan2(hv.y, hv.x))

        val tol = settings.toleranceCm / 100.0
        var sum = 0.0; var n = 0; var worst = 0.0
        layout.cones.forEachIndexed { i, cone ->
            val pr = of(i)
            val w = pr.anchor?.takeIf { pr.status == Status.placed }?.let { world.position(it) }
            val kind: String
            val at: P3
            if (w != null) {
                val r = w.ground.dist(g.apply(pos(i)))
                sum += r * r; n++; worst = max(worst, r)
                kind = if (r > max(2 * tol, 0.05)) "flag" else "placed"
                at = w
            } else {
                val p2 = g.apply(pos(i))
                at = worldPoint(p2, interpolatedHeight(p2))
                kind = if (pr.status == Status.placed) "pending" else pr.status.name
            }
            if (i != target && (settings.showAll || pr.status != Status.pending)) markers += Marker(kind, at, cone.color)
        }
        if (n > 0) hud = hud.copy(rms = sqrt(sum / n), worst = worst)

        val i = target ?: run { return hud to markers }
        val t2 = targetWorld(i, g)
        markers += Marker("ghost", worldPoint(t2, groundHeight(t2)), layout.cones[i].color)
        val v = t2 - position.ground
        hud = hud.copy(distance = v.length, bearing = atan2(f.cross(v), f.dot(v)))
        if (groundHit != null) {
            val d = t2 - groundHit.ground
            val total = d.length
            hud = hud.copy(forward = d.dot(f), left = f.cross(d), total = total, within = total <= tol)
        }
        feedback(hud.within, hud.total)
        return hud to markers
    }

    private fun feedback(within: Boolean, offset: Double?) {
        if (within && !lastWithin) buzz(Buzz.success)
        lastWithin = within
        if (offset == null) { lastBand = 99; return }
        val thresholds = doubleArrayOf(1.0, 0.5, 0.25, 0.1)
        val band = thresholds.indexOfFirst { offset > it }.let { if (it < 0) thresholds.size else it }
        if (lastBand != 99 && band > lastBand && !within) buzz(Buzz.tick)
        lastBand = band
    }

    fun csv(): String {
        val g = globalFit()
        val rows = layout.cones.mapIndexed { i, c ->
            val pr = of(i)
            val w = pr.anchor?.let { world.position(it) }
            val m = if (w != null && g != null) g.inverse(w.ground) else pr.measured
            val plan = String.format(Locale.US, "%.3f,%.3f", c.x, c.y)
            "${i + 1},${c.group},${c.color.name},$plan,${pr.status.name}" +
                if (m != null) String.format(Locale.US, ",%.3f,%.3f,%.1f", m.x, m.y, m.dist(pos(i)) * 100) else ",,,"
        }
        return (listOf("id,group,colour,plan_x_m,plan_y_m,status,measured_x_m,measured_y_m,error_cm") + rows).joinToString("\n")
    }
}

fun cm(m: Double): String = if (abs(m) >= 1) String.format(Locale.US, "%.2f m", abs(m)) else String.format(Locale.US, "%.1f cm", abs(m) * 100)
fun distanceText(m: Double): String = if (m >= 1) String.format(Locale.US, "%.1f m", m) else cm(m)
