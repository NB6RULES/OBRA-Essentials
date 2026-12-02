import SwiftUI

// Shared look and small parts for the presentation timer. Pure black so it disappears on an
// OLED screen, one accent colour, thin strokes, nothing else.

enum TimerPalette {
    static let background = Color.black
    static let card = Color(white: 0.06)
    static let stroke = Color.white.opacity(0.09)
    static let dim = Color(white: 0.45)
    static let normal = Color.white
    static let warning = Theme.accent
    static let over = Color(red: 1.0, green: 0.26, blue: 0.22)
    static let done = Color(red: 0.24, green: 0.80, blue: 0.47)

    static func color(for severity: PresentationTimer.Severity) -> Color {
        switch severity {
        case .normal: return normal
        case .warning: return warning
        case .over: return over
        }
    }
}

/// A flat progress bar with no chrome.
struct ThinBar: View {
    var fraction: Double
    var tint: Color
    var height: CGFloat = 4

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.10))
                Capsule()
                    .fill(tint)
                    .frame(width: max(0, min(1, fraction)) * geo.size.width)
            }
        }
        .frame(height: height)
    }
}

/// A label above a clock readout, used for the whole-presentation figures.
struct TimerStat: View {
    enum Side { case leading, center, trailing }

    var title: String
    var value: String
    var tint: Color = TimerPalette.normal
    var size: CGFloat = 26
    var side: Side = .leading

    private var horizontal: HorizontalAlignment {
        switch side {
        case .leading: return .leading
        case .center: return .center
        case .trailing: return .trailing
        }
    }

    private var frameAlignment: Alignment {
        switch side {
        case .leading: return .leading
        case .center: return .center
        case .trailing: return .trailing
        }
    }

    var body: some View {
        VStack(alignment: horizontal, spacing: 2) {
            Text(title.uppercased())
                .font(.system(size: 10, weight: .bold))
                .tracking(1.3)
                .foregroundStyle(TimerPalette.dim)
            Text(value)
                .font(.system(size: size, weight: .semibold, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(tint)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        }
        .frame(maxWidth: .infinity, alignment: frameAlignment)
    }
}

/// One line of the running order on the run screen.
struct RosterRow: View {
    var number: Int
    var name: String
    var remaining: TimeInterval
    var fraction: Double
    var severity: PresentationTimer.Severity
    var isCurrent: Bool
    var isSpent: Bool
    var onTap: () -> Void

    private var tint: Color {
        if isSpent && !isCurrent { return TimerPalette.dim }
        return TimerPalette.color(for: severity)
    }

    var body: some View {
        Button(action: onTap) {
            VStack(spacing: 6) {
                HStack(spacing: 10) {
                    Text("\(number)")
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .foregroundStyle(isCurrent ? Color.black : TimerPalette.dim)
                        .frame(width: 20, height: 20)
                        .background(isCurrent ? Theme.accent : Color.white.opacity(0.08), in: Circle())
                    Text(name)
                        .font(.system(size: 15, weight: isCurrent ? .semibold : .regular))
                        .foregroundStyle(isCurrent ? Color.white : TimerPalette.dim)
                        .lineLimit(1)
                    Spacer(minLength: 6)
                    Text(TimeText.countdown(remaining))
                        .font(.system(size: 15, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(tint)
                }
                ThinBar(fraction: fraction,
                        tint: isCurrent ? tint : tint.opacity(0.55),
                        height: 2)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(isCurrent ? Color.white.opacity(0.06) : Color.clear,
                        in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(isCurrent ? Theme.accent.opacity(0.45) : Color.clear, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
    }
}

/// A round control button; the play/pause one is the big one.
struct TimerControlButton: View {
    var systemImage: String
    var size: CGFloat = 54
    var tint: Color = .white
    var filled: Bool = false
    var disabled: Bool = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: size * 0.38, weight: .semibold))
                .foregroundStyle(filled ? Color.black : tint)
                .frame(width: size, height: size)
                .background {
                    if filled {
                        Circle().fill(tint)
                    } else {
                        Circle().fill(Color.white.opacity(0.07))
                            .overlay(Circle().stroke(TimerPalette.stroke, lineWidth: 1))
                    }
                }
        }
        .buttonStyle(.plain)
        .opacity(disabled ? 0.35 : 1)
        .disabled(disabled)
    }
}

/// Minutes-and-seconds wheels, used for a single speaker's time and for setting everyone at once.
struct DurationSheet: View {
    var title: String
    var subtitle: String?
    var onSave: (TimeInterval) -> Void

    @State private var minutes: Int
    @State private var seconds: Int
    @Environment(\.dismiss) private var dismiss

    init(title: String, subtitle: String? = nil, seconds total: TimeInterval, onSave: @escaping (TimeInterval) -> Void) {
        self.title = title
        self.subtitle = subtitle
        self.onSave = onSave
        let whole = Int(max(0, total).rounded())
        _minutes = State(initialValue: min(359, whole / 60))
        _seconds = State(initialValue: whole % 60)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let subtitle {
                    Text(subtitle)
                        .font(.footnote)
                        .foregroundStyle(TimerPalette.dim)
                        .padding(.top, 8)
                }
                HStack(spacing: 0) {
                    wheel(range: 0...359, selection: $minutes, unit: "min")
                    wheel(range: 0...59, selection: $seconds, unit: "sec")
                }
                .frame(maxHeight: 190)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .background(TimerPalette.background.ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Set") {
                        onSave(TimeInterval(minutes * 60 + seconds))
                        dismiss()
                    }
                    .fontWeight(.semibold)
                }
            }
        }
        .presentationDetents([.height(330)])
        .presentationBackground(TimerPalette.background)
        .preferredColorScheme(.dark)
    }

    private func wheel(range: ClosedRange<Int>, selection: Binding<Int>, unit: String) -> some View {
        Picker(unit, selection: selection) {
            ForEach(Array(range), id: \.self) { value in
                Text("\(value) \(unit)").monospacedDigit()
            }
        }
        .pickerStyle(.wheel)
        .frame(maxWidth: .infinity)
    }
}
