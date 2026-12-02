import Foundation

// Presentation timer logic. Pure Foundation so it can be compiled and tested on CI
// without a simulator (see Tests/TimerHarness).

/// One person on the running order, with the time they were given and the time they have used.
struct Speaker: Identifiable, Codable, Hashable {
    var id: UUID
    var name: String
    /// Time this person was given, in seconds.
    var allotted: TimeInterval
    /// Time already used, in seconds. Does not include the stretch currently being timed.
    var accrued: TimeInterval

    init(id: UUID = UUID(), name: String, allotted: TimeInterval, accrued: TimeInterval = 0) {
        self.id = id
        self.name = name
        self.allotted = allotted
        self.accrued = accrued
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(UUID.self, forKey: .id) ?? UUID()
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? "Speaker"
        allotted = try c.decodeIfPresent(TimeInterval.self, forKey: .allotted) ?? 300
        accrued = try c.decodeIfPresent(TimeInterval.self, forKey: .accrued) ?? 0
    }
}

/// The whole running order plus the clock state.
///
/// Time is never stored as a countdown that has to be decremented by a ticker: the engine keeps
/// the committed seconds per speaker and the `Date` the current stretch started, so the numbers
/// stay right across a backgrounded app, a locked screen or a dropped tick.
struct PresentationTimer: Codable, Equatable {
    enum Phase: String, Codable { case idle, running, paused, finished }

    /// How a speaker is doing against their own allowance.
    enum Severity: String, Codable { case normal, warning, over }

    var speakers: [Speaker]
    /// Index of the speaker being timed.
    var index: Int
    /// When the current stretch started; `nil` when the clock is stopped.
    var startedAt: Date?
    /// Set once the last speaker has been passed.
    var isFinished: Bool
    /// How long before a speaker's time is up that they count as being on a warning.
    var warningLead: TimeInterval
    var hapticsOn: Bool

    static let defaultAllotted: TimeInterval = 300
    static let minAllotted: TimeInterval = 5
    static let maxAllotted: TimeInterval = 6 * 3600
    static let maxSpeakers = 24

    init(speakers: [Speaker] = PresentationTimer.defaultRoster(),
         index: Int = 0,
         startedAt: Date? = nil,
         isFinished: Bool = false,
         warningLead: TimeInterval = 30,
         hapticsOn: Bool = true) {
        self.speakers = speakers
        self.index = index
        self.startedAt = startedAt
        self.isFinished = isFinished
        self.warningLead = warningLead
        self.hapticsOn = hapticsOn
        clampIndex()
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        speakers = try c.decodeIfPresent([Speaker].self, forKey: .speakers) ?? PresentationTimer.defaultRoster()
        index = try c.decodeIfPresent(Int.self, forKey: .index) ?? 0
        startedAt = try c.decodeIfPresent(Date.self, forKey: .startedAt)
        isFinished = try c.decodeIfPresent(Bool.self, forKey: .isFinished) ?? false
        warningLead = try c.decodeIfPresent(TimeInterval.self, forKey: .warningLead) ?? 30
        hapticsOn = try c.decodeIfPresent(Bool.self, forKey: .hapticsOn) ?? true
        clampIndex()
    }

    /// Four speakers with five minutes each: the common case, ready to start.
    static func defaultRoster(count: Int = 4, allotted: TimeInterval = PresentationTimer.defaultAllotted) -> [Speaker] {
        (1...max(1, count)).map { Speaker(name: "Speaker \($0)", allotted: allotted) }
    }

    // MARK: - State

    var isRunning: Bool { startedAt != nil }
    var isEmpty: Bool { speakers.isEmpty }

    var phase: Phase {
        if isFinished { return .finished }
        if startedAt != nil { return .running }
        return hasStarted ? .paused : .idle
    }

    /// True once any time at all has been put on the clock.
    var hasStarted: Bool { index > 0 || speakers.contains { $0.accrued > 0 } }

    var current: Speaker? { speakers.indices.contains(index) ? speakers[index] : nil }

    // MARK: - Readings
    //
    // Everything takes `now` rather than reading the clock itself, so the views can drive it off a
    // timeline and the tests can drive it off a fixed date.

