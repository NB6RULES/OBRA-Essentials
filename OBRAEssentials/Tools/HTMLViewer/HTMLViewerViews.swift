import SwiftUI
import UIKit
import UniformTypeIdentifiers
import WebKit

// MARK: - Library

/// The HTML viewer's home: open a page, a zipped site or a folder, or paste HTML, and come back to
/// anything opened before. Pages are kept in the app, so they open offline.
struct HTMLViewerHomeView: View {
    @ObservedObject private var library = HTMLLibrary.shared
    @ObservedObject private var router = AppRouter.shared
    @State private var picker: PickerKind?
    @State private var share: ShareItem?
    @State private var renameTarget: HTMLItem?
    @State private var renameText = ""
    @State private var deleteTarget: HTMLItem?

    enum PickerKind: String, Identifiable {
        case file, folder
        var id: String { rawValue }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                openCard

                if library.items.isEmpty {
                    VStack(spacing: 8) {
                        Image(systemName: "doc.richtext")
                            .font(.system(size: 38))
                            .foregroundStyle(Theme.accent)
                        Text("No pages yet").font(.headline)
                        Text("Open an .html file, a zip of a site, or a folder. You can also share an .html file to OBRA Essentials from Files, Mail or Safari.")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                } else {
                    SectionTitle(text: "Opened before", systemImage: "clock.arrow.circlepath")
                    VStack(spacing: 10) {
                        ForEach(library.items) { item in
                            Button { router.htmlItem = item } label: { row(item) }
                                .buttonStyle(.plain)
                                .contextMenu { menu(for: item) }
                        }
                    }
                    Text("Touch and hold a page to rename, share or delete it.")
                        .font(.caption2).foregroundStyle(.tertiary)
                }

                tips
            }
            .padding(16)
        }
        .background(Theme.background.ignoresSafeArea())
        .navigationTitle("HTML viewer")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $picker) { kind in
            HTMLDocumentPicker(kind: kind) { url in take(url, folder: kind == .folder) }
                .ignoresSafeArea()
        }
        .sheet(item: $share) { ActivityView(items: [$0.url]) }
        .alert("Rename page", isPresented: Binding(get: { renameTarget != nil }, set: { if !$0 { renameTarget = nil } })) {
            TextField("Name", text: $renameText)
            Button("Save") {
                if let t = renameTarget { library.rename(t, to: renameText) }
                renameTarget = nil
            }
            Button("Cancel", role: .cancel) { renameTarget = nil }
        }
        .confirmationDialog("Delete this page from OBRA Essentials?",
                            isPresented: Binding(get: { deleteTarget != nil }, set: { if !$0 { deleteTarget = nil } }),
                            titleVisibility: .visible) {
            Button("Delete", role: .destructive) {
                if let t = deleteTarget { library.delete(t) }
                deleteTarget = nil
            }
        } message: {
            Text("The original file isn't touched.")
        }
    }

    private var openCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                IconBadge(systemImage: "chevron.left.forwardslash.chevron.right")
                VStack(alignment: .leading, spacing: 2) {
                    Text("Open a web page").font(.headline)
                    Text("Reports, exported charts, docs: anything saved as HTML.")
                        .font(.subheadline).foregroundStyle(.secondary)
                }
            }
            HStack(spacing: 10) {
                openButton("File", icon: "doc") { picker = .file }
                openButton("Folder", icon: "folder") { picker = .folder }
                openButton("Paste", icon: "doc.on.clipboard") { paste() }
            }
        }
        .card()
    }

    private func openButton(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: icon).font(.title3.weight(.semibold))
                Text(title).font(.caption.weight(.semibold))
            }
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(Theme.surfaceHigh, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(Theme.stroke, lineWidth: 1))
        }
        .buttonStyle(.plain)
    }

    private func row(_ item: HTMLItem) -> some View {
        HStack(spacing: 12) {
            IconBadge(systemImage: item.meta.kind.icon)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.title)
                    .font(.headline)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                Text("\(item.meta.source) · \(item.sizeText) · \(item.meta.added.formatted(date: .abbreviated, time: .omitted))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 4)
            Image(systemName: "chevron.right")
                .font(.caption.weight(.bold))
                .foregroundStyle(.tertiary)
        }
        .card(padding: 12)
    }

    @ViewBuilder
    private func menu(for item: HTMLItem) -> some View {
        Button { router.htmlItem = item } label: { Label("Open", systemImage: "eye") }
        Button {
            renameText = item.title
            renameTarget = item
        } label: { Label("Rename", systemImage: "pencil") }
        Button {
            if let url = library.shareURL(for: item) { share = ShareItem(url: url) }
        } label: { Label(item.isMultiFile ? "Share as zip" : "Share", systemImage: "square.and.arrow.up") }
        Button(role: .destructive) { deleteTarget = item } label: { Label("Delete", systemImage: "trash") }
    }

    private var tips: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionTitle(text: "Good to know", systemImage: "info.circle")
            VStack(alignment: .leading, spacing: 6) {
                tip("A page that uses separate pictures, styles or scripts needs them with it: open the folder, or a zip of it.")
                tip("Scripts run, so charts and interactive pages work. Links to websites open in Safari.")
                tip("In the viewer: view the source, find text, print or save as PDF, and turn the phone for wide pages.")
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
        .card()
    }

    private func tip(_ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            Text("•").foregroundStyle(Theme.accent)
            Text(text).fixedSize(horizontal: false, vertical: true)
        }
    }

    private func take(_ url: URL, folder: Bool) {
        do {
            let item = try folder ? library.importFolder(from: url) : library.importFile(from: url)
            // Let the picker finish closing before the viewer opens.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { router.htmlItem = item }
        } catch {
            router.htmlError = error.localizedDescription
        }
    }

    private func paste() {
        guard let text = UIPasteboard.general.string else {
            router.htmlError = "There's no text on the clipboard. Copy some HTML first."
            return
        }
        do { router.htmlItem = try library.importPasted(text) } catch { router.htmlError = error.localizedDescription }
    }
}

