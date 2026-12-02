import Foundation
import SwiftUI
import UIKit

/// Holds the running order between launches, nudges the phone when a slot runs out, and keeps the
/// screen awake while the clock is going.
@MainActor
final class PresentationTimerStore: ObservableObject {
    static let shared = PresentationTimerStore()

    @Published var plan: PresentationTimer {
        didSet {
            save()
            syncRunState()
        }
    }

    /// Set while the phone is being held in one fixed orientation on the run screen.
    @Published var rotationLocked = false

    private let key = "presentationTimer.plan.v1"
    private var ticker: Timer?
    /// Speakers already nudged, so the haptic fires once per threshold rather than every tick.
    private var warned: Set<UUID> = []
    private var overran: Set<UUID> = []
    private var onRunScreen = false

    private init() {
        let data = UserDefaults.standard.data(forKey: key)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        if let data, let saved = try? decoder.decode(PresentationTimer.self, from: data) {
            plan = saved
        } else {
            plan = PresentationTimer()
        }
    }

    // MARK: - Persistence

    private func save() {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        guard let data = try? encoder.encode(plan) else { return }
        UserDefaults.standard.set(data, forKey: key)
    }

    // MARK: - Screen lifetime

    /// Called by the run screen so the ticker and the idle timer only run while it is open.
    func enterRunScreen() {
        onRunScreen = true
        seedNudges()
        syncRunState()
    }

    func leaveRunScreen() {
        onRunScreen = false
        rotationLocked = false
        syncRunState()
    }

    private func syncRunState() {
        let shouldTick = onRunScreen && plan.isRunning
        UIApplication.shared.isIdleTimerDisabled = shouldTick
        if shouldTick {
            guard ticker == nil else { return }
            // Quarter-second checks are enough to catch a slot running out; the readouts are drawn
            // from a timeline in the view rather than from this.
            let t = Timer(timeInterval: 0.25, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.checkThresholds() }
            }
            RunLoop.main.add(t, forMode: .common)
            ticker = t
        } else {
            ticker?.invalidate()
            ticker = nil
        }
    }

    // MARK: - Nudges

    /// Marks thresholds already passed as nudged, so reopening the screen mid-slot stays quiet.
    private func seedNudges() {
        let now = Date()
        warned.removeAll()
        overran.removeAll()
        for i in plan.speakers.indices {
            let id = plan.speakers[i].id
            switch plan.severity(at: i, now: now) {
            case .over: warned.insert(id); overran.insert(id)
            case .warning: warned.insert(id)
            case .normal: break
            }
        }
    }

    private func checkThresholds() {
        guard plan.isRunning, let speaker = plan.current else { return }
        let now = Date()
        switch plan.severity(at: plan.index, now: now) {
        case .warning:
            if warned.insert(speaker.id).inserted { nudge(.warning) }
        case .over:
            warned.insert(speaker.id)
            if overran.insert(speaker.id).inserted { nudge(.timeUp) }
        case .normal:
            break
        }
    }

    enum Nudge { case warning, timeUp, handover, light }

    func nudge(_ kind: Nudge) {
        guard plan.hapticsOn else { return }
        switch kind {
        case .warning:
            UIImpactFeedbackGenerator(style: .rigid).impactOccurred()
        case .timeUp:
            UINotificationFeedbackGenerator().notificationOccurred(.error)
            // A second buzz a beat later, so it is felt in a pocket or on a lectern.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                UINotificationFeedbackGenerator().notificationOccurred(.error)
            }
        case .handover:
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        case .light:
            UISelectionFeedbackGenerator().selectionChanged()
        }
    }

    // MARK: - Controls
    //
    // The views go through these so a handover clears the nudges for the slot being entered.

    func toggle() {
        plan.toggle(Date())
        nudge(.handover)
    }

    func next() {
        plan.next(Date())
        clearNudgesForCurrent()
        nudge(plan.isFinished ? .timeUp : .handover)
    }

    func previous() {
        plan.previous(Date())
        clearNudgesForCurrent()
        nudge(.handover)
    }

    func select(_ index: Int) {
        plan.select(index, now: Date())
        clearNudgesForCurrent()
        nudge(.light)
    }

    func reset() {
        plan.reset()
        warned.removeAll()
        overran.removeAll()
        nudge(.light)
    }

    private func clearNudgesForCurrent() {
        guard let speaker = plan.current else { return }
        // Only re-arm if they are genuinely still inside their slot.
        if plan.severity(at: plan.index, now: Date()) == .normal {
            warned.remove(speaker.id)
            overran.remove(speaker.id)
        }
    }
}
