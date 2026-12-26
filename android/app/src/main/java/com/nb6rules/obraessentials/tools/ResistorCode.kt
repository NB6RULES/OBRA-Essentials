package com.nb6rules.obraessentials.tools

import java.util.Locale
import kotlin.math.*

// Port of ResistorCode.swift.

data class RGB(val r: Double, val g: Double, val b: Double)

enum class BandColor(val label: String, val display: RGB, val photo: RGB, val tolerance: Double?, val tempco: Int?) {
    black("Black", RGB(0.08, 0.08, 0.08), RGB(0.12, 0.12, 0.12), null, 250),
    brown("Brown", RGB(0.47, 0.27, 0.13), RGB(0.40, 0.24, 0.14), 1.0, 100),
    red("Red", RGB(0.86, 0.13, 0.13), RGB(0.74, 0.15, 0.13), 2.0, 50),
    orange("Orange", RGB(1.0, 0.52, 0.1), RGB(0.90, 0.45, 0.13), 0.05, 15),
    yellow("Yellow", RGB(1.0, 0.86, 0.15), RGB(0.88, 0.76, 0.18), 0.02, 25),
    green("Green", RGB(0.15, 0.62, 0.27), RGB(0.18, 0.50, 0.25), 0.5, 20),
    blue("Blue", RGB(0.15, 0.36, 0.86), RGB(0.16, 0.30, 0.68), 0.25, 10),
    violet("Violet", RGB(0.56, 0.27, 0.75), RGB(0.45, 0.24, 0.55), 0.1, 5),
    grey("Grey", RGB(0.55, 0.55, 0.55), RGB(0.48, 0.48, 0.48), 0.01, 1),
    white("White", RGB(0.96, 0.96, 0.96), RGB(0.90, 0.90, 0.88), null, null),
    gold("Gold", RGB(0.83, 0.66, 0.22), RGB(0.66, 0.53, 0.25), 5.0, null),
    silver("Silver", RGB(0.78, 0.78, 0.8), RGB(0.70, 0.70, 0.72), 10.0, null);

    val digit: Int? get() = if (ordinal <= 9) ordinal else null
    val multiplier: Double get() = when (this) { gold -> 0.1; silver -> 0.01; else -> 10.0.pow(ordinal) }
}

enum class BandRole(val label: String) {
    DIGIT("Digit"), MULTIPLIER("Multiplier"), TOLERANCE("Tolerance"), TEMPCO("Temp. co.");

    fun allows(c: BandColor) = when (this) { DIGIT -> c.digit != null; MULTIPLIER -> true; TOLERANCE -> c.tolerance != null; TEMPCO -> c.tempco != null }

    companion object {
        fun roles(n: Int): List<BandRole> = when (n) {
            3 -> listOf(DIGIT, DIGIT, MULTIPLIER)
            4 -> listOf(DIGIT, DIGIT, MULTIPLIER, TOLERANCE)
            5 -> listOf(DIGIT, DIGIT, DIGIT, MULTIPLIER, TOLERANCE)
            6 -> listOf(DIGIT, DIGIT, DIGIT, MULTIPLIER, TOLERANCE, TEMPCO)
            else -> emptyList()
        }
    }
}

data class ResistorValue(val ohms: Double, val tolerance: Double? = null, val tempco: Int? = null) {
    val formatted get() = ResistorFormat.ohms(ohms)
    val toleranceText get() = tolerance?.let { "±" + ResistorFormat.trim(it) + "%" }
    val rangeText: String? get() {
        val t = tolerance ?: return null
        if (ohms <= 0) return null
        return ResistorFormat.ohms(ohms * (1 - t / 100)) + " – " + ResistorFormat.ohms(ohms * (1 + t / 100))
    }
    val standardSeries get() = ResistorSeries.series(ohms)
}

