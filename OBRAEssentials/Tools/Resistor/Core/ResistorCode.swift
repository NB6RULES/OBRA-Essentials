import Foundation

// Pure-Foundation logic behind the resistor reader: colour-band and SMD code decoding, the
// colour classifier and the band finder. No UIKit or Vision here, so the logic harness can
// compile it on its own (see Tests/ResistorHarness).

// MARK: - Colour bands

enum BandColor: Int, CaseIterable, Codable, Hashable, Identifiable {
    case black, brown, red, orange, yellow, green, blue, violet, grey, white, gold, silver

    var id: Int { rawValue }

    var name: String {
        switch self {
        case .black: return "Black"
        case .brown: return "Brown"
        case .red: return "Red"
        case .orange: return "Orange"
        case .yellow: return "Yellow"
        case .green: return "Green"
        case .blue: return "Blue"
        case .violet: return "Violet"
        case .grey: return "Grey"
        case .white: return "White"
        case .gold: return "Gold"
        case .silver: return "Silver"
        }
    }

    var digit: Int? { rawValue <= 9 ? rawValue : nil }

    var multiplier: Double? {
        switch self {
        case .gold: return 0.1
        case .silver: return 0.01
        default: return pow(10, Double(rawValue))
        }
    }

    /// Tolerance in percent, for the tolerance band.
    var tolerance: Double? {
        switch self {
        case .brown: return 1
        case .red: return 2
        case .orange: return 0.05
        case .yellow: return 0.02
        case .green: return 0.5
        case .blue: return 0.25
        case .violet: return 0.1
        case .grey: return 0.01
        case .gold: return 5
        case .silver: return 10
        default: return nil
        }
    }

    /// Temperature coefficient in ppm/K, for the sixth band.
    var tempco: Int? {
        switch self {
        case .black: return 250
        case .brown: return 100
        case .red: return 50
        case .orange: return 15
        case .yellow: return 25
        case .green: return 20
        case .blue: return 10
        case .violet: return 5
        case .grey: return 1
        default: return nil
        }
    }

    /// Colour used to draw the band (sRGB, 0...1).
    var display: RGB {
        switch self {
        case .black: return RGB(0.08, 0.08, 0.08)
        case .brown: return RGB(0.47, 0.27, 0.13)
        case .red: return RGB(0.86, 0.13, 0.13)
        case .orange: return RGB(1.0, 0.52, 0.1)
        case .yellow: return RGB(1.0, 0.86, 0.15)
        case .green: return RGB(0.15, 0.62, 0.27)
        case .blue: return RGB(0.15, 0.36, 0.86)
        case .violet: return RGB(0.56, 0.27, 0.75)
        case .grey: return RGB(0.55, 0.55, 0.55)
        case .white: return RGB(0.96, 0.96, 0.96)
        case .gold: return RGB(0.83, 0.66, 0.22)
        case .silver: return RGB(0.78, 0.78, 0.8)
        }
    }

    /// How each colour tends to look in a phone photo of a real resistor, which is duller and
    /// darker than the printed chart. These are what the classifier compares against.
    var photoReference: RGB {
        switch self {
        case .black: return RGB(0.12, 0.12, 0.12)
        case .brown: return RGB(0.40, 0.24, 0.14)
        case .red: return RGB(0.74, 0.15, 0.13)
        case .orange: return RGB(0.90, 0.45, 0.13)
        case .yellow: return RGB(0.88, 0.76, 0.18)
        case .green: return RGB(0.18, 0.50, 0.25)
        case .blue: return RGB(0.16, 0.30, 0.68)
        case .violet: return RGB(0.45, 0.24, 0.55)
        case .grey: return RGB(0.48, 0.48, 0.48)
        case .white: return RGB(0.90, 0.90, 0.88)
        case .gold: return RGB(0.66, 0.53, 0.25)
        case .silver: return RGB(0.70, 0.70, 0.72)
        }
    }
}

/// What each band means, for a given band count.
enum BandRole: String {
    case digit, multiplier, tolerance, tempco

    func allows(_ c: BandColor) -> Bool {
        switch self {
        case .digit: return c.digit != nil
        case .multiplier: return c.multiplier != nil
        case .tolerance: return c.tolerance != nil
        case .tempco: return c.tempco != nil
        }
    }

    var label: String {
        switch self {
        case .digit: return "Digit"
        case .multiplier: return "Multiplier"
        case .tolerance: return "Tolerance"
        case .tempco: return "Temp. co."
        }
    }

