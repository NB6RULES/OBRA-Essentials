// Logic tests for the presentation timer, compiled with its pure-Foundation core:
//   swiftc -O OBRAEssentials/Tools/Timer/Core/*.swift Tests/TimerHarness/main.swift -o timer-harness && ./timer-harness
// The clock is driven by dates handed in, so a whole presentation can be run through in no time
// and the awkward cases (overrun, a handover out of order, the app sitting in the background)
// are checked exactly.

import Foundation

var failures: [String] = []
func check(_ ok: Bool, _ message: String) {
    print((ok ? "  PASS " : "  FAIL ") + message)
    if !ok { failures.append(message) }
}
func near(_ a: TimeInterval, _ b: TimeInterval, _ tol: TimeInterval = 0.001) -> Bool { abs(a - b) < tol }

let t0 = Date(timeIntervalSince1970: 1_700_000_000)
func at(_ seconds: TimeInterval) -> Date { t0.addingTimeInterval(seconds) }

print("\nDefault running order")
do {
    let plan = PresentationTimer()
    check(plan.speakers.count == 4, "four speakers out of the box")
    check(near(plan.totalAllotted, 1200), "twenty minutes in total")
    check(plan.phase == .idle, "starts idle")
    check(plan.position == "Speaker 1 of 4", "position reads the first speaker")
    check(near(plan.remaining(at: 0, now: at(0)), 300), "first speaker has their whole slot")
    check(near(plan.totalElapsed(now: at(999)), 0), "a stopped clock does not move")
}

print("\nRunning, pausing and resuming")
do {
    var plan = PresentationTimer()
    plan.start(at(0))
    check(plan.isRunning && plan.phase == .running, "running once started")
    check(near(plan.elapsed(at: 0, now: at(42)), 42), "elapsed follows the clock")
    check(near(plan.remaining(at: 0, now: at(42)), 258), "remaining counts down")
    check(near(plan.progress(at: 0, now: at(150)), 0.5), "progress is halfway at half the slot")

    plan.pause(at(60))
    check(!plan.isRunning && plan.phase == .paused, "paused banks the time")
    check(near(plan.elapsed(at: 0, now: at(5000)), 60), "a paused clock holds at 60 s")

    plan.start(at(100))
    check(near(plan.elapsed(at: 0, now: at(130)), 90), "resuming adds to the banked time, not the gap")

    plan.toggle(at(140))
    check(!plan.isRunning, "toggle pauses")
    plan.toggle(at(200))
    check(plan.isRunning, "toggle starts again")
    check(near(plan.elapsed(at: 0, now: at(210)), 110), "toggling keeps the total right")
}

print("\nHandover")
do {
    var plan = PresentationTimer()
    plan.start(at(0))
    plan.next(at(200))
    check(plan.index == 1, "next moves to the second speaker")
    check(plan.isRunning, "the clock keeps running through a handover")
    check(near(plan.elapsed(at: 0, now: at(500)), 200), "the first speaker's time is frozen at handover")
    check(near(plan.elapsed(at: 1, now: at(500)), 300), "the second speaker's time starts from the handover")
    check(near(plan.totalElapsed(now: at(500)), 500), "the total is the sum of both")
    check(near(plan.totalRemaining(now: at(500)), 700), "the total left is the plan minus the sum")

    plan.previous(at(500))
    check(plan.index == 0 && plan.isRunning, "previous steps back without stopping")
    check(near(plan.elapsed(at: 1, now: at(500)), 300), "the second speaker keeps what they used")
    check(near(plan.elapsed(at: 0, now: at(560)), 260), "the first speaker picks up where they left off")
    check(near(plan.remaining(at: 0, now: at(560)), 40), "and has the rest of their slot left")

    plan.select(3, now: at(560))
    check(plan.index == 3, "can jump straight to the last speaker")
    check(near(plan.elapsed(at: 3, now: at(600)), 40), "the jumped-to speaker starts from the jump")
}

