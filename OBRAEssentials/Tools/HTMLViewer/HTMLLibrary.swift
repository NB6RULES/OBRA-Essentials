import Foundation
import UIKit

/// One page kept by the HTML viewer. Each lives in its own folder under Documents/HTML with any
/// pictures, styles and scripts it came with, so it opens offline and links between its pages work.
struct HTMLItem: Identifiable, Hashable {
    enum Kind: String, Codable {
        case page, site, folder, pasted

        var icon: String {
            switch self {
            case .page: return "doc.richtext"
            case .site: return "doc.zipper"
            case .folder: return "folder"
            case .pasted: return "doc.on.clipboard"
            }
        }
    }

    struct Meta: Codable {
        var title: String
        var entry: String
        var source: String
        var kind: Kind
        var added: Date
        var bytes: Int
    }

    let id: String
    let folder: URL
    var meta: Meta

    var title: String { meta.title }
    var entryURL: URL { folder.appendingPathComponent(meta.entry) }
    var isMultiFile: Bool { meta.kind == .site || meta.kind == .folder }
    var sizeText: String { ByteCountFormatter.string(fromByteCount: Int64(meta.bytes), countStyle: .file) }

    static func == (a: HTMLItem, b: HTMLItem) -> Bool { a.id == b.id && a.meta.title == b.meta.title }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

@MainActor
final class HTMLLibrary: ObservableObject {
    static let shared = HTMLLibrary()

    @Published private(set) var items: [HTMLItem] = []

    let root: URL
    private static let metaName = ".page.json"

    init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        root = docs.appendingPathComponent("HTML", isDirectory: true)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        reload()
    }

    func reload() {
        let fm = FileManager.default
        let folders = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? []
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        var out: [HTMLItem] = []
        for folder in folders {
            guard let data = try? Data(contentsOf: folder.appendingPathComponent(Self.metaName)),
                  let meta = try? decoder.decode(HTMLItem.Meta.self, from: data) else { continue }
            out.append(HTMLItem(id: folder.lastPathComponent, folder: folder, meta: meta))
        }
        items = out.sorted { $0.meta.added > $1.meta.added }
    }

    // MARK: Import

    /// A single page, or a zip of a whole site.
    func importFile(from url: URL) throws -> HTMLItem {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let data = try coordinatedRead(url)
        let name = url.lastPathComponent

        return try makeItem { folder in
            if HTMLPackage.isZip(name) {
                let entry = try HTMLPackage.unpackSite(zip: data, named: name, into: folder)
                return (entry, .site, self.title(at: folder.appendingPathComponent(entry)) ?? Self.baseName(name))
            }
            guard !data.isEmpty else { throw HTMLPackage.PackageError.empty }
            let fileName = HTMLPackage.isPage(name) ? name : Self.baseName(name) + ".html"
            try data.write(to: folder.appendingPathComponent(fileName))
            return (fileName, .page, HTMLPackage.title(ofHTML: data) ?? Self.baseName(name))
        } source: { name }
    }

    /// A folder holding a page and the files it uses.
    func importFolder(from url: URL) throws -> HTMLItem {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let name = url.lastPathComponent

        return try makeItem { folder in
            let fm = FileManager.default
            let dest = folder.appendingPathComponent(name, isDirectory: true)
            var coordError: NSError?
            var copyError: Error?
            NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordError) { readable in
                do { try fm.copyItem(at: readable, to: dest) } catch { copyError = error }
            }
            if let e = coordError ?? (copyError as NSError?) { throw e }
            guard let page = HTMLPackage.entryPage(in: HTMLPackage.relativeFiles(in: dest)) else {
                throw HTMLPackage.PackageError.noPage("the folder “\(name)”")
            }
            let entry = name + "/" + page
            return (entry, .folder, self.title(at: folder.appendingPathComponent(entry)) ?? name)
        } source: { name }
    }

    /// HTML text from the clipboard.
    func importPasted(_ html: String) throws -> HTMLItem {
        let data = Data(html.utf8)
        guard !html.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw HTMLPackage.PackageError.empty }
        return try makeItem { folder in
            try data.write(to: folder.appendingPathComponent("page.html"))
            return ("page.html", .pasted, HTMLPackage.title(ofHTML: data) ?? "Pasted page")
        } source: { "Clipboard" }
    }

    private func makeItem(_ fill: (URL) throws -> (entry: String, kind: HTMLItem.Kind, title: String),
                          source: () -> String) throws -> HTMLItem {
        let fm = FileManager.default
        let id = UUID().uuidString
        let folder = root.appendingPathComponent(id, isDirectory: true)
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        do {
            let (entry, kind, title) = try fill(folder)
            let meta = HTMLItem.Meta(title: title, entry: entry, source: source(), kind: kind,
                                     added: Date(), bytes: HTMLPackage.size(of: folder))
            let item = HTMLItem(id: id, folder: folder, meta: meta)
            try save(item)
            reload()
            return item
        } catch {
            try? fm.removeItem(at: folder)
            throw error
        }
    }

    // MARK: Manage

    func rename(_ item: HTMLItem, to title: String) {
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        var copy = item
        copy.meta.title = clean
        try? save(copy)
        reload()
    }

    func delete(_ item: HTMLItem) {
        try? FileManager.default.removeItem(at: item.folder)
        reload()
    }

    /// What to hand to the share sheet: the page itself, or a zip of a site so its pictures and
    /// styles go with it.
    func shareURL(for item: HTMLItem) -> URL? {
        guard item.isMultiFile else { return item.entryURL }
        var zip = ZipWriter()
        for rel in HTMLPackage.relativeFiles(in: item.folder) {
            guard let data = try? Data(contentsOf: item.folder.appendingPathComponent(rel)) else { continue }
            zip.add(rel, data)
        }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("HTMLShare-\(item.id)", isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let out = dir.appendingPathComponent(Self.safeFileName(item.title) + ".zip")
        do { try zip.finish().write(to: out) } catch { return nil }
        return out
    }

    // MARK: Helpers

    private func save(_ item: HTMLItem) throws {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        try encoder.encode(item.meta).write(to: item.folder.appendingPathComponent(Self.metaName), options: .atomic)
    }

    private func title(at url: URL) -> String? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return HTMLPackage.title(ofHTML: data)
    }

    private func coordinatedRead(_ url: URL) throws -> Data {
        var coordError: NSError?
        var result: Result<Data, Error> = .failure(CocoaError(.fileReadUnknown))
        NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordError) { readable in
            result = Result { try Data(contentsOf: readable) }
        }
        if let e = coordError { throw e }
        return try result.get()
    }

    private static func baseName(_ name: String) -> String {
        let base = (name as NSString).deletingPathExtension
        return base.isEmpty ? "Page" : base
    }

    static func safeFileName(_ title: String) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: " ._-"))
        let cleaned = String(title.unicodeScalars.map { allowed.contains($0) ? Character($0) : " " })
            .split(separator: " ").joined(separator: " ")
        return cleaned.isEmpty ? "Page" : String(cleaned.prefix(60))
    }
}
