// Logic tests for the resistor reader, compiled with its pure-Foundation core:
//   swiftc -O OBRAEssentials/Tools/Resistor/Core/*.swift Tests/ResistorHarness/main.swift -o resistor-harness && ./resistor-harness
// Covers band decoding, SMD codes (3/4-digit, R notation, EIA-96, OCR mix-ups), the colour
// classifier, and the band finder on synthetic strips laid out like a real resistor body.

import Foundation

var failures: [String] = []
func check(_ ok: Bool, _ message: String) {
    print((ok ? "  PASS " : "  FAIL ") + message)
    if !ok { failures.append(message) }
}
func near(_ a: Double, _ b: Double, _ rel: Double = 1e-6) -> Bool { abs(a - b) <= max(1e-9, abs(b) * rel) }

print("\nColour bands")
do {
    let v = ColorCode.decode([.yellow, .violet, .red, .gold])
    check(v != nil && near(v!.ohms, 4700) && v!.tolerance == 5, "yellow violet red gold = 4.7 kΩ ±5%")
    check(v?.formatted == "4.7 kΩ", "formats as 4.7 kΩ (got \(v?.formatted ?? "nil"))")
    check(v?.standardSeries == "E24", "4.7 kΩ is E24")
    let b = ColorCode.decode([.brown, .black, .black, .red, .brown])
    check(b != nil && near(b!.ohms, 10_000) && b!.tolerance == 1, "brown black black red brown = 10 kΩ ±1%")
    let g = ColorCode.decode([.yellow, .violet, .gold, .gold])
    check(g != nil && near(g!.ohms, 4.7), "gold multiplier: 4.7 Ω")
    let s = ColorCode.decode([.red, .red, .silver, .gold])
    check(s != nil && near(s!.ohms, 0.22), "silver multiplier: 0.22 Ω (got \(s?.ohms ?? -1))")
    let three = ColorCode.decode([.brown, .black, .orange])
    check(three != nil && near(three!.ohms, 10_000) && three!.tolerance == 20, "3 bands = 10 kΩ ±20%")
    let six = ColorCode.decode([.brown, .black, .black, .brown, .brown, .red])
    check(six != nil && near(six!.ohms, 1000) && six!.tempco == 50, "6 bands carry the tempco")
    check(ColorCode.decode([.gold, .black, .red, .gold]) == nil, "gold is no digit")
    check(ColorCode.decode([.red, .red, .red, .white]) == nil, "white is no tolerance")
    check(ColorCode.decode([.black])?.ohms == 0, "single black band is a zero-ohm link")
    check(ColorCode.decode([.brown, .black, .white, .gold])?.formatted == "10 GΩ", "white multiplier")
    let r = ColorCode.decode([.brown, .black, .orange, .gold])
    check(r?.rangeText == "9.5 kΩ – 10.5 kΩ", "tolerance range (got \(r?.rangeText ?? "nil"))")
}

print("\nSMD codes")
do {
    func first(_ s: String) -> SMDReading? { SMDCode.decode(s).first }
    check(near(first("103")?.value.ohms ?? -1, 10_000), "103 = 10 kΩ")
    check(near(first("472")?.value.ohms ?? -1, 4700), "472 = 4.7 kΩ")
    check(near(first("100")?.value.ohms ?? -1, 10), "100 = 10 Ω")
    check(near(first("220")?.value.ohms ?? -1, 22), "220 = 22 Ω")
    check(near(first("1002")?.value.ohms ?? -1, 10_000) && first("1002")?.kind == .fourDigit, "1002 = 10 kΩ (4-digit)")
    check(near(first("4R7")?.value.ohms ?? -1, 4.7), "4R7 = 4.7 Ω")
    check(near(first("R47")?.value.ohms ?? -1, 0.47), "R47 = 0.47 Ω")
    check(near(first("R010")?.value.ohms ?? -1, 0.01), "R010 = 10 mΩ")
    check(first("R010")?.value.formatted == "10 mΩ", "10 mΩ formats (got \(first("R010")?.value.formatted ?? "nil"))")
    check(first("000")?.kind == .jumper && first("0")?.value.ohms == 0, "0 / 000 are links")
    check(near(first("01C")?.value.ohms ?? -1, 10_000) && first("01C")?.kind == .eia96, "01C = 10 kΩ (EIA-96)")
    check(near(first("68X")?.value.ohms ?? -1, 49.9), "68X = 49.9 Ω (EIA-96)")
    check(near(first("96F")?.value.ohms ?? -1, 97_600_000), "96F = 97.6 MΩ")
    let tenR = SMDCode.decode("10R")
    check(tenR.count == 2 && near(tenR[0].value.ohms, 10) && near(tenR[1].value.ohms, 1.24), "10R reads 10 Ω first, 1.24 Ω (EIA-96) second")
    check(near(first("1O3")?.value.ohms ?? -1, 10_000), "OCR letter O read as zero")
    check(near(first("l02")?.value.ohms ?? -1, 1000), "OCR letter l read as one")
    check(near(first(" 4 7 2 ")?.value.ohms ?? -1, 4700), "spaces ignored")
    check(SMDCode.decode("ABC").isEmpty, "rubbish rejected")
    check(SMDCode.decode("12345").isEmpty, "too long rejected")
    check(SMDCode.decode("97A").first?.kind != .eia96, "EIA-96 index stops at 96")
}

