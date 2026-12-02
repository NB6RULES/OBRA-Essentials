import SwiftUI

/// The clock itself. Black screen, one big countdown for whoever is speaking, the whole-run
/// figures underneath, and the running order down the side. Reads the same way held upright or
/// turned on its side.
struct PresentationRunView: View {
    @ObservedObject private var store = PresentationTimerStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var confirmReset = false

    private var plan: PresentationTimer { store.plan }

    var body: some View {
        GeometryReader { geo in
            let landscape = geo.size.width > geo.size.height
            // Ten redraws a second while the clock is going, and none at all once it stops:
            // every reading is worked out from the dates, so a frozen `now` is still right.
            TimelineView(.animation(minimumInterval: 0.1, paused: !plan.isRunning)) { context in
                content(now: context.date, size: geo.size, landscape: landscape)
            }
        }
        .background(TimerPalette.background.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .allowsRotation()
        .onAppear { store.enterRunScreen() }
        .onDisappear { store.leaveRunScreen() }
        .confirmationDialog("Clear every speaker's time and go back to the first?",
                            isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Reset times", role: .destructive) { store.reset() }
            Button("Keep going", role: .cancel) {}
        }
    }

    // MARK: - Layout

    @ViewBuilder
    private func content(now: Date, size: CGSize, landscape: Bool) -> some View {
        VStack(spacing: landscape ? 6 : 10) {
            header()
            if landscape {
                landscapeBody(now: now, size: size)
            } else {
                portraitBody(now: now, size: size)
            }
        }
        .padding(.horizontal, landscape ? 22 : 18)
        .padding(.top, landscape ? 6 : 10)
        .padding(.bottom, landscape ? 10 : 14)
        .animation(.easeOut(duration: 0.18), value: plan.index)
    }

    @ViewBuilder
    private func portraitBody(now: Date, size: CGSize) -> some View {
        Spacer(minLength: 4)
        currentBlock(now: now, fontSize: min(size.width * 0.30, 152))
        Spacer(minLength: 4)
        totals(now: now)
        roster(now: now, maxHeight: size.height * 0.30)
        controls(size: 64)
            .padding(.top, 4)
    }

    @ViewBuilder
    private func landscapeBody(now: Date, size: CGSize) -> some View {
        HStack(alignment: .center, spacing: 22) {
            VStack(spacing: 14) {
                Spacer(minLength: 0)
                currentBlock(now: now, fontSize: min(size.height * 0.36, 190))
                Spacer(minLength: 0)
                controls(size: 56)
            }
            .frame(maxWidth: .infinity)

            VStack(spacing: 12) {
                totals(now: now)
                roster(now: now, maxHeight: size.height * 0.62)
                Spacer(minLength: 0)
            }
            .frame(width: min(max(size.width * 0.36, 230), 330))
        }
    }

    // MARK: - Pieces

    private func header() -> some View {
        HStack(spacing: 14) {
            Button {
                dismiss()
            } label: {
                Image(systemName: "chevron.down")
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(TimerPalette.dim)
                    .frame(width: 34, height: 34)
                    .background(Color.white.opacity(0.06), in: Circle())
            }
            .buttonStyle(.plain)

            Text(plan.isFinished ? "Finished" : plan.position.uppercased())
                .font(.system(size: 11, weight: .bold))
                .tracking(1.4)
                .foregroundStyle(TimerPalette.dim)

            Spacer(minLength: 0)

            Button {
                store.rotationLocked.toggle()
                if store.rotationLocked {
                    OrientationGate.shared.lockToCurrent()
                } else {
                    OrientationGate.shared.allow(.allButUpsideDown)
                }
                store.nudge(.light)
            } label: {
                Image(systemName: store.rotationLocked ? "lock.rotation" : "rotate.left")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(store.rotationLocked ? Theme.accent : TimerPalette.dim)
                    .frame(width: 34, height: 34)
                    .background(Color.white.opacity(0.06), in: Circle())
            }
            .buttonStyle(.plain)

            Button {
                confirmReset = true
            } label: {
                Image(systemName: "arrow.counterclockwise")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(TimerPalette.dim)
                    .frame(width: 34, height: 34)
                    .background(Color.white.opacity(0.06), in: Circle())
            }
            .buttonStyle(.plain)
            .disabled(!plan.hasStarted)
            .opacity(plan.hasStarted ? 1 : 0.4)
        }
    }

    /// Whoever is speaking: their name, the time they have left, and how far through they are.
    private func currentBlock(now: Date, fontSize: CGFloat) -> some View {
        let index = plan.index
        let remaining = plan.remaining(at: index, now: now)
        let severity = plan.severity(at: index, now: now)
        let finished = plan.isFinished
        let tint = finished ? TimerPalette.done : TimerPalette.color(for: severity)
        let name = plan.current?.name ?? "No speakers"
        let allotted = plan.current?.allotted ?? 0
        let used = plan.elapsed(at: index, now: now)

        return VStack(spacing: 10) {
            Text(finished ? "Whole presentation" : name)
                .font(.system(size: 19, weight: .medium))
                .foregroundStyle(finished ? TimerPalette.dim : Color.white)
                .lineLimit(1)
                .minimumScaleFactor(0.7)

            Text(finished ? TimeText.elapsed(plan.totalElapsed(now: now)) : TimeText.countdown(remaining))
                .font(.system(size: fontSize, weight: .medium, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(tint)
                .lineLimit(1)
                .minimumScaleFactor(0.4)

            if finished {
                Text("Planned \(TimeText.countdown(plan.totalAllotted))")
                    .font(.system(size: 13))
                    .foregroundStyle(TimerPalette.dim)
            } else {
                VStack(spacing: 6) {
                    ThinBar(fraction: plan.progress(at: index, now: now), tint: tint, height: 5)
                    HStack(spacing: 6) {
                        Text("\(TimeText.elapsed(used)) used")
                        Text("of \(TimeText.countdown(allotted))")
                            .foregroundStyle(TimerPalette.dim)
                        if severity == .over {
                            Text("OVER")
                                .font(.system(size: 10, weight: .bold))
                                .tracking(1.2)
                                .foregroundStyle(Color.black)
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(TimerPalette.over, in: Capsule())
                        }
                    }
                    .font(.system(size: 13, weight: .medium, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(Color.white.opacity(0.75))
                }
                .frame(maxWidth: 420)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { if !plan.isEmpty && !finished { store.toggle() } }
    }

    /// The whole-presentation figures: time on the clock so far, and time left in the plan.
    private func totals(now: Date) -> some View {
        let elapsed = plan.totalElapsed(now: now)
        let left = plan.totalRemaining(now: now)
        return VStack(spacing: 8) {
            HStack(alignment: .top, spacing: 10) {
                TimerStat(title: "Total elapsed", value: TimeText.elapsed(elapsed), size: 24)
                TimerStat(title: "Total left",
                          value: TimeText.countdown(left),
                          tint: left < 0 ? TimerPalette.over : TimerPalette.normal,
                          size: 24,
                          side: .trailing)
            }
            ThinBar(fraction: plan.totalProgress(now: now),
                    tint: left < 0 ? TimerPalette.over : Theme.accent,
                    height: 3)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(TimerPalette.card, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(TimerPalette.stroke, lineWidth: 1))
    }

    /// Everyone on the order with the time each has left; tap to hand over out of sequence.
    private func roster(now: Date, maxHeight: CGFloat) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                VStack(spacing: 4) {
                    ForEach(Array(plan.speakers.enumerated()), id: \.element.id) { pair in
                        RosterRow(number: pair.offset + 1,
                                  name: pair.element.name,
                                  remaining: plan.remaining(at: pair.offset, now: now),
                                  fraction: plan.progress(at: pair.offset, now: now),
                                  severity: plan.severity(at: pair.offset, now: now),
                                  isCurrent: pair.offset == plan.index && !plan.isFinished,
                                  isSpent: pair.offset < plan.index || plan.isFinished) {
                            store.select(pair.offset)
                        }
                        .id(pair.element.id)
                    }
                }
                .padding(.vertical, 2)
            }
            .frame(maxHeight: max(120, maxHeight))
            .onChange(of: plan.index) { _, _ in
                guard let id = plan.current?.id else { return }
                withAnimation(.easeOut(duration: 0.25)) { proxy.scrollTo(id, anchor: .center) }
            }
        }
    }

    private func controls(size: CGFloat) -> some View {
        HStack(spacing: 18) {
            TimerControlButton(systemImage: "backward.end.fill",
                               size: size * 0.75,
                               disabled: plan.isEmpty || (plan.index == 0 && !plan.isFinished)) {
                store.previous()
            }

            TimerControlButton(systemImage: plan.isRunning ? "pause.fill" : "play.fill",
                               size: size,
                               tint: plan.isFinished ? TimerPalette.done : Theme.accent,
                               filled: true,
                               disabled: plan.isEmpty || plan.isFinished) {
                store.toggle()
            }

            TimerControlButton(systemImage: "forward.end.fill",
                               size: size * 0.75,
                               disabled: plan.isEmpty || plan.isFinished) {
                store.next()
            }
        }
    }
}