print("\nOverrun")
do {
    var plan = PresentationTimer(speakers: [Speaker(name: "A", allotted: 60)], warningLead: 30)
    plan.start(at(0))
    check(plan.severity(at: 0, now: at(10)) == .normal, "inside the slot is normal")
    check(plan.severity(at: 0, now: at(30)) == .warning, "warning once the lead is reached")
    check(plan.severity(at: 0, now: at(60)) == .over, "over the moment the slot runs out")
    check(near(plan.remaining(at: 0, now: at(75)), -15), "remaining goes negative by the overrun")
    check(near(plan.progress(at: 0, now: at(75)), 1), "progress stops at full")
    check(near(plan.totalRemaining(now: at(75)), -15), "the whole presentation is 15 s long")
    check(plan.totalProgress(now: at(75)) == 1, "overall progress stops at full")
}

print("\nFinishing")
do {
    var plan = PresentationTimer(speakers: PresentationTimer.defaultRoster(count: 2, allotted: 120))
    plan.start(at(0))
    plan.next(at(100))
    plan.next(at(250))
    check(plan.isFinished && plan.phase == .finished, "past the last speaker the run is finished")
    check(!plan.isRunning, "the clock stops at the end")
    check(near(plan.totalElapsed(now: at(9999)), 250), "the final total holds")
    check(plan.position == "Done", "position reads done")
    plan.start(at(300))
    check(!plan.isRunning, "a finished run will not start again until it is reset")

    plan.previous(at(300))
    check(!plan.isFinished && plan.index == 1, "going back reopens the last speaker")

    plan.reset()
    check(plan.phase == .idle && plan.index == 0, "reset goes back to the start")
    check(near(plan.totalElapsed(now: at(400)), 0), "reset clears every clock")
    check(near(plan.totalAllotted, 240), "reset keeps the allowances")
}

print("\nTime left in the rest of the run")
do {
    var plan = PresentationTimer(speakers: PresentationTimer.defaultRoster(count: 3, allotted: 100))
    plan.start(at(0))
    plan.next(at(40))
    check(near(plan.remainingForRestOfRun(now: at(40)), 200), "two untouched slots left at handover")
    check(near(plan.remainingForRestOfRun(now: at(90)), 150), "the current speaker's spend comes off it")
    check(near(plan.remainingForRestOfRun(now: at(190)), 50), "an overrun eats into it")
}

print("\nA backgrounded app")
do {
    // Nothing ticks while the phone is locked, so the readings have to come from the dates alone.
    var plan = PresentationTimer(speakers: [Speaker(name: "A", allotted: 600)])
    plan.start(at(0))
    let afterAWhile = plan.elapsed(at: 0, now: at(427.5))
    check(near(afterAWhile, 427.5), "time passes with no ticks at all")
    plan.pause(at(427.5))
    check(near(plan.elapsed(at: 0, now: at(1_000_000)), 427.5), "and stays banked")
}

print("\nEditing the running order")
do {
    var plan = PresentationTimer(speakers: PresentationTimer.defaultRoster(count: 3, allotted: 60))
    plan.start(at(0))
    plan.next(at(30))
    check(plan.index == 1, "on the second speaker")

    plan.removeSpeaker(at: 0, now: at(30))
    check(plan.speakers.count == 2 && plan.index == 0, "dropping an earlier speaker keeps the clock on the same person")
    check(near(plan.elapsed(at: 0, now: at(60)), 30), "and on the same running total")

    plan.addSpeaker(name: "Guest", allotted: 90)
    check(plan.speakers.count == 3 && plan.speakers[2].name == "Guest", "a speaker can be added at the end")
    check(near(plan.totalAllotted, 210), "the total picks up the new slot")

    plan.move(from: 2, to: 0)
    check(plan.speakers[0].name == "Guest" && plan.index == 1, "reordering follows the current speaker")

    plan.rename("   ", at: 0)
    check(plan.speakers[0].name == "Speaker 1", "a blank name falls back to a numbered one")

    plan.setAllotted(45, at: 0)
    check(near(plan.speakers[0].allotted, 45), "a single slot can be set")
    plan.setAllottedForAll(120)
    check(plan.speakers.allSatisfy { near($0.allotted, 120) }, "everyone can be set at once")
    plan.splitEvenly(total: 600)
    check(plan.speakers.allSatisfy { near($0.allotted, 200) }, "a total splits evenly")
    plan.splitEvenly(total: 100)
    check(plan.speakers.allSatisfy { near($0.allotted, 35) }, "an uneven split rounds to 5 s")

    plan.setAllotted(0, at: 0)
    check(near(plan.speakers[0].allotted, PresentationTimer.minAllotted), "a slot cannot be zero")
    plan.setAllotted(99_999, at: 0)
    check(near(plan.speakers[0].allotted, PresentationTimer.maxAllotted), "a slot is capped at six hours")

    var full = PresentationTimer(speakers: PresentationTimer.defaultRoster(count: PresentationTimer.maxSpeakers))
    check(full.addSpeaker() == false, "the running order has a ceiling")

    var last = PresentationTimer(speakers: [Speaker(name: "Only", allotted: 60)])
    last.start(at(0))
    last.removeSpeaker(at: 0, now: at(10))
    check(last.speakers.isEmpty && !last.isRunning && last.index == 0, "removing the last speaker leaves a clean slate")
}