    static func roles(forCount n: Int) -> [BandRole] {
        switch n {
        case 3: return [.digit, .digit, .multiplier]
        case 4: return [.digit, .digit, .multiplier, .tolerance]
        case 5: return [.digit, .digit, .digit, .multiplier, .tolerance]
        case 6: return [.digit, .digit, .digit, .multiplier, .tolerance, .tempco]
        default: return []
        }
    }
}

struct ResistorValue: Equatable {
    var ohms: Double
    /// Percent; nil when the marking doesn't say.
    var tolerance: Double?
    var tempco: Int?

    var formatted: String { ResistorFormat.ohms(ohms) }

    var toleranceText: String? {
        guard let t = tolerance else { return nil }
        return "±" + ResistorFormat.trim(t) + "%"
    }

    /// The range the real part should measure within, for the multimeter check.
    var rangeText: String? {
        guard let t = tolerance, ohms > 0 else { return nil }
        let lo = ohms * (1 - t / 100), hi = ohms * (1 + t / 100)
        return ResistorFormat.ohms(lo) + " – " + ResistorFormat.ohms(hi)
    }

    var standardSeries: String? { ResistorSeries.series(of: ohms) }
}

enum ColorCode {
    /// Decodes a band sequence read left to right (tolerance band last). A single black band is
    /// a zero-ohm link.
    static func decode(_ bands: [BandColor]) -> ResistorValue? {
        if bands == [.black] { return ResistorValue(ohms: 0, tolerance: nil, tempco: nil) }
        let roles = BandRole.roles(forCount: bands.count)
        guard !roles.isEmpty else { return nil }
        for (b, r) in zip(bands, roles) where !r.allows(b) { return nil }
        let digitCount = roles.filter { $0 == .digit }.count
        var significand = 0
        for b in bands.prefix(digitCount) { significand = significand * 10 + (b.digit ?? 0) }
        guard let mult = bands[digitCount].multiplier else { return nil }
        let ohms = roundSig(Double(significand) * mult)
        let tol: Double? = bands.count >= 4 ? bands[digitCount + 1].tolerance : 20
        let tc: Int? = bands.count == 6 ? bands[5].tempco : nil
        return ResistorValue(ohms: ohms, tolerance: tol, tempco: tc)
    }

    /// Removes floating-point dust such as 0.47000000000000003.
    static func roundSig(_ v: Double) -> Double {
        guard v != 0 else { return 0 }
        let mag = pow(10, floor(log10(abs(v))) - 5)
        return (v / mag).rounded() * mag
    }
}

// MARK: - SMD codes

struct SMDReading: Equatable {
    enum Kind: String { case jumper, threeDigit, fourDigit, rNotation, eia96 }
    var code: String
    var kind: Kind
    var value: ResistorValue

    var kindLabel: String {
        switch kind {
        case .jumper: return "Zero-ohm link"
        case .threeDigit: return "3-digit code"
        case .fourDigit: return "4-digit code"
        case .rNotation: return "R decimal code"
        case .eia96: return "EIA-96 code"
        }
    }
}

enum SMDCode {
    static let eia96Multipliers: [Character: Double] = [
        "Z": 0.001, "Y": 0.01, "R": 0.01, "X": 0.1, "S": 0.1, "A": 1,
        "B": 10, "H": 10, "C": 100, "D": 1_000, "E": 10_000, "F": 100_000,
    ]