print("\nSeries tables")
do {
    check(ResistorSeries.e96.count == 96, "E96 has 96 values")
    check(ResistorSeries.e24.count == 24, "E24 has 24 values")
    check(zip(ResistorSeries.e96, ResistorSeries.e96.dropFirst()).allSatisfy { $0 < $1 }, "E96 ascending")
    check(ResistorSeries.series(of: 12_100) == "E96", "12.1 k is E96")
    check(ResistorSeries.series(of: 1234) == nil, "1.234 k is not standard")
}

print("\nColour classifier")
do {
    for c in BandColor.allCases {
        check(BandClassifier.classify(c.photoReference) == c, "\(c.name) reference classifies as itself")
    }
    // A bit of exposure drift shouldn't change the answer.
    check(BandClassifier.classify(RGB(0.82, 0.18, 0.16)) == .red, "brighter red still red")
    check(BandClassifier.classify(RGB(0.32, 0.19, 0.11)) == .brown, "darker brown still brown")
    check(BandClassifier.classify(RGB(0.20, 0.40, 0.80)) == .blue, "lighter blue still blue")
}

print("\nBand finder")
let beige = RGB(0.80, 0.70, 0.52)
let lightBlue = RGB(0.45, 0.65, 0.82)
func strip(body: RGB, bands: [(BandColor, Double, Double)], n: Int = 200, noise: Double = 0.02, seed: UInt64 = 7) -> [RGB] {
    var rng = seed
    func rand() -> Double {
        rng = rng &* 6364136223846793005 &+ 1442695040888963407
        return Double((rng >> 33) % 10_000) / 10_000 - 0.5
    }
    return (0..<n).map { i in
        let x = Double(i) / Double(n)
        var c = body
        for (color, s, e) in bands where x >= s && x < e { c = color.photoReference }
        return RGB(min(1, max(0, c.r + rand() * noise)), min(1, max(0, c.g + rand() * noise)), min(1, max(0, c.b + rand() * noise)))
    }
}
do {
    let layout: [(BandColor, Double, Double)] = [(.yellow, 0.15, 0.22), (.violet, 0.30, 0.37), (.red, 0.45, 0.52), (.gold, 0.74, 0.81)]
    let found = BandFinder.find(profile: strip(body: beige, bands: layout))
    check(found.count == 4, "finds four bands on a beige body (found \(found.count))")
    let best = BandFinder.interpret(found).first
    check(best?.bands == [.yellow, .violet, .red, .gold], "reads yellow violet red gold (got \(best?.key ?? "nil"))")
    check(best.map { near($0.value.ohms, 4700) } == true, "4.7 kΩ")

    // Same part held the other way round.
    let flipped = layout.map { ($0.0, 1 - $0.2, 1 - $0.1) }
    let fbest = BandFinder.interpret(BandFinder.find(profile: strip(body: beige, bands: flipped))).first
    check(fbest?.bands == [.yellow, .violet, .red, .gold], "turns a reversed part round (got \(fbest?.key ?? "nil"))")

    // Five bands on a blue metal-film body.
    let five: [(BandColor, Double, Double)] = [(.brown, 0.14, 0.20), (.black, 0.26, 0.32), (.black, 0.38, 0.44), (.red, 0.50, 0.56), (.brown, 0.76, 0.82)]
    let f5 = BandFinder.find(profile: strip(body: lightBlue, bands: five))
    check(f5.count == 5, "finds five bands on a blue body (found \(f5.count))")
    let b5 = BandFinder.interpret(f5).first
    check(b5.map { near($0.value.ohms, 10_000) } == true, "5-band reads 10 kΩ (got \(b5?.key ?? "nil") \(b5?.value.formatted ?? ""))")

    // Two neighbouring bands of the same colour stay separate.
    let same: [(BandColor, Double, Double)] = [(.red, 0.15, 0.22), (.red, 0.29, 0.36), (.brown, 0.43, 0.50), (.gold, 0.74, 0.81)]
    let fs = BandFinder.find(profile: strip(body: beige, bands: same))
    check(fs.count == 4, "red red kept apart (found \(fs.count))")
    check(BandFinder.interpret(fs).first.map { near($0.value.ohms, 220) } == true, "red red brown gold = 220 Ω")

    // A plain strip with no bands gives nothing.
    check(BandFinder.find(profile: strip(body: beige, bands: [])).isEmpty, "no bands on a plain body")
    check(BandFinder.interpret([]).isEmpty, "nothing to read from nothing")
}

print("\nSteadying")
do {
    var vote = ReadingVote<String>(window: 6, needed: 3)
    check(vote.add("a") == nil, "one reading is not enough")
    _ = vote.add("b")
    _ = vote.add("a")
    check(vote.add("a") == "a", "three of six settles it")
    for _ in 0..<6 { _ = vote.add(nil) }
    check(vote.add("a") == nil, "old readings age out")
}

print("")
if failures.isEmpty {
    print("All resistor checks passed.")
} else {
    print("\(failures.count) FAILED:")
    failures.forEach { print("  - " + $0) }
    exit(1)
}