    /// Time this speaker has used, including the stretch in progress.
    func elapsed(at i: Int, now: Date) -> TimeInterval {
        guard speakers.indices.contains(i) else { return 0 }
        var used = speakers[i].accrued
        if i == index, let started = startedAt {
            used += max(0, now.timeIntervalSince(started))
        }
        return used
    }

    /// Time this speaker has left. Negative once they are over.
    func remaining(at i: Int, now: Date) -> TimeInterval {
        guard speakers.indices.contains(i) else { return 0 }
        return speakers[i].allotted - elapsed(at: i, now: now)
    }

    /// How far through their own slot this speaker is, 0...1.
    func progress(at i: Int, now: Date) -> Double {
        guard speakers.indices.contains(i), speakers[i].allotted > 0 else { return 0 }
        return min(1, max(0, elapsed(at: i, now: now) / speakers[i].allotted))
    }

    func severity(at i: Int, now: Date) -> Severity {
        let left = remaining(at: i, now: now)
        if left <= 0 { return .over }
        if left <= warningLead { return .warning }
        return .normal
    }

    var totalAllotted: TimeInterval { speakers.reduce(0) { $0 + $1.allotted } }

    /// Time used by the whole presentation so far.
    func totalElapsed(now: Date) -> TimeInterval {
        speakers.indices.reduce(0) { $0 + elapsed(at: $1, now: now) }
    }

    /// Time the whole presentation has left. Negative once it has run long.
    func totalRemaining(now: Date) -> TimeInterval { totalAllotted - totalElapsed(now: now) }

    func totalProgress(now: Date) -> Double {
        guard totalAllotted > 0 else { return isFinished ? 1 : 0 }
        return min(1, max(0, totalElapsed(now: now) / totalAllotted))
    }

    /// Time left in the slots of everyone still to come, the current speaker included.
    func remainingForRestOfRun(now: Date) -> TimeInterval {
        guard !isFinished else { return 0 }
        return speakers.indices.filter { $0 >= index }.reduce(0) { $0 + remaining(at: $1, now: now) }
    }

    var position: String {
        guard !speakers.isEmpty else { return "" }
        if isFinished { return "Done" }
        return "Speaker \(index + 1) of \(speakers.count)"
    }

    // MARK: - Clock

    /// Banks the stretch in progress against the current speaker and restarts the stretch from `now`.
    private mutating func mark(_ now: Date) {
        guard let started = startedAt else { return }
        if speakers.indices.contains(index) {
            speakers[index].accrued += max(0, now.timeIntervalSince(started))
        }
        startedAt = now
    }

    mutating func start(_ now: Date) {
        guard !isFinished, !speakers.isEmpty, startedAt == nil else { return }
        startedAt = now
    }

    mutating func pause(_ now: Date) {
        guard startedAt != nil else { return }
        mark(now)
        startedAt = nil
    }

    mutating func toggle(_ now: Date) {
        if startedAt == nil { start(now) } else { pause(now) }
    }

    /// Hands over to the next speaker, keeping the clock running. Past the last speaker the run ends.
    mutating func next(_ now: Date) {
        guard !speakers.isEmpty, !isFinished else { return }
        mark(now)
        if index + 1 < speakers.count {
            index += 1
        } else {
            isFinished = true
            startedAt = nil
        }
    }

    /// Goes back to the speaker before this one, keeping whatever time each has already used.
    mutating func previous(_ now: Date) {
        guard !speakers.isEmpty else { return }
        mark(now)
        if isFinished {
            isFinished = false
        } else if index > 0 {
            index -= 1
        }
    }

    /// Jumps straight to a speaker, for a running order that changes on the day.
    mutating func select(_ i: Int, now: Date) {
        guard speakers.indices.contains(i) else { return }
        mark(now)
        index = i
        isFinished = false
    }

    /// Puts every clock back to zero and returns to the first speaker. Allowances are kept.
    mutating func reset() {
        for i in speakers.indices { speakers[i].accrued = 0 }
        index = 0
        startedAt = nil
        isFinished = false
    }

    // MARK: - Running order