struct HTMLDocumentPicker: UIViewControllerRepresentable {
    let kind: HTMLViewerHomeView.PickerKind
    var onPick: (URL) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker: UIDocumentPickerViewController
        switch kind {
        case .folder:
            picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
        case .file:
            let types: [UTType] = [.html, .zip, UTType("public.xhtml"), UTType(filenameExtension: "htm")].compactMap { $0 }
            picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        }
        picker.allowsMultipleSelection = false
        picker.shouldShowFileExtensions = true
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPick: (URL) -> Void
        init(onPick: @escaping (URL) -> Void) { self.onPick = onPick }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            if let url = urls.first { onPick(url) }
        }
    }
}

// MARK: - Viewer

/// Shows one saved page full screen, with back / forward inside it, find, source, print and share.
struct HTMLViewerScreen: View {
    let item: HTMLItem
    @StateObject private var web: HTMLWebController
    @Environment(\.dismiss) private var dismiss
    @State private var showSource = false
    @State private var sourceText = ""
    @State private var share: ShareItem?

    init(item: HTMLItem) {
        self.item = item
        _web = StateObject(wrappedValue: HTMLWebController(item: item))
    }

    var body: some View {
        NavigationStack {
            ZStack(alignment: .top) {
                WebViewHost(webView: web.webView)
                if showSource {
                    SourceTextView(text: sourceText)
                }
                if web.isLoading && !showSource {
                    ProgressView(value: max(web.progress, 0.05))
                        .progressViewStyle(.linear)
                        .tint(Theme.accent)
                }
                if let error = web.loadError, !showSource {
                    Text(error)
                        .font(.footnote)
                        .padding(12)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Theme.surfaceHigh, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .padding(12)
                }
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle(showSource ? "Source" : (web.title.isEmpty ? item.title : web.title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.visible, for: .navigationBar, .bottomBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Done") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button {
                            if let url = HTMLLibrary.shared.shareURL(for: item) { share = ShareItem(url: url) }
                        } label: { Label(item.isMultiFile ? "Share as zip" : "Share file", systemImage: "square.and.arrow.up") }
                        Button { web.printPage() } label: { Label("Print or save as PDF", systemImage: "printer") }
                        Button { web.reload() } label: { Label("Reload", systemImage: "arrow.clockwise") }
                        Button { web.goHome() } label: { Label("Back to the first page", systemImage: "house") }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
                ToolbarItemGroup(placement: .bottomBar) {
                    Button { web.webView.goBack() } label: { Image(systemName: "chevron.backward") }
                        .disabled(!web.canGoBack || showSource)
                    Spacer()
                    Button { web.webView.goForward() } label: { Image(systemName: "chevron.forward") }
                        .disabled(!web.canGoForward || showSource)
                    Spacer()
                    Button { web.find() } label: { Image(systemName: "magnifyingglass") }
                        .disabled(showSource)
                    Spacer()
                    Button { toggleSource() } label: {
                        Image(systemName: showSource ? "doc.richtext" : "chevron.left.forwardslash.chevron.right")
                    }
                }
            }
        }
        .allowsRotation()
        .sheet(item: $share) { ActivityView(items: [$0.url]) }
    }

    private func toggleSource() {
        if !showSource {
            let url = web.currentFileURL ?? item.entryURL
            sourceText = (try? Data(contentsOf: url)).map(HTMLPackage.sourceText) ?? "Couldn't read this page's source."
        }
        showSource.toggle()
    }
}

/// Owns the web view so it survives SwiftUI redraws and the source view being shown over it.
@MainActor
final class HTMLWebController: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    let webView: WKWebView
    let item: HTMLItem

    @Published var title = ""
    @Published var canGoBack = false
    @Published var canGoForward = false
    @Published var progress: Double = 0
    @Published var isLoading = false
    @Published var loadError: String?

    private var observers: [NSKeyValueObservation] = []
    private let folderPath: String