object ColorCode {
    fun decode(bands: List<BandColor>): ResistorValue? {
        if (bands == listOf(BandColor.black)) return ResistorValue(0.0)
        val roles = BandRole.roles(bands.size)
        if (roles.isEmpty() || bands.zip(roles).any { (b, r) -> !r.allows(b) }) return null
        val digits = roles.count { it == BandRole.DIGIT }
        var sig = 0
        bands.take(digits).forEach { sig = sig * 10 + (it.digit ?: 0) }
        return ResistorValue(roundSig(sig * bands[digits].multiplier),
            if (bands.size >= 4) bands[digits + 1].tolerance else 20.0,
            if (bands.size == 6) bands[5].tempco else null)
    }

    fun roundSig(v: Double): Double {
        if (v == 0.0) return 0.0
        val exp = floor(log10(abs(v))).toInt() - 5
        // Divide by the positive power for small values so 4.7 stays exactly 4.7.
        return if (exp >= 0) round(v / 10.0.pow(exp)) * 10.0.pow(exp) else round(v * 10.0.pow(-exp)) / 10.0.pow(-exp)
    }
}

data class SMDReading(val code: String, val kind: Kind, val value: ResistorValue) {
    enum class Kind(val label: String) { JUMPER("Zero-ohm link"), THREE("3-digit code"), FOUR("4-digit code"), R("R decimal code"), EIA96("EIA-96 code") }
}

object SMDCode {
    private val eia = mapOf('Z' to 0.001, 'Y' to 0.01, 'R' to 0.01, 'X' to 0.1, 'S' to 0.1, 'A' to 1.0,
        'B' to 10.0, 'H' to 10.0, 'C' to 100.0, 'D' to 1000.0, 'E' to 10000.0, 'F' to 100000.0)

    fun decode(raw: String): List<SMDReading> {
        val code = normalise(raw)
        if (code.isEmpty() || code.length > 4) return emptyList()
        if (code.all { it == '0' }) return listOf(SMDReading(code, SMDReading.Kind.JUMPER, ResistorValue(0.0)))
        val out = ArrayList<SMDReading>()
        fun digit(c: Char) = c in '0'..'9'
        if (code.count { it == 'R' } == 1 && code.length >= 2 && code.all { it == 'R' || digit(it) }) {
            var s = code.replace('R', '.')
            if (s.startsWith('.')) s = "0$s"
            if (s.endsWith('.')) s += "0"
            s.toDoubleOrNull()?.let { out += SMDReading(code, SMDReading.Kind.R, ResistorValue(ColorCode.roundSig(it), if (code.length == 4) 1.0 else 5.0)) }
        }
        if (code.all(::digit) && (code.length == 3 || code.length == 4)) {
            val sig = code.dropLast(1).toInt()
            val v = sig * 10.0.pow(code.last() - '0')
            if (sig > 0) out += SMDReading(code, if (code.length == 3) SMDReading.Kind.THREE else SMDReading.Kind.FOUR,
                ResistorValue(ColorCode.roundSig(v), if (code.length == 3) 5.0 else 1.0))
        }
        if (code.length == 3 && digit(code[0]) && digit(code[1])) {
            val idx = code.substring(0, 2).toInt()
            val mult = eia[code[2]]
            if (idx in 1..96 && mult != null)
                out += SMDReading(code, SMDReading.Kind.EIA96, ResistorValue(ColorCode.roundSig(ResistorSeries.e96[idx - 1] * mult), 1.0))
        }
        return out
    }

    fun normalise(raw: String): String {
        val c = raw.uppercase(Locale.US).filter { it.isLetterOrDigit() }.toCharArray()
        if (c.isEmpty()) return ""
        val swaps = mapOf('O' to '0', 'Q' to '0', 'D' to '0', 'I' to '1', 'L' to '1', 'B' to '8', 'G' to '6', 'Z' to '2')
        val last = c.size - 1
        val keepLast = c.size == 3 && eia[c[last]] != null && c[0].isDigit() && (c[1].isDigit() || swaps[c[1]] != null)
        for (i in c.indices) {
            if ((keepLast && i == last) || c[i] == 'R') continue
            swaps[c[i]]?.let { c[i] = it }
        }
        return String(c)
    }
}

