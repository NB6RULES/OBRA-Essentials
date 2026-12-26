import SwiftUI
import UIKit

/// Point the camera at a resistor and get its value: colour bands for through-hole parts,
/// printed codes for SMD parts. Readings can be paused and corrected by hand, and either kind
/// can be typed in without the camera.
struct ResistorReaderView: View {
    @StateObject private var camera = ResistorCamera()
    @State private var mode: ResistorScanMode = .bands
    /// Paused with the bands open for correcting.
    @State private var editing = false
    @State private var bands: [BandColor] = [.brown, .black, .red, .gold]
    @State private var typedCode = ""
    @State private var previewSize: CGSize = .zero
    @FocusState private var codeFocused: Bool

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Picker("Part type", selection: $mode) {
                    ForEach(ResistorScanMode.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)

                cameraCard

                switch mode {
                case .bands: bandsCard
                case .smd: smdCard
                }

                tipsCard
            }
            .padding(16)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Theme.background.ignoresSafeArea())
        .navigationTitle("Resistor reader")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            camera.setMode(mode)
            camera.start()
        }
        .onDisappear { camera.stop() }
        .onChange(of: mode) { _, m in
            editing = false
            camera.setPaused(false)
            camera.setMode(m)
        }
        .sensoryFeedback(.success, trigger: camera.colourReading?.key)
        .sensoryFeedback(.success, trigger: camera.smdReadings.first?.code)
    }

    // MARK: Camera

    private var cameraCard: some View {
        ZStack {
            if camera.authorised == false {
                VStack(spacing: 10) {
                    Image(systemName: "camera.fill").font(.largeTitle).foregroundStyle(.secondary)
                    Text("Camera access is off").font(.headline)
                    Text("Allow camera access for OBRA Essentials in Settings to read resistors. You can still enter bands or codes by hand below.")
                        .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Open Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                    .buttonStyle(.borderedProminent).tint(Theme.accent)
                }
                .padding(24)
            } else {
                CameraPreview(camera: camera)
                GeometryReader { geo in
                    GuideOverlay(mode: mode, bands: editing ? [] : camera.liveBands, locked: camera.locked && !editing)
                        .contentShape(Rectangle())
                        .onTapGesture { p in camera.focus(at: p, in: geo.size) }
                }
                if editing {
                    Color.black.opacity(0.55)
                    VStack(spacing: 8) {
                        Image(systemName: "pause.circle.fill").font(.largeTitle)
                        Text("Paused while you check the bands").font(.subheadline.weight(.semibold))
                    }
                    .foregroundStyle(.white)
                }
                VStack {
                    Text(hint)
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(.black.opacity(0.5), in: Capsule())
                        .padding(.top, 10)
                    Spacer()
                    controls.padding(10)
                }
            }
        }
        .frame(maxWidth: .infinity)
        .aspectRatio(3 / 4, contentMode: .fit)
        .background(Color.black)
        .clipShape(RoundedRectangle(cornerRadius: Theme.corner, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.corner, style: .continuous).stroke(Theme.stroke, lineWidth: 1))
    }

    private var hint: String {
        if editing { return "Tap Resume to scan again" }
        switch mode {
        case .bands: return "Fill the box with the body, end to end"
        case .smd: return "Get close and turn the phone so the code reads upright"
        }
    }

    private var controls: some View {
        HStack(spacing: 8) {
            if camera.torchAvailable {
                roundButton(camera.torchOn ? "flashlight.on.fill" : "flashlight.off.fill", active: camera.torchOn) {
                    camera.toggleTorch()
                }
            }
            if camera.zoomSteps.count > 1 {
                HStack(spacing: 2) {
                    ForEach(camera.zoomSteps, id: \.self) { z in
                        Button {
                            camera.setZoom(z)
                        } label: {
                            Text(zoomLabel(z))
                                .font(.caption.weight(.bold))
                                .frame(width: 36, height: 30)
                                .foregroundStyle(camera.zoom == z ? Color.black : Color.white)
                                .background(camera.zoom == z ? Theme.accent : Color.clear, in: Capsule())
                        }
                    }
                }
                .padding(3)
                .background(.black.opacity(0.5), in: Capsule())
            }
            Spacer()
            if mode == .bands {
                Button {
                    editing ? resume() : startEditing()
                } label: {
                    Label(editing ? "Resume" : "Pause & edit", systemImage: editing ? "play.fill" : "pause.fill")
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 12).padding(.vertical, 8)
                        .foregroundStyle(.white)
                        .background(.black.opacity(0.5), in: Capsule())
                }
            }
        }
    }

    private func zoomLabel(_ z: CGFloat) -> String {
        z == z.rounded() ? "\(Int(z))×" : String(format: "%.1f×", z)
    }

    private func roundButton(_ icon: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.body.weight(.semibold))
                .frame(width: 38, height: 38)
                .foregroundStyle(active ? Color.black : Color.white)
                .background(active ? Theme.accent : Color.black.opacity(0.5), in: Circle())
        }
    }

    private func startEditing() {
        if let r = camera.colourReading { bands = r.bands }
        editing = true
        camera.setPaused(true)
    }

    private func resume() {
        editing = false
        camera.setPaused(false)
    }

    // MARK: Colour bands

    private var bandsCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            SectionTitle(text: editing ? "Bands (edit to correct)" : "Reading", systemImage: "barcode")
            if editing {
                ValueBlock(value: ColorCode.decode(bands), invalidText: "Those bands don't make a valid value. Check the first band isn't gold, silver or black.")
                ResistorGraphic(bands: bands)
                bandEditor
            } else if let r = camera.colourReading {
                ValueBlock(value: r.value, invalidText: "")
                ResistorGraphic(bands: r.bands)
                Text(r.bands.map(\.name).joined(separator: " · "))
                    .font(.subheadline).foregroundStyle(.secondary)
                if let alt = camera.colourAlternate {
                    Text("Read the other way round it would be \(alt.value.formatted) (\(alt.bands.map(\.name).joined(separator: ", "))).")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Button {
                    startEditing()
                } label: {
                    Label("Wrong colour? Pause and fix it", systemImage: "pencil")
                        .font(.subheadline.weight(.semibold))
                }
                .tint(Theme.accent)
            } else {
                HStack(spacing: 10) {
                    ProgressView()
                    Text(camera.authorised == false ? "No camera" : "Looking for bands…")
                        .foregroundStyle(.secondary)
                }
                Button {
                    startEditing()
                } label: {
                    Label("Enter the bands by hand", systemImage: "hand.tap")
                        .font(.subheadline.weight(.semibold))
                }
                .tint(Theme.accent)
            }
        }
        .card()
    }

    private var bandEditor: some View {
        let roles = BandRole.roles(forCount: bands.count)
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Number of bands").font(.subheadline)
                Spacer()
                Picker("Number of bands", selection: Binding(get: { bands.count }, set: { setBandCount($0) })) {
                    ForEach(3...6, id: \.self) { Text("\($0)").tag($0) }
                }
                .pickerStyle(.segmented)
                .frame(width: 180)
            }
            ForEach(Array(roles.enumerated()), id: \.offset) { i, role in
                HStack {
                    Text("\(i + 1). \(role.label)")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Menu {
                        ForEach(BandColor.allCases.filter { role.allows($0) }) { c in
                            Button {
                                if i < bands.count { bands[i] = c }
                            } label: {
                                if i < bands.count, bands[i] == c {
                                    Label(c.name, systemImage: "checkmark")
                                } else {
                                    Text(c.name)
                                }
                            }
                        }
                    } label: {
                        if i < bands.count { BandChip(color: bands[i]) }
                    }
                }
            }
        }
    }

    /// Changes the band count, keeping the digits, multiplier and tolerance already chosen.
    private func setBandCount(_ n: Int) {
        guard n != bands.count, (3...6).contains(n) else { return }
        let old = BandRole.roles(forCount: bands.count)
        var digits: [BandColor] = [], mult: BandColor = .red, tol: BandColor = .gold, tc: BandColor = .brown
        for (b, r) in zip(bands, old) {
            switch r {
            case .digit: digits.append(b)
            case .multiplier: mult = b
            case .tolerance: tol = b
            case .tempco: tc = b
            }
        }
        let wantDigits = n >= 5 ? 3 : 2
        while digits.count < wantDigits { digits.append(.black) }
        digits = Array(digits.prefix(wantDigits))
        var out = digits + [mult]
        if n >= 4 { out.append(n >= 5 && tol == .gold ? .brown : tol) }
        if n == 6 { out.append(tc) }
        bands = out
    }

    // MARK: SMD

    private var smdCard: some View {
        let typed = SMDCode.decode(typedCode)
        let readings = typedCode.trimmingCharacters(in: .whitespaces).isEmpty ? camera.smdReadings : typed
        return VStack(alignment: .leading, spacing: 14) {
            SectionTitle(text: "Reading", systemImage: "textformat.123")
            if let first = readings.first {
                ValueBlock(value: first.value, invalidText: "")
                HStack(spacing: 8) {
                    Text(first.code)
                        .font(.system(.body, design: .monospaced).weight(.bold))
                        .padding(.horizontal, 10).padding(.vertical, 4)
                        .background(Color.black, in: RoundedRectangle(cornerRadius: 6))
                        .foregroundStyle(.white)
                    Text(first.kindLabel).font(.subheadline).foregroundStyle(.secondary)
                }
                ForEach(Array(readings.dropFirst().enumerated()), id: \.offset) { _, alt in
                    Text("Could also be \(alt.value.formatted) (\(alt.kindLabel)).")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            } else if !typedCode.trimmingCharacters(in: .whitespaces).isEmpty {
                Text("“\(typedCode)” isn't a resistor code I know. Try forms like 103, 1002, 4R7 or 01C.")
                    .font(.subheadline).foregroundStyle(.secondary)
            } else {
                HStack(spacing: 10) {
                    ProgressView()
                    Text(camera.authorised == false ? "No camera" : "Looking for a code…").foregroundStyle(.secondary)
                }
            }
            HStack {
                Image(systemName: "keyboard").foregroundStyle(.secondary)
                TextField("Or type the code (103, 4R7, 01C…)", text: $typedCode)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .focused($codeFocused)
                    .submitLabel(.done)
                if !typedCode.isEmpty {
                    Button { typedCode = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                }
            }
            .padding(10)
            .background(Theme.surfaceHigh, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .card()
    }

    // MARK: Tips

    private var tipsCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionTitle(text: "Tips", systemImage: "lightbulb.fill")
            Group {
                switch mode {
                case .bands:
                    tip("Even light, no glare. If the colours look dull, turn on the torch.")
                    tip("Line the body up so it fills the box end to end; the leads and caps can sit outside it.")
                    tip("Brown, red and orange can look alike on camera. If the value matters, pause and check the bands, or measure it.")
                case .smd:
                    tip("Get close: newer iPhones switch to macro on their own. Try 2× or 3× if the code is tiny.")
                    tip("Turn the phone so the code reads upright. 3 digits are ±5%, 4 digits and EIA-96 codes (two digits and a letter) are ±1%.")
                    tip("A part marked 0 or 000 is a zero-ohm link.")
                }
            }
        }
        .card()
    }

    private func tip(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Circle().fill(Theme.accent).frame(width: 5, height: 5).padding(.top, 7)
            Text(text).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
    }
}

// MARK: - Pieces

/// The big value, its tolerance and whether it's a standard value.
private struct ValueBlock: View {
    let value: ResistorValue?
    let invalidText: String

    var body: some View {
        if let v = value {
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Text(v.formatted)
                        .font(.system(size: 42, weight: .bold, design: .rounded))
                        .foregroundStyle(Theme.accentGradient)
                        .textSelection(.enabled)
                    if let t = v.toleranceText {
                        Text(t).font(.title3.weight(.semibold)).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button {
                        UIPasteboard.general.string = v.formatted
                    } label: {
                        Image(systemName: "doc.on.doc")
                    }
                    .tint(Theme.accent)
                    .accessibilityLabel("Copy value")
                }
                HStack(spacing: 8) {
                    if let s = v.standardSeries {
                        tag(s == "Link" ? "Zero-ohm link" : "\(s) standard value", color: .green)
                    } else {
                        tag("Not a standard value, check the reading", color: .orange)
                    }
                    if let tc = v.tempco { tag("\(tc) ppm/K", color: .blue) }
                }
                if let range = v.rangeText {
                    Text("Should measure \(range)").font(.footnote).foregroundStyle(.secondary)
                }
            }
        } else {
            Text(invalidText).font(.subheadline).foregroundStyle(.orange)
        }
    }

    private func tag(_ text: String, color: Color) -> some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 8).padding(.vertical, 4)
            .foregroundStyle(color)
            .background(color.opacity(0.15), in: Capsule())
    }
}