    /// Every sensible reading of a marking, most likely first. Most codes have exactly one; a
    /// few (such as "10R", which is 10 Ω as an R code but 1.24 Ω as EIA-96) have two.
    static func decode(_ raw: String) -> [SMDReading] {
        let code = normalise(raw)
        guard !code.isEmpty, code.count <= 4 else { return [] }
        var out: [SMDReading] = []
        let chars = Array(code)

        if chars.allSatisfy({ $0 == "0" }) {
            return [SMDReading(code: code, kind: .jumper, value: ResistorValue(ohms: 0, tolerance: nil, tempco: nil))]
        }

        let isDigits = chars.allSatisfy { $0.isASCII && $0.isNumber }
        let rCount = chars.filter { $0 == "R" }.count

        // R as the decimal point: 4R7, R47, 10R, 0R22, 1R00.
        if rCount == 1, code.count >= 2, chars.allSatisfy({ $0 == "R" || ($0.isASCII && $0.isNumber) }) {
            var s = code.replacingOccurrences(of: "R", with: ".")
            if s.hasPrefix(".") { s = "0" + s }
            if s.hasSuffix(".") { s += "0" }
            if let v = Double(s) {
                let tol: Double? = code.count == 4 ? 1 : 5
                out.append(SMDReading(code: code, kind: .rNotation, value: ResistorValue(ohms: ColorCode.roundSig(v), tolerance: tol, tempco: nil)))
            }
        }

        // 3-digit (±5%) and 4-digit (±1%) codes: significant figures then the power of ten.
        if isDigits, code.count == 3 || code.count == 4 {
            let digits = chars.compactMap { $0.wholeNumberValue }
            var sig = 0
            for d in digits.dropLast() { sig = sig * 10 + d }
            let exp = digits.last!
            let v = Double(sig) * pow(10, Double(exp))
            if sig > 0 {
                let kind: SMDReading.Kind = code.count == 3 ? .threeDigit : .fourDigit
                out.append(SMDReading(code: code, kind: kind, value: ResistorValue(ohms: ColorCode.roundSig(v), tolerance: code.count == 3 ? 5 : 1, tempco: nil)))
            }
        }

        // EIA-96 (±1%): two digits indexing the E96 table, then a multiplier letter.
        if code.count == 3, chars[0].isNumber, chars[1].isNumber,
           let idx = Int(String(chars[0...1])), (1...96).contains(idx),
           let mult = eia96Multipliers[chars[2]] {
            let v = Double(ResistorSeries.e96[idx - 1]) * mult
            out.append(SMDReading(code: code, kind: .eia96, value: ResistorValue(ohms: ColorCode.roundSig(v), tolerance: 1, tempco: nil)))
        }
        return out
    }

    /// Cleans up OCR text: uppercase, no spaces or punctuation, and the usual letter/number
    /// mix-ups fixed where the marking can only be numeric.
    static func normalise(_ raw: String) -> String {
        var s = raw.uppercased().filter { $0.isLetter || $0.isNumber }
        guard !s.isEmpty else { return s }
        let swaps: [Character: Character] = ["O": "0", "Q": "0", "D": "0", "I": "1", "L": "1", "|": "1", "B": "8", "G": "6", "Z": "2"]
        var chars = Array(s)
        // EIA-96 keeps its last letter; everything before it, and any 4-character or
        // R-free code, must be digits (or the R decimal point).
        let last = chars.count - 1
        let keepLastLetter = chars.count == 3 && eia96Multipliers[chars[last]] != nil
            && chars[0].isNumber && (chars[1].isNumber || swaps[chars[1]] != nil)
        for i in chars.indices {
            if keepLastLetter && i == last { continue }
            if chars[i] == "R" { continue }
            if let to = swaps[chars[i]] { chars[i] = to }
        }
        s = String(chars)
        return s
    }
}

// MARK: - Standard series and formatting

enum ResistorSeries {
    static let e24: [Int] = [100, 110, 120, 130, 150, 160, 180, 200, 220, 240, 270, 300,
                             330, 360, 390, 430, 470, 510, 560, 620, 680, 750, 820, 910]
    static let e96: [Int] = [
        100, 102, 105, 107, 110, 113, 115, 118, 121, 124, 127, 130, 133, 137, 140, 143,
        147, 150, 154, 158, 162, 165, 169, 174, 178, 182, 187, 191, 196, 200, 205, 210,
        215, 221, 226, 232, 237, 243, 249, 255, 261, 267, 274, 280, 287, 294, 301, 309,
        316, 324, 332, 340, 348, 357, 365, 374, 383, 392, 402, 412, 422, 432, 442, 453,
        464, 475, 487, 499, 511, 523, 536, 549, 562, 576, 590, 604, 619, 634, 649, 665,
        681, 698, 715, 732, 750, 768, 787, 806, 825, 845, 866, 887, 909, 931, 953, 976,
    ]

    /// The value scaled to three figures (100...999), or nil for zero.
    static func mantissa(_ ohms: Double) -> Int? {
        guard ohms > 0 else { return nil }
        let m = ohms / pow(10, floor(log10(ohms)) - 2)
        return Int(m.rounded())
    }

    /// "E24" or "E96" when the value is a standard one, else nil. Zero counts as standard.
    static func series(of ohms: Double) -> String? {
        if ohms == 0 { return "Link" }
        guard let m = mantissa(ohms) else { return nil }
        if e24.contains(m) { return "E24" }
        if e96.contains(m) { return "E96" }
        return nil
    }
}