object ResistorSeries {
    val e24 = intArrayOf(100, 110, 120, 130, 150, 160, 180, 200, 220, 240, 270, 300, 330, 360, 390, 430, 470, 510, 560, 620, 680, 750, 820, 910)
    val e96 = intArrayOf(
        100, 102, 105, 107, 110, 113, 115, 118, 121, 124, 127, 130, 133, 137, 140, 143,
        147, 150, 154, 158, 162, 165, 169, 174, 178, 182, 187, 191, 196, 200, 205, 210,
        215, 221, 226, 232, 237, 243, 249, 255, 261, 267, 274, 280, 287, 294, 301, 309,
        316, 324, 332, 340, 348, 357, 365, 374, 383, 392, 402, 412, 422, 432, 442, 453,
        464, 475, 487, 499, 511, 523, 536, 549, 562, 576, 590, 604, 619, 634, 649, 665,
        681, 698, 715, 732, 750, 768, 787, 806, 825, 845, 866, 887, 909, 931, 953, 976)

    fun series(ohms: Double): String? {
        if (ohms == 0.0) return "Link"
        if (ohms < 0) return null
        val m = (ohms / 10.0.pow(floor(log10(ohms)) - 2)).roundToInt()
        return if (m in e24) "E24" else if (m in e96) "E96" else null
    }
}

object ResistorFormat {
    fun ohms(v: Double): String {
        if (v == 0.0) return "0 Ω"
        for ((scale, unit) in listOf(1e9 to "GΩ", 1e6 to "MΩ", 1e3 to "kΩ", 1.0 to "Ω", 1e-3 to "mΩ"))
            if (abs(v) >= scale * (1 - 1e-9)) return trim(v / scale) + " " + unit
        return trim(v * 1e3) + " mΩ"
    }

    fun trim(v: Double): String {
        val d = if (abs(v) >= 100) 0 else if (abs(v) >= 10) 1 else if (abs(v) >= 1) 2 else 3
        var s = String.format(Locale.US, "%.${d}f", v)
        if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
        return s
    }
}