/// A drawn resistor with its bands, the tolerance band set apart like on the real part.
struct ResistorGraphic: View {
    let bands: [BandColor]

    var body: some View {
        ZStack {
            Rectangle()
                .fill(Color(white: 0.7))
                .frame(height: 3)
            HStack(spacing: 7) {
                ForEach(Array(bands.enumerated()), id: \.offset) { i, b in
                    if bands.count >= 4, i == toleranceIndex { Spacer().frame(width: 12) }
                    RoundedRectangle(cornerRadius: 2)
                        .fill(b.display.color)
                        .frame(width: 11)
                        .overlay(RoundedRectangle(cornerRadius: 2).stroke(.black.opacity(0.25), lineWidth: 0.5))
                }
            }
            .padding(.vertical, 2)
            .padding(.horizontal, 22)
            .frame(height: 40)
            .background(Color(red: 0.85, green: 0.76, blue: 0.58), in: Capsule())
            .padding(.horizontal, 30)
        }
        .frame(maxWidth: .infinity)
        .frame(height: 48)
        .accessibilityLabel(bands.map(\.name).joined(separator: ", "))
    }

    private var toleranceIndex: Int { bands.count == 6 ? 4 : bands.count - 1 }
}

private struct BandChip: View {
    let color: BandColor

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(color.display.color)
                .frame(width: 18, height: 18)
                .overlay(Circle().stroke(.white.opacity(0.3), lineWidth: 1))
            Text(color.name).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
            Image(systemName: "chevron.up.chevron.down").font(.caption2).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 10).padding(.vertical, 6)
        .background(Theme.surfaceHigh, in: Capsule())
    }
}

