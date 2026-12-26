import AVFoundation
import SwiftUI
import UIKit
import Vision

enum ResistorScanMode: String, CaseIterable, Identifiable {
    case bands, smd

    var id: String { rawValue }

    var title: String {
        switch self {
        case .bands: return "Colour bands"
        case .smd: return "SMD code"
        }
    }
}

/// The box the part has to sit in. Shared by the overlay that draws it and the camera code
/// that reads inside it, so both always agree.
enum ResistorGuide {
    static func rect(for mode: ResistorScanMode, in size: CGSize) -> CGRect {
        switch mode {
        case .bands:
            let w = size.width * 0.82
            let h = min(w / 3.4, size.height * 0.4)
            return CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h)
        case .smd:
            let w = min(size.width * 0.62, size.height * 0.5)
            let h = w * 0.62
            return CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h)
        }
    }
}

/// Runs the back camera for the resistor reader. Frames are read on a background queue:
/// colour bands by sampling a strip along the middle of the guide box, SMD codes with Vision
/// text recognition inside it. Readings are only published once they've held steady for a
/// few frames.
final class ResistorCamera: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    /// nil until the camera permission is known.
    @Published private(set) var authorised: Bool?
    @Published private(set) var colourReading: ColourReading?
    @Published private(set) var colourAlternate: ColourReading?
    /// Bands seen in the latest frame, for the markers on the preview.
    @Published private(set) var liveBands: [FoundBand] = []
    @Published private(set) var smdReadings: [SMDReading] = []
    /// True while the latest frames agree with the reading on show.
    @Published private(set) var locked = false
    @Published private(set) var torchOn = false
    @Published private(set) var torchAvailable = false
    @Published private(set) var zoomSteps: [CGFloat] = [1]
    @Published private(set) var zoom: CGFloat = 1

    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "com.nb6rules.obraessentials.resistor-camera")
    private var device: AVCaptureDevice?
    /// Zoom factor that gives the ordinary 1× lens on a virtual (multi-lens) camera.
    private var baseZoom: CGFloat = 1
    private var configured = false

    // Read on the camera queue, written from the main thread.
    private let lock = NSLock()
    private var sharedMode: ResistorScanMode = .bands
    private var sharedViewSize: CGSize = .zero
    private var sharedPaused = false

    // Camera-queue only.
    private var colourVote = ReadingVote<String>(window: 16, needed: 7)
    private var colourSeen: [String: (ColourReading, ColourReading?)] = [:]
    private var smdVote = ReadingVote<String>(window: 8, needed: 3)
    private var smdSeen: [String: [SMDReading]] = [:]
    private var lastOCR = Date.distantPast
    private var lastMode: ResistorScanMode = .bands

    // MARK: Control (main thread)

    func setMode(_ mode: ResistorScanMode) {
        lock.lock(); sharedMode = mode; lock.unlock()
        clearReadings()
    }

    func setViewSize(_ size: CGSize) {
        lock.lock(); sharedViewSize = size; lock.unlock()
    }

    func setPaused(_ paused: Bool) {
        lock.lock(); sharedPaused = paused; lock.unlock()
    }

    func clearReadings() {
        colourReading = nil
        colourAlternate = nil
        smdReadings = []
        liveBands = []
        locked = false
    }

    func start() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            authorised = true
            run()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] ok in
                DispatchQueue.main.async {
                    self?.authorised = ok
                    if ok { self?.run() }
                }
            }
        default:
            authorised = false
        }
    }

    func stop() {
        torchOn = false
        queue.async { [weak self] in
            guard let self else { return }
            self.setTorch(false)
            if self.session.isRunning { self.session.stopRunning() }
        }
    }

    func toggleTorch() {
        let on = !torchOn
        torchOn = on
        queue.async { [weak self] in self?.setTorch(on) }
    }

    func setZoom(_ z: CGFloat) {
        zoom = z
        queue.async { [weak self] in
            guard let self, let d = self.device else { return }
            do {
                try d.lockForConfiguration()
                d.videoZoomFactor = min(d.maxAvailableVideoZoomFactor, max(d.minAvailableVideoZoomFactor, self.baseZoom * z))
                d.unlockForConfiguration()
            } catch {}
        }
    }

    /// Focuses and exposes on a point given as a fraction of the preview (0...1, top-left origin).
    func focus(at viewPoint: CGPoint, in size: CGSize) {
        queue.async { [weak self] in
            guard let d = self?.device, size.width > 0, size.height > 0 else { return }
            // With the picture turned upright, the sensor's x runs down the screen and its y
            // runs right to left.
            let p = CGPoint(x: viewPoint.y / size.height, y: 1 - viewPoint.x / size.width)
            do {
                try d.lockForConfiguration()
                if d.isFocusPointOfInterestSupported { d.focusPointOfInterest = p }
                if d.isFocusModeSupported(.continuousAutoFocus) { d.focusMode = .continuousAutoFocus }
                if d.isExposurePointOfInterestSupported { d.exposurePointOfInterest = p }
                if d.isExposureModeSupported(.continuousAutoExposure) { d.exposureMode = .continuousAutoExposure }
                d.unlockForConfiguration()
            } catch {}
        }
    }

    // MARK: Session

    private func run() {
        queue.async { [weak self] in
            guard let self else { return }
            if !self.configured { self.configure() }
            if self.configured, !self.session.isRunning { self.session.startRunning() }
        }
    }

    private func configure() {
        let types: [AVCaptureDevice.DeviceType] = [.builtInTripleCamera, .builtInDualWideCamera, .builtInDualCamera, .builtInWideAngleCamera]
        let found = AVCaptureDevice.DiscoverySession(deviceTypes: types, mediaType: .video, position: .back).devices
        // Prefer a multi-lens camera with an ultra-wide: it switches to macro on its own when
        // the phone gets close, which is what small parts need.
        let dev = types.lazy.compactMap { t in found.first { $0.deviceType == t } }.first
        guard let dev, let input = try? AVCaptureDeviceInput(device: dev) else { return }

        session.beginConfiguration()
        session.sessionPreset = session.canSetSessionPreset(.hd1920x1080) ? .hd1920x1080 : .high
        guard session.canAddInput(input) else { session.commitConfiguration(); return }
        session.addInput(input)

        let output = AVCaptureVideoDataOutput()
        output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: queue)
        guard session.canAddOutput(output) else { session.commitConfiguration(); return }
        session.addOutput(output)
        // Deliver frames upright for a phone held in portrait, matching the preview.
        if let c = output.connection(with: .video), c.isVideoRotationAngleSupported(90) {
            c.videoRotationAngle = 90
        }
        session.commitConfiguration()

        var base: CGFloat = 1
        if dev.constituentDevices.first?.deviceType == .builtInUltraWideCamera,
           let first = dev.virtualDeviceSwitchOverVideoZoomFactors.first {
            base = CGFloat(truncating: first)
        }
        do {
            try dev.lockForConfiguration()
            dev.videoZoomFactor = min(dev.maxAvailableVideoZoomFactor, base)
            if dev.isFocusModeSupported(.continuousAutoFocus) { dev.focusMode = .continuousAutoFocus }
            if dev.isAutoFocusRangeRestrictionSupported { dev.autoFocusRangeRestriction = .near }
            if dev.isSmoothAutoFocusSupported { dev.isSmoothAutoFocusEnabled = false }
            dev.unlockForConfiguration()
        } catch {}

        let maxZoom = min(dev.maxAvailableVideoZoomFactor, base * 10)
        let steps = ([1, 2, 3, 5] as [CGFloat]).filter { base * $0 <= maxZoom + 0.01 }
        let torch = dev.hasTorch && dev.isTorchAvailable

        device = dev
        baseZoom = base
        configured = true
        DispatchQueue.main.async {
            self.zoomSteps = steps
            self.zoom = 1
            self.torchAvailable = torch
        }
    }

    private func setTorch(_ on: Bool) {
        guard let d = device, d.hasTorch else { return }
        do {
            try d.lockForConfiguration()
            if on, d.isTorchModeSupported(.on) {
                try d.setTorchModeOn(level: 0.6)
            } else if d.isTorchModeSupported(.off) {
                d.torchMode = .off
            }
            d.unlockForConfiguration()
        } catch {}
    }

    // MARK: Frames (camera queue)

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let pb = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        lock.lock()
        let mode = sharedMode, viewSize = sharedViewSize, paused = sharedPaused
        lock.unlock()
        guard !paused, viewSize.width > 1, viewSize.height > 1 else { return }

        if mode != lastMode {
            lastMode = mode
            colourVote.reset(); colourSeen.removeAll()
            smdVote.reset(); smdSeen.removeAll()
        }

        let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb)
        let guide = ResistorGuide.rect(for: mode, in: viewSize)
        let r = Self.bufferRect(for: guide, viewSize: viewSize, buffer: CGSize(width: w, height: h))
            .intersection(CGRect(x: 0, y: 0, width: w, height: h))
        guard r.width > 20, r.height > 8 else { return }

        switch mode {
        case .bands: readBands(pb, in: r)
        case .smd: readCode(pb, in: r, width: w, height: h)
        }
    }

    /// Maps a rectangle on the preview to pixels in the frame. The preview fills its view
    /// (aspect fill), so the frame is scaled up and its overflow cropped evenly on both sides.
    static func bufferRect(for viewRect: CGRect, viewSize: CGSize, buffer: CGSize) -> CGRect {
        let s = max(viewSize.width / buffer.width, viewSize.height / buffer.height)
        let ox = (viewSize.width - buffer.width * s) / 2
        let oy = (viewSize.height - buffer.height * s) / 2
        return CGRect(x: (viewRect.minX - ox) / s, y: (viewRect.minY - oy) / s,
                      width: viewRect.width / s, height: viewRect.height / s)
    }

    private func readBands(_ pb: CVPixelBuffer, in r: CGRect) {
        guard let profile = Self.sampleStrip(pb, in: r) else { return }
        let found = BandFinder.find(profile: profile)
        let readings = BandFinder.interpret(found)
        let key = readings.first?.key
        if let first = readings.first, let key {
            colourSeen[key] = (first, readings.dropFirst().first)
        }
        let stable = colourVote.add(key)
        let pair = stable.flatMap { colourSeen[$0] }
        let isLocked = stable != nil && stable == key
        DispatchQueue.main.async {
            self.liveBands = found
            self.locked = isLocked
            if let pair {
                if self.colourReading?.key != pair.0.key { self.colourReading = pair.0 }
                self.colourAlternate = pair.1
            }
        }
    }

    /// Colours along the middle of the guide box, left to right. Each sample is the per-channel
    /// median over several rows, which drops the shiny highlight running along the body.
    static func sampleStrip(_ pb: CVPixelBuffer, in r: CGRect, bins: Int = 180) -> [RGB]? {
        CVPixelBufferLockBaseAddress(pb, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pb, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(pb) else { return nil }
        let bpr = CVPixelBufferGetBytesPerRow(pb)
        let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb)
        let px = base.assumingMemoryBound(to: UInt8.self)

        let x0 = max(0, Int(r.minX)), x1 = min(w, Int(r.maxX))
        guard x1 - x0 >= bins / 2 else { return nil }
        let rowCount = 9
        let span = r.height * 0.36
        let rows = (0..<rowCount).map { i -> Int in
            let y = r.midY - span / 2 + span * CGFloat(i) / CGFloat(rowCount - 1)
            return min(h - 1, max(0, Int(y)))
        }

        var out: [RGB] = []
        out.reserveCapacity(bins)
        var rs = [Double](repeating: 0, count: rowCount)
        var gs = rs, bs = rs
        for bin in 0..<bins {
            let a = x0 + (x1 - x0) * bin / bins
            let b = max(a + 1, x0 + (x1 - x0) * (bin + 1) / bins)
            for (ri, y) in rows.enumerated() {
                var sr = 0, sg = 0, sb = 0
                let row = px + y * bpr
                for x in a..<b {
                    let p = row + x * 4   // BGRA
                    sb += Int(p[0]); sg += Int(p[1]); sr += Int(p[2])
                }
                let n = Double(b - a) * 255
                rs[ri] = Double(sr) / n; gs[ri] = Double(sg) / n; bs[ri] = Double(sb) / n
            }
            out.append(RGB(median(rs), median(gs), median(bs)))
        }
        return out
    }

    private static func median(_ v: [Double]) -> Double {
        let s = v.sorted()
        return s[s.count / 2]
    }

    private func readCode(_ pb: CVPixelBuffer, in r: CGRect, width w: Int, height h: Int) {
        let now = Date()
        guard now.timeIntervalSince(lastOCR) > 0.18 else { return }
        lastOCR = now

        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = false
        request.recognitionLanguages = ["en-US"]
        // Vision's region is normalised with the origin at the bottom left.
        request.regionOfInterest = CGRect(x: r.minX / CGFloat(w), y: 1 - r.maxY / CGFloat(h),
                                          width: r.width / CGFloat(w), height: r.height / CGFloat(h))
        let handler = VNImageRequestHandler(cvPixelBuffer: pb, orientation: .up, options: [:])
        try? handler.perform([request])

        // Biggest text first: the marking usually is the biggest thing in the box.
        let observations = (request.results ?? []).sorted {
            $0.boundingBox.width * $0.boundingBox.height > $1.boundingBox.width * $1.boundingBox.height
        }
        var hit: [SMDReading] = []
        search: for o in observations {
            for candidate in o.topCandidates(3) {
                let whole = candidate.string
                let tokens = [whole] + whole.split(whereSeparator: { $0 == " " || $0 == "\n" }).map(String.init)
                for t in tokens {
                    let d = SMDCode.decode(t)
                    if !d.isEmpty { hit = d; break search }
                }
            }
        }

        let key = hit.first?.code
        if let key { smdSeen[key] = hit }
        let stable = smdVote.add(key)
        let readings = stable.flatMap { smdSeen[$0] }
        let isLocked = stable != nil && stable == key
        DispatchQueue.main.async {
            self.locked = isLocked
            if let readings, self.smdReadings.first?.code != readings.first?.code { self.smdReadings = readings }
        }
    }
}

// MARK: - Preview

final class CameraPreviewUIView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    var onSize: ((CGSize) -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        if let c = previewLayer.connection, c.isVideoRotationAngleSupported(90), c.videoRotationAngle != 90 {
            c.videoRotationAngle = 90
        }
        onSize?(bounds.size)
    }
}

struct CameraPreview: UIViewRepresentable {
    let camera: ResistorCamera

    func makeUIView(context: Context) -> CameraPreviewUIView {
        let v = CameraPreviewUIView()
        v.backgroundColor = .black
        v.previewLayer.session = camera.session
        v.previewLayer.videoGravity = .resizeAspectFill
        v.onSize = { [weak camera] size in camera?.setViewSize(size) }
        return v
    }

    func updateUIView(_ uiView: CameraPreviewUIView, context: Context) {
        uiView.setNeedsLayout()
    }
}