enum ResistorFormat {
    static func ohms(_ v: Double) -> String {
        if v == 0 { return "0 Ω" }
        let units: [(Double, String)] = [(1e9, "GΩ"), (1e6, "MΩ"), (1e3, "kΩ"), (1, "Ω"), (1e-3, "mΩ")]
        for (scale, unit) in units where abs(v) >= scale {
            return trim(v / scale) + " " + unit
        }
        return trim(v * 1e3) + " mΩ"
    }

    /// Up to three significant figures, no trailing zeros.
    static func trim(_ v: Double) -> String {
        let decimals: Int
        switch abs(v) {
        case 100...: decimals = 0
        case 10...: decimals = 1
        case 1...: decimals = 2
        default: decimals = 3
        }
        var s = String(format: "%.\(decimals)f", v)
        if s.contains(".") {
            while s.hasSuffix("0") { s.removeLast() }
            if s.hasSuffix(".") { s.removeLast() }
        }
        return s
    }
}

// MARK: - Colour maths

struct RGB: Equatable {
    var r: Double, g: Double, b: Double
    init(_ r: Double, _ g: Double, _ b: Double) { self.r = r; self.g = g; self.b = b }
}

struct Lab: Equatable {
    var l: Double, a: Double, b: Double

    func distance(_ o: Lab) -> Double {
        let dl = l - o.l, da = a - o.a, db = b - o.b
        return (dl * dl + da * da + db * db).squareRoot()
    }

    var chroma: Double { (a * a + b * b).squareRoot() }

    static func from(_ c: RGB) -> Lab {
        func lin(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        let r = lin(c.r), g = lin(c.g), b = lin(c.b)
        let x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
        let y = (0.2126 * r + 0.7152 * g + 0.0722 * b)
        let z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        func f(_ t: Double) -> Double { t > 0.008856 ? cbrt(t) : 7.787 * t + 16 / 116 }
        let fx = f(x), fy = f(y), fz = f(z)
        return Lab(l: 116 * fy - 16, a: 500 * (fx - fy), b: 200 * (fy - fz))
    }
}

enum BandClassifier {
    private static let references: [(BandColor, Lab)] = BandColor.allCases.map { ($0, Lab.from($0.photoReference)) }

    /// Every colour, closest first, with its distance. Lightness counts for less than hue
    /// because exposure moves it around far more than it moves hue.
    static func ranked(_ c: RGB) -> [(color: BandColor, distance: Double)] {
        let lab = Lab.from(c)
        return references.map { ref -> (color: BandColor, distance: Double) in
            let dl = (lab.l - ref.1.l) * 0.6, da = lab.a - ref.1.a, db = lab.b - ref.1.b
            return (ref.0, (dl * dl + da * da + db * db).squareRoot())
        }
        .sorted { $0.distance < $1.distance }
    }