/// Dims everything outside the guide box and marks the bands found in the latest frame.
private struct GuideOverlay: View {
    let mode: ResistorScanMode
    let bands: [FoundBand]
    let locked: Bool

    var body: some View {
        GeometryReader { geo in
            let r = ResistorGuide.rect(for: mode, in: geo.size)
            ZStack(alignment: .topLeading) {
                Path { p in
                    p.addRect(CGRect(origin: .zero, size: geo.size))
                    p.addRoundedRect(in: r, cornerSize: CGSize(width: 14, height: 14))
                }
                .fill(Color.black.opacity(0.45), style: FillStyle(eoFill: true))

                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(locked ? Color.green : Color.white, lineWidth: 2.5)
                    .frame(width: r.width, height: r.height)
                    .offset(x: r.minX, y: r.minY)

                if mode == .bands {
                    // Centre line the strip is read along.
                    Rectangle()
                        .fill(Color.white.opacity(0.35))
                        .frame(width: r.width * 0.92, height: 1)
                        .offset(x: r.minX + r.width * 0.04, y: r.midY)
                    ForEach(Array(bands.enumerated()), id: \.offset) { _, b in
                        let x = r.minX + r.width * b.center
                        Capsule()
                            .fill(BandClassifier.classify(b.color).display.color)
                            .overlay(Capsule().stroke(.white, lineWidth: 1.5))
                            .frame(width: 10, height: 22)
                            .offset(x: x - 5, y: r.maxY + 8)
                    }
                }
            }
            .allowsHitTesting(false)
        }
    }
}

extension RGB {
    var color: Color { Color(red: r, green: g, blue: b) }
}