    @discardableResult
    mutating func addSpeaker(name: String? = nil, allotted: TimeInterval? = nil) -> Bool {
        guard speakers.count < PresentationTimer.maxSpeakers else { return false }
        let fallback = allotted ?? speakers.last?.allotted ?? PresentationTimer.defaultAllotted
        speakers.append(Speaker(name: name ?? "Speaker \(speakers.count + 1)",
                                allotted: PresentationTimer.clampAllotted(fallback)))
        return true
    }

    mutating func removeSpeaker(at i: Int, now: Date = Date()) {
        guard speakers.indices.contains(i) else { return }
        // Keep the clock on whoever is speaking: dropping someone earlier in the order shifts the
        // index down, dropping the current speaker moves the slot on to whoever took their place
        // and the part-used stretch goes with the person who left.
        if startedAt != nil, i == index { startedAt = now }
        speakers.remove(at: i)
        if i < index { index -= 1 }
        clampIndex()
        if speakers.isEmpty { isFinished = false; startedAt = nil }
    }

    mutating func move(from source: Int, to destination: Int) {
        guard speakers.indices.contains(source) else { return }
        let currentID = current?.id
        let moved = speakers.remove(at: source)
        speakers.insert(moved, at: min(max(0, destination), speakers.count))
        if let id = currentID, let found = speakers.firstIndex(where: { $0.id == id }) { index = found }
        clampIndex()
    }

    mutating func setAllotted(_ seconds: TimeInterval, at i: Int) {
        guard speakers.indices.contains(i) else { return }
        speakers[i].allotted = PresentationTimer.clampAllotted(seconds)
    }

    mutating func setAllottedForAll(_ seconds: TimeInterval) {
        let t = PresentationTimer.clampAllotted(seconds)
        for i in speakers.indices { speakers[i].allotted = t }
    }

    /// Spreads a whole-presentation length evenly over everyone, rounded to the nearest 5 seconds.
    mutating func splitEvenly(total seconds: TimeInterval) {
        guard !speakers.isEmpty else { return }
        let each = (seconds / Double(speakers.count) / 5).rounded() * 5
        setAllottedForAll(each)
    }

    mutating func rename(_ name: String, at i: Int) {
        guard speakers.indices.contains(i) else { return }
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        speakers[i].name = trimmed.isEmpty ? "Speaker \(i + 1)" : trimmed
    }

    static func clampAllotted(_ seconds: TimeInterval) -> TimeInterval {
        min(maxAllotted, max(minAllotted, seconds.rounded()))
    }

    private mutating func clampIndex() {
        if speakers.isEmpty { index = 0 } else { index = min(max(0, index), speakers.count - 1) }
    }
}

/// Clock text for the timer screens.
enum TimeText {
    /// `m:ss`, or `h:mm:ss` past an hour, with a leading minus when negative.
    static func hms(_ whole: Int) -> String {
        let total = abs(whole)
        let h = total / 3600, m = (total % 3600) / 60, s = total % 60
        let sign = whole < 0 ? "-" : ""
        if h > 0 { return String(format: "%@%d:%02d:%02d", sign, h, m, s) }
        return String(format: "%@%d:%02d", sign, m, s)
    }

    /// A countdown: rounds away from zero, so a full slot reads as its whole length and an
    /// overrun starts at -0:01.
    static func countdown(_ seconds: TimeInterval) -> String {
        hms(Int(seconds.rounded(seconds < 0 ? .down : .up)))
    }

    /// A count up: rounds towards zero, so it reads 0:00 for the first second.
    static func elapsed(_ seconds: TimeInterval) -> String {
        hms(Int(seconds.rounded(.down)))
    }

    /// `5 min`, `5 min 30 s`, `1 h 05 min` — for the running-order rows.
    static func allowance(_ seconds: TimeInterval) -> String {
        let total = Int(max(0, seconds).rounded())
        let h = total / 3600, m = (total % 3600) / 60, s = total % 60
        if h > 0 { return s == 0 ? String(format: "%d h %02d min", h, m) : String(format: "%d h %02d min %02d s", h, m, s) }
        if m > 0 { return s == 0 ? "\(m) min" : "\(m) min \(s) s" }
        return "\(s) s"
    }
}