print("\nSaving and loading")
do {
    var plan = PresentationTimer(speakers: PresentationTimer.defaultRoster(count: 3, allotted: 90), warningLead: 60, hapticsOn: false)
    plan.start(at(0))
    plan.next(at(45))
    let encoder = JSONEncoder(); encoder.dateEncodingStrategy = .secondsSince1970
    let decoder = JSONDecoder(); decoder.dateDecodingStrategy = .secondsSince1970
    guard let data = try? encoder.encode(plan), let back = try? decoder.decode(PresentationTimer.self, from: data) else {
        check(false, "the plan survives a save and load"); exit(1)
    }
    check(back == plan, "the plan survives a save and load")
    check(near(back.elapsed(at: 0, now: at(100)), 45) && back.isRunning, "a saved run is still running when it comes back")
    check(back.warningLead == 60 && back.hapticsOn == false, "the options come back too")

    // An older or half-written file should still open on something sensible.
    let sparse = Data(#"{"index":0}"#.utf8)
    if let lenient = try? decoder.decode(PresentationTimer.self, from: sparse) {
        check(lenient.speakers.count == 4 && near(lenient.warningLead, 30), "a file missing fields falls back to the defaults")
    } else {
        check(false, "a file missing fields falls back to the defaults")
    }

    let outOfRange = Data(#"{"index":57}"#.utf8)
    if let clamped = try? decoder.decode(PresentationTimer.self, from: outOfRange) {
        check(clamped.index == clamped.speakers.count - 1, "an index past the end is pulled back")
    } else {
        check(false, "an index past the end is pulled back")
    }
}

print("\nClock text")
do {
    check(TimeText.countdown(300) == "5:00", "a full five minutes")
    check(TimeText.countdown(299.5) == "5:00", "a countdown rounds up, so a fresh slot reads whole")
    check(TimeText.countdown(0.4) == "0:01", "the last part-second still shows")
    check(TimeText.countdown(0) == "0:00", "zero is zero")
    check(TimeText.countdown(-0.4) == "-0:01", "an overrun starts at minus one")
    check(TimeText.countdown(-75) == "-1:15", "an overrun past a minute")
    check(TimeText.countdown(3600) == "1:00:00", "an hour gets an hours field")
    check(TimeText.countdown(3725) == "1:02:05", "an hour, two minutes, five seconds")
    check(TimeText.elapsed(0.9) == "0:00", "a count up rounds down")
    check(TimeText.elapsed(59.9) == "0:59", "and does not round into the next minute")
    check(TimeText.allowance(300) == "5 min", "a round allowance")
    check(TimeText.allowance(330) == "5 min 30 s", "an allowance with seconds")
    check(TimeText.allowance(45) == "45 s", "a short allowance")
    check(TimeText.allowance(3900) == "1 h 05 min", "a long allowance")
}

print(failures.isEmpty ? "\nALL TIMER CHECKS PASSED" : "\n\(failures.count) TIMER CHECK(S) FAILED")
exit(failures.isEmpty ? 0 : 1)
