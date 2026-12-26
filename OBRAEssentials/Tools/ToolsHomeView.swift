import SwiftUI
import WebKit

/// The Tools tab: small things that come in handy at a test day or a presentation. The
/// calculators are pages bundled with the app, and the HTML viewer keeps its pages in the app,
/// so everything here works offline.
struct ToolsHomeView: View {
    @ObservedObject private var router = AppRouter.shared
    @State private var showingRuler = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    UpdateBanner()
                    SectionTitle(text: "Electronics", systemImage: "bolt.fill")
                    NavigationLink {
                        VoltageDividerView()
                    } label: {
                        toolRow(icon: "divide", title: "Voltage divider",
                                detail: "Find Vout, R1 or R2, or pair resistors from your own stock to hit a target voltage.")
                    }
                    .buttonStyle(.plain)
                    NavigationLink {
                        ResistorReaderView()
                    } label: {
                        toolRow(icon: "camera.viewfinder", title: "Resistor reader",
                                detail: "Point the camera at a resistor to read its value: colour bands on through-hole parts, printed codes on SMD parts.")
                    }
                    .buttonStyle(.plain)

                    SectionTitle(text: "Measuring", systemImage: "ruler.fill")
                    Button {
                        showingRuler = true
                    } label: {
                        toolRow(icon: "ruler", title: "Screen ruler",
                                detail: "Measure small parts in millimetres, centimetres or inches. Fit a rectangle around a part to find its area.")
                    }
                    .buttonStyle(.plain)

                    SectionTitle(text: "Presenting", systemImage: "stopwatch.fill")
                    NavigationLink {
                        PresentationTimerSetupView()
                    } label: {
                        toolRow(icon: "stopwatch", title: "Presentation timer",
                                detail: "Give each speaker their own slot, then watch the time left per person and the time elapsed overall. Turns to landscape while it runs.")
                    }
                    .buttonStyle(.plain)

                    SectionTitle(text: "Files", systemImage: "doc.fill")
                    NavigationLink {
                        HTMLViewerHomeView()
                    } label: {
                        toolRow(icon: "chevron.left.forwardslash.chevron.right", title: "HTML viewer",
                                detail: "Open a saved web page, a zipped site or a folder. Scripts and charts work, and pages stay in the app to open offline.")
                    }
                    .buttonStyle(.plain)
                }
                .padding(16)
            }
            .background(Theme.background.ignoresSafeArea())
            .navigationTitle("Tools")
        }
        .fullScreenCover(isPresented: $showingRuler) { RulerView() }
        .fullScreenCover(item: $router.htmlItem) { HTMLViewerScreen(item: $0) }
        .alert("Couldn't open the page", isPresented: Binding(get: { router.htmlError != nil }, set: { if !$0 { router.htmlError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(router.htmlError ?? "")
        }
    }

    private func toolRow(icon: String, title: String, detail: String) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon)
                .font(.title3.weight(.bold))
                .foregroundStyle(.white)
                .frame(width: 46, height: 46)
                .background(Theme.accentGradient, in: RoundedRectangle(cornerRadius: 13, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.headline)
                Text(detail)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 4)
            Image(systemName: "chevron.right")
                .font(.caption.weight(.bold))
                .foregroundStyle(.tertiary)
        }
        .card()
    }
}

struct VoltageDividerView: View {
    var body: some View {
        BundledPage(path: "Tools/divider.html")
            .background(Color(red: 15 / 255, green: 16 / 255, blue: 19 / 255).ignoresSafeArea())
            .navigationTitle("Voltage divider")
            .navigationBarTitleDisplayMode(.inline)
    }
}

struct RulerView: View {
    @Environment(\.dismiss) private var dismiss

    // A viewport pixel is one UIKit point at initial scale. nativeScale accounts for
    // Display Zoom and panel downsampling. The user can fine-tune this estimate.
    private var pointsPerMillimetre: CGFloat {
        let screen = UIScreen.main
        let ppi: CGFloat
        switch Int(min(screen.nativeBounds.width, screen.nativeBounds.height)) {
        case 750, 828: ppi = 326     // SE, XR and 11
        case 1080: ppi = 476         // 12 and 13 mini
        case 1125, 1242: ppi = 458   // XS and 11 Pro families
        default: ppi = 460           // recent full-size OLED iPhones
        }
        return ppi / screen.nativeScale / 25.4
    }

    var body: some View {
        BundledPage(path: "Tools/ruler.html", pointsPerMillimetre: pointsPerMillimetre,
                    onClose: { dismiss() })
            .ignoresSafeArea()
            .statusBarHidden(true)
            .persistentSystemOverlays(.hidden)
            .defersSystemGestures(on: .all)
            .allowsRotation()
    }
}

/// Shows an HTML page from the app bundle. Saved values (such as the resistor list) are kept
/// in the page's local storage, which persists between launches.
struct BundledPage: UIViewRepresentable {
    let path: String
    var pointsPerMillimetre: CGFloat? = nil
    var onClose: (() -> Void)? = nil

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        if let pointsPerMillimetre {
            let script = WKUserScript(source: "window.pointsPerMillimetre = \(pointsPerMillimetre);",
                                      injectionTime: .atDocumentStart, forMainFrameOnly: true)
            config.userContentController.addUserScript(script)
        }
        if let onClose {
            context.coordinator.onClose = onClose
            config.userContentController.add(context.coordinator, name: "closeRuler")
        }
        let web = WKWebView(frame: .zero, configuration: config)
        if pointsPerMillimetre != nil {
            // The measuring surface extends under the safe area. Only the floating
            // controls and calibration dialog need to respect its insets.
            web.scrollView.contentInsetAdjustmentBehavior = .never
            web.scrollView.bounces = false
            web.scrollView.pinchGestureRecognizer?.isEnabled = false
        }
        web.isOpaque = false
        web.backgroundColor = UIColor(red: 15 / 255, green: 16 / 255, blue: 19 / 255, alpha: 1)
        web.scrollView.backgroundColor = web.backgroundColor
        web.scrollView.keyboardDismissMode = .interactive
        web.allowsLinkPreview = false
        web.navigationDelegate = context.coordinator
        if #available(iOS 16.4, *) { web.isInspectable = true }
        if let root = Bundle.main.resourceURL {
            let file = root.appendingPathComponent(path)
            web.loadFileURL(file, allowingReadAccessTo: file.deletingLastPathComponent())
        }
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate, WKScriptMessageHandler {
        var onClose: (() -> Void)?

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            if message.frameInfo.isMainFrame { onClose?() }
        }

        // Keep the page self-contained: only its own bundled file may load.
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
            navigationAction.request.url?.isFileURL == true ? .allow : .cancel
        }
    }
}
