import SwiftUI

/// The running order: who speaks, in what order, and for how long each.
struct PresentationTimerSetupView: View {
    @ObservedObject private var store = PresentationTimerStore.shared
    @State private var timeEdit: TimeEditTarget?
    @State private var showRun = false
    @State private var confirmReset = false

    private var plan: PresentationTimer { store.plan }

    var body: some View {
        List {
            summarySection
            rosterSection
            optionsSection
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(TimerPalette.background.ignoresSafeArea())
        .environment(\.defaultMinListRowHeight, 44)
        .navigationTitle("Presentation timer")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { EditButton() }
        }
        .safeAreaInset(edge: .bottom) { startBar }
        .sheet(item: $timeEdit) { target in
            sheet(for: target)
        }
        .fullScreenCover(isPresented: $showRun) {
            PresentationRunView()
        }
        .confirmationDialog("Clear every speaker's time and go back to the first?",
                            isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Reset times", role: .destructive) { store.reset() }
            Button("Keep going", role: .cancel) {}
        }
    }

    // MARK: - Sections

    private var summarySection: some View {
        Section {
            HStack(alignment: .top, spacing: 12) {
                TimerStat(title: "Speakers", value: "\(plan.speakers.count)", size: 24)
                TimerStat(title: "Total time", value: TimeText.countdown(plan.totalAllotted), size: 24)
                if plan.hasStarted {
                    TimerStat(title: "Used",
                              value: TimeText.elapsed(plan.totalElapsed(now: Date())),
                              tint: Theme.accent, size: 24)
                }
            }
            .padding(.vertical, 2)

            if plan.hasStarted {
                HStack(spacing: 10) {
                    Image(systemName: "pause.circle.fill").foregroundStyle(Theme.accent)
                    Text(plan.isFinished ? "Finished — reset before the next run." : "In progress at \(plan.position).")
                        .font(.footnote)
                        .foregroundStyle(TimerPalette.dim)
                    Spacer(minLength: 0)
                    Button("Reset") { confirmReset = true }
                        .font(.footnote.weight(.semibold))
                        .buttonStyle(.plain)
                        .foregroundStyle(TimerPalette.over)
                }
            }
        }
        .listRowBackground(TimerPalette.card)
    }

    private var rosterSection: some View {
        Section {
            ForEach($store.plan.speakers) { $speaker in
                speakerRow(speaker: $speaker)
            }
            .onDelete { offsets in
                for i in offsets.sorted(by: >) { store.plan.removeSpeaker(at: i) }
            }
            .onMove { from, to in
                guard let source = from.first else { return }
                store.plan.move(from: source, to: to > source ? to - 1 : to)
            }

            Button {
                guard store.plan.addSpeaker() else { return }
                store.nudge(.light)
            } label: {
                Label("Add speaker", systemImage: "plus.circle.fill")
                    .foregroundStyle(Theme.accent)
            }
            .disabled(plan.speakers.count >= PresentationTimer.maxSpeakers)
        } header: {
            Text("Running order")
        } footer: {
            Text("Tap a time to change it. Swipe a row to remove someone, or use Edit to drag them into order.")
        }
        .listRowBackground(TimerPalette.card)
    }

    private func speakerRow(speaker: Binding<Speaker>) -> some View {
        let index = plan.speakers.firstIndex { $0.id == speaker.wrappedValue.id } ?? 0
        let isCurrent = plan.hasStarted && !plan.isFinished && index == plan.index
        return HStack(spacing: 10) {
            Text("\(index + 1)")
                .font(.system(size: 11, weight: .bold, design: .rounded))
                .foregroundStyle(isCurrent ? Color.black : TimerPalette.dim)
                .frame(width: 20, height: 20)
                .background(isCurrent ? Theme.accent : Color.white.opacity(0.08), in: Circle())

            TextField("Name", text: speaker.name)
                .textInputAutocapitalization(.words)
                .submitLabel(.done)
                .font(.body)

            Button {
                timeEdit = .speaker(index)
            } label: {
                Text(TimeText.countdown(speaker.wrappedValue.allotted))
                    .font(.system(size: 15, weight: .semibold, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(Theme.accent)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Theme.accent.opacity(0.14), in: Capsule())
            }
            .buttonStyle(.plain)
        }
    }

    private var optionsSection: some View {
        Section {
            Button { timeEdit = .all } label: {
                HStack {
                    Label("Same time for everyone", systemImage: "equal.circle")
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption.weight(.bold)).foregroundStyle(.tertiary)
                }
            }
            .buttonStyle(.plain)

            Button { timeEdit = .total } label: {
                HStack {
                    Label("Split a total time evenly", systemImage: "divide.circle")
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption.weight(.bold)).foregroundStyle(.tertiary)
                }
            }
            .buttonStyle(.plain)

            Picker(selection: $store.plan.warningLead) {
                Text("10 s").tag(TimeInterval(10))
                Text("30 s").tag(TimeInterval(30))
                Text("1 min").tag(TimeInterval(60))
                Text("2 min").tag(TimeInterval(120))
            } label: {
                Label("Warn when this is left", systemImage: "exclamationmark.triangle")
            }

            Toggle(isOn: $store.plan.hapticsOn) {
                Label("Buzz on warning and time up", systemImage: "iphone.radiowaves.left.and.right")
            }
            .tint(Theme.accent)
        } header: {
            Text("Options")
        } footer: {
            Text("The clock keeps the right time while the app is in the background, and the screen stays awake while it runs.")
        }
        .listRowBackground(TimerPalette.card)
    }

    private var startBar: some View {
        VStack(spacing: 0) {
            Button {
                showRun = true
            } label: {
                Label(plan.hasStarted && !plan.isFinished ? "Back to the clock" : "Start",
                      systemImage: plan.hasStarted && !plan.isFinished ? "stopwatch.fill" : "play.fill")
            }
            .buttonStyle(FilledButtonStyle(color: Theme.accent))
            .disabled(plan.isEmpty)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
        .background(.ultraThinMaterial)
    }

    // MARK: - Time sheets

    @ViewBuilder
    private func sheet(for target: TimeEditTarget) -> some View {
        switch target {
        case .speaker(let i):
            DurationSheet(title: plan.speakers.indices.contains(i) ? plan.speakers[i].name : "Speaker",
                          subtitle: "Time for this speaker",
                          seconds: plan.speakers.indices.contains(i) ? plan.speakers[i].allotted : PresentationTimer.defaultAllotted) { value in
                store.plan.setAllotted(value, at: i)
            }
        case .all:
            DurationSheet(title: "Everyone",
                          subtitle: "Give all \(plan.speakers.count) speakers the same time",
                          seconds: plan.speakers.first?.allotted ?? PresentationTimer.defaultAllotted) { value in
                store.plan.setAllottedForAll(value)
            }
        case .total:
            DurationSheet(title: "Whole presentation",
                          subtitle: "Split evenly between \(plan.speakers.count) speakers",
                          seconds: plan.totalAllotted) { value in
                store.plan.splitEvenly(total: value)
            }
        }
    }

    enum TimeEditTarget: Identifiable, Hashable {
        case speaker(Int)
        case all
        case total

        var id: String {
            switch self {
            case .speaker(let i): return "speaker-\(i)"
            case .all: return "all"
            case .total: return "total"
            }
        }
    }
}