data class Lab(val l: Double, val a: Double, val b: Double) {
    fun distance(o: Lab) = sqrt((l - o.l).pow(2) + (a - o.a).pow(2) + (b - o.b).pow(2))
    companion object {
        fun from(c: RGB): Lab {
            fun lin(v: Double) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            val r = lin(c.r); val g = lin(c.g); val b = lin(c.b)
            fun f(t: Double) = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
            val fx = f((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047)
            val fy = f(0.2126 * r + 0.7152 * g + 0.0722 * b)
            val fz = f((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883)
            return Lab(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
        }
    }
}

object BandClassifier {
    private val refs = BandColor.entries.map { it to Lab.from(it.photo) }
    fun ranked(c: RGB): List<Pair<BandColor, Double>> {
        val lab = Lab.from(c)
        return refs.map { (k, r) -> k to sqrt(((lab.l - r.l) * 0.6).pow(2) + (lab.a - r.a).pow(2) + (lab.b - r.b).pow(2)) }.sortedBy { it.second }
    }
    fun classify(c: RGB) = ranked(c)[0].first
}

data class FoundBand(val start: Double, val end: Double, val color: RGB) { val center get() = (start + end) / 2 }

data class ColourReading(val bands: List<BandColor>, val value: ResistorValue, val score: Double) {
    val key get() = bands.joinToString("-") { it.label }
}

object BandFinder {
    fun find(raw: List<RGB>): List<FoundBand> {
        val n = raw.size
        if (n < 30) return emptyList()
        val profile = raw.toMutableList()
        for (i in 1 until n - 1) {
            val a = raw[i - 1]; val b = raw[i]; val c = raw[i + 1]
            profile[i] = RGB((a.r + 2 * b.r + c.r) / 4, (a.g + 2 * b.g + c.g) / 4, (a.b + 2 * b.b + c.b) / 4)
        }
        val labs = profile.map(Lab::from)
        var best = 0; var bestCount = -1
        for (i in 0 until n step max(1, n / 80)) {
            val count = labs.count { labs[i].distance(it) < 11 }
            if (count > bestCount) { bestCount = count; best = i }
        }
        val members = labs.filter { labs[best].distance(it) < 11 }
        if (members.size < n / 4) return emptyList()   // no clear body: not a resistor
        val body = Lab(members.sumOf { it.l } / members.size, members.sumOf { it.a } / members.size, members.sumOf { it.b } / members.size)

        val margin = max(1, (n * 0.04).toInt())
        val mark = BooleanArray(n) { it >= margin && it < n - margin && labs[it].distance(body) > 17 }
        val maxGap = max(1, n / 100)
        var i = 0
        while (i < n) {
            if (mark[i]) {
                var j = i + 1
                while (j < n && mark[j]) j++
                var k = j
                while (k < n && !mark[k] && k - j < maxGap + 1) k++
                if (k < n && mark[k] && k - j <= maxGap) for (t in j until k) mark[t] = true
                i = j
            } else i++
        }
        val minWidth = max(2, (n * 0.015).toInt())
        val bands = ArrayList<FoundBand>()
        i = 0
        while (i < n) {
            if (!mark[i]) { i++; continue }
            var j = i
            while (j < n && mark[j]) j++
            if (j - i >= minWidth) {
                val w = j - i
                val lo = i + w / 5; val hi = max(lo + 1, j - w / 5)
                var r = 0.0; var g = 0.0; var b = 0.0
                for (t in lo until hi) { r += profile[t].r; g += profile[t].g; b += profile[t].b }
                val c = (hi - lo).toDouble()
                bands += FoundBand(i.toDouble() / n, j.toDouble() / n, RGB(r / c, g / c, b / c))
            }
            i = j
        }
        return bands
    }

    fun interpret(found: List<FoundBand>): List<ColourReading> {
        if (found.size !in 3..6) return emptyList()
        val readings = ArrayList<ColourReading>()
        for (reversed in listOf(false, true)) {
            val seq = if (reversed) found.reversed() else found
            val bands = ArrayList<BandColor>()
            var cost = 0.0
            var ok = true
            for ((band, role) in seq.zip(BandRole.roles(seq.size))) {
                val pick = BandClassifier.ranked(band.color).take(5)
                    .firstOrNull { role.allows(it.first) && !(role == BandRole.DIGIT && bands.isEmpty() && it.first == BandColor.black) }
                if (pick == null) { ok = false; break }
                bands += pick.first; cost += pick.second
            }
            if (!ok) continue
            val value = ColorCode.decode(bands) ?: continue
            var score = cost / bands.size
            if (value.standardSeries == null) score += 14
            if (seq.size >= 4) {
                val last = bands[bands.size - (if (seq.size == 6) 2 else 1)]
                if (last == BandColor.gold || last == BandColor.silver) score -= 6
                val gaps = seq.zipWithNext { a, b -> abs(b.start - a.end) }
                val tol = if (seq.size == 6) gaps.size - 2 else gaps.size - 1
                val biggest = gaps.max()
                if (biggest > 0 && gaps[tol] == biggest) score -= 4
            }
            readings += ColourReading(bands, value, score)
        }
        return readings.sortedBy { it.score }
    }
}

class ReadingVote(private val window: Int, private val needed: Int) {
    private val recent = ArrayList<String?>()
    fun add(key: String?): String? {
        recent += key
        while (recent.size > window) recent.removeAt(0)
        val best = recent.filterNotNull().groupingBy { it }.eachCount().maxByOrNull { it.value }
        return best?.takeIf { it.value >= needed }?.key
    }
    fun reset() = recent.clear()
}