    static func classify(_ c: RGB) -> BandColor { ranked(c)[0].color }
}

// MARK: - Finding bands along the body

struct FoundBand: Equatable {
    /// Positions as fractions of the scanned strip (0...1).
    var start: Double
    var end: Double
    var color: RGB
    var center: Double { (start + end) / 2 }
}

struct ColourReading: Equatable {
    var bands: [BandColor]
    var value: ResistorValue
    /// Lower is a more confident reading.
    var score: Double
    var key: String { bands.map(\.name).joined(separator: "-") }
}

enum BandFinder {
    /// Finds the coloured stripes in a strip of colours sampled along the resistor body, left
    /// to right. The body colour is whatever most of the strip agrees on; anything that stands
    /// well apart from it, wide enough, is a band.
    static func find(profile raw: [RGB]) -> [FoundBand] {
        let n = raw.count
        guard n >= 30 else { return [] }

        // Light smoothing to calm sensor noise.
        var profile = raw
        for i in 1..<(n - 1) {
            let a = raw[i - 1], b = raw[i], c = raw[i + 1]
            profile[i] = RGB((a.r + 2 * b.r + c.r) / 4, (a.g + 2 * b.g + c.g) / 4, (a.b + 2 * b.b + c.b) / 4)
        }
        let labs = profile.map(Lab.from)

        // Body colour: the column with the most close neighbours, averaged with them.
        var bestIdx = 0, bestCount = -1
        let step = max(1, n / 80)
        for i in stride(from: 0, to: n, by: step) {
            var count = 0
            for j in 0..<n where labs[i].distance(labs[j]) < 11 { count += 1 }
            if count > bestCount { bestCount = count; bestIdx = i }
        }
        let bodyMembers = (0..<n).filter { labs[bestIdx].distance(labs[$0]) < 11 }
        guard bodyMembers.count >= n / 4 else { return [] }   // no clear body: not a resistor
        let body = Lab(l: bodyMembers.map { labs[$0].l }.reduce(0, +) / Double(bodyMembers.count),
                       a: bodyMembers.map { labs[$0].a }.reduce(0, +) / Double(bodyMembers.count),
                       b: bodyMembers.map { labs[$0].b }.reduce(0, +) / Double(bodyMembers.count))

        // Columns that differ from the body. The ends of the strip are ignored: that's where
        // the caps, leads and background creep in.
        let margin = max(1, Int(Double(n) * 0.04))
        var mark = (0..<n).map { i -> Bool in
            guard i >= margin, i < n - margin else { return false }
            return labs[i].distance(body) > 17
        }

        // Close tiny gaps inside a band, then drop specks.
        let maxGap = max(1, n / 100)
        var i = 0
        while i < n {
            if mark[i] {
                var j = i + 1
                while j < n, mark[j] { j += 1 }
                var k = j
                while k < n, !mark[k], k - j < maxGap + 1 { k += 1 }
                if k < n, mark[k], k - j <= maxGap { for t in j..<k { mark[t] = true } }
                i = j
            } else { i += 1 }
        }

        let minWidth = max(2, Int(Double(n) * 0.015))
        var bands: [FoundBand] = []
        i = 0
        while i < n {
            guard mark[i] else { i += 1; continue }
            var j = i
            while j < n, mark[j] { j += 1 }
            if j - i >= minWidth {
                // Average the middle of the run so the soft edges don't tint it.
                let w = j - i
                let lo = i + w / 5, hi = max(lo + 1, j - w / 5)
                var r = 0.0, g = 0.0, b = 0.0
                for t in lo..<hi { r += profile[t].r; g += profile[t].g; b += profile[t].b }
                let c = Double(hi - lo)
                bands.append(FoundBand(start: Double(i) / Double(n), end: Double(j) / Double(n), color: RGB(r / c, g / c, b / c)))
            }
            i = j
        }
        return bands
    }

    /// Turns found bands into readings, best first. Tries both ways round and, for each band,
    /// the nearest few colours that make sense in its position, then prefers standard values,
    /// a gold or silver band at the end, and the wider gap before the tolerance band.
    static func interpret(_ found: [FoundBand]) -> [ColourReading] {
        guard (3...6).contains(found.count) else { return [] }
        var readings: [ColourReading] = []
        for reversed in [false, true] {
            let seq = reversed ? Array(found.reversed()) : found
            let roles = BandRole.roles(forCount: seq.count)
            var bands: [BandColor] = []
            var cost = 0.0
            var ok = true
            for (band, role) in zip(seq, roles) {
                let options = BandClassifier.ranked(band.color)
                guard let pick = options.prefix(5).first(where: { role.allows($0.color) && !(role == .digit && bands.isEmpty && $0.color == .black) }) else { ok = false; break }
                bands.append(pick.color)
                cost += pick.distance
            }
            guard ok, let value = ColorCode.decode(bands) else { continue }
            var score = cost / Double(bands.count)
            if value.standardSeries == nil { score += 14 }
            if seq.count >= 4 {
                let last = bands[bands.count - (seq.count == 6 ? 2 : 1)]
                if last == .gold || last == .silver { score -= 6 }
                // Tolerance band usually sits apart from the others.
                let gaps = zip(seq, seq.dropFirst()).map { abs($1.start - $0.end) }
                let tolGapIdx = seq.count == 6 ? gaps.count - 2 : gaps.count - 1
                if let maxGap = gaps.max(), maxGap > 0, gaps[tolGapIdx] == maxGap { score -= 4 }
            }
            readings.append(ColourReading(bands: bands, value: value, score: score))
        }
        return readings.sorted { $0.score < $1.score }
    }
}

// MARK: - Steadying readings over frames

/// Keeps the last few readings and reports one only once it has come up often enough, so the
/// answer doesn't flicker as the camera moves.
struct ReadingVote<Key: Hashable> {
    let window: Int
    let needed: Int
    private(set) var recent: [Key?] = []

    init(window: Int, needed: Int) { self.window = window; self.needed = needed }

    mutating func add(_ key: Key?) -> Key? {
        recent.append(key)
        if recent.count > window { recent.removeFirst(recent.count - window) }
        var counts: [Key: Int] = [:]
        for k in recent.compactMap({ $0 }) { counts[k, default: 0] += 1 }
        guard let best = counts.max(by: { $0.value < $1.value }), best.value >= needed else { return nil }
        return best.key
    }

    mutating func reset() { recent.removeAll() }
}