    init(item: HTMLItem) {
        self.item = item
        folderPath = item.folder.standardizedFileURL.resolvingSymlinksInPath().path

        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        // Lets a saved page read the data files that came with it (fetch of a local .json or .csv),
        // which WebKit blocks for file pages by default. Reading is still limited to the page's folder.
        config.preferences.setValue(true, forKey: "allowFileAccessFromFileURLs")
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()

        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.isFindInteractionEnabled = true
        webView.isInspectable = true
        webView.scrollView.keyboardDismissMode = .interactive

        observers = [
            webView.observe(\.title) { [weak self] w, _ in
                let t = w.title ?? ""
                Task { @MainActor in self?.title = t }
            },
            webView.observe(\.canGoBack) { [weak self] w, _ in
                let v = w.canGoBack
                Task { @MainActor in self?.canGoBack = v }
            },
            webView.observe(\.canGoForward) { [weak self] w, _ in
                let v = w.canGoForward
                Task { @MainActor in self?.canGoForward = v }
            },
            webView.observe(\.estimatedProgress) { [weak self] w, _ in
                let v = w.estimatedProgress
                Task { @MainActor in self?.progress = v }
            },
            webView.observe(\.isLoading) { [weak self] w, _ in
                let v = w.isLoading
                Task { @MainActor in self?.isLoading = v }
            },
        ]
        goHome()
    }

    /// The local page being shown, if the reader hasn't left the saved files.
    var currentFileURL: URL? {
        guard let url = webView.url, url.isFileURL, isInside(url) else { return nil }
        return url
    }

    func goHome() {
        loadError = nil
        webView.loadFileURL(item.entryURL, allowingReadAccessTo: item.folder)
    }

    func reload() {
        loadError = nil
        if webView.url == nil { goHome() } else { webView.reload() }
    }

    func find() {
        webView.findInteraction?.presentFindNavigator(showingReplace: false)
    }

    func printPage() {
        let info = UIPrintInfo.printInfo()
        info.jobName = title.isEmpty ? item.title : title
        info.outputType = .general
        let controller = UIPrintInteractionController.shared
        controller.printInfo = info
        controller.printFormatter = webView.viewPrintFormatter()
        controller.present(animated: true)
    }

    private func isInside(_ url: URL) -> Bool {
        let path = url.standardizedFileURL.resolvingSymlinksInPath().path
        return path == folderPath || path.hasPrefix(folderPath + "/")
    }

    // MARK: Navigation

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard let url = navigationAction.request.url else { return .cancel }
        switch url.scheme?.lowercased() ?? "" {
        case "file":
            // Only the page's own files; nothing else on the phone.
            return isInside(url) ? .allow : .cancel
        case "http", "https":
            // The page's own frames and embeds load here; leaving the page for a website opens Safari.
            if navigationAction.targetFrame?.isMainFrame == false { return .allow }
            _ = await UIApplication.shared.open(url)
            return .cancel
        case "about", "data", "blob":
            return .allow
        default:
            // mailto:, tel:, maps: and the like.
            _ = await UIApplication.shared.open(url)
            return .cancel
        }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        report(error)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        report(error)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loadError = nil
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        // A very heavy page can run the web view out of memory; start it again rather than show a blank.
        reload()
    }

    private func report(_ error: Error) {
        let ns = error as NSError
        // Cancelled loads and ones we turned away on purpose aren't failures.
        if ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled { return }
        if ns.domain == "WebKitErrorDomain" && ns.code == 102 { return }
        loadError = "Couldn't show this page: \(error.localizedDescription)"
    }

    // MARK: New windows and dialogs

    /// Links with target="_blank" and window.open: local pages open in place, websites in Safari.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = navigationAction.request.url {
            if url.isFileURL {
                if isInside(url) { webView.loadFileURL(url, allowingReadAccessTo: item.folder) }
            } else if let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" {
                UIApplication.shared.open(url)
            }
        }
        return nil
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo) async {
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in done.resume() })
            if !present(alert) { done.resume() }
        }
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo) async -> Bool {
        await withCheckedContinuation { (done: CheckedContinuation<Bool, Never>) in
            let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in done.resume(returning: false) })
            alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in done.resume(returning: true) })
            if !present(alert) { done.resume(returning: false) }
        }
    }

    private func present(_ controller: UIViewController) -> Bool {
        guard var top = webView.window?.rootViewController else { return false }
        while let next = top.presentedViewController { top = next }
        top.present(controller, animated: true)
        return true
    }
}

private struct WebViewHost: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

/// The page's HTML as selectable monospaced text. A UITextView copes with big files far better
/// than a SwiftUI Text.
private struct SourceTextView: UIViewRepresentable {
    let text: String

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.isEditable = false
        view.isSelectable = true
        view.isFindInteractionEnabled = true
        view.font = .monospacedSystemFont(ofSize: 12, weight: .regular)
        view.textColor = UIColor(white: 0.9, alpha: 1)
        view.backgroundColor = UIColor(red: 15 / 255, green: 16 / 255, blue: 19 / 255, alpha: 1)
        view.textContainerInset = UIEdgeInsets(top: 12, left: 10, bottom: 24, right: 10)
        view.autocorrectionType = .no
        view.smartQuotesType = .no
        view.dataDetectorTypes = []
        view.alwaysBounceVertical = true
        view.text = text
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        if view.text != text { view.text = text }
    }
}
