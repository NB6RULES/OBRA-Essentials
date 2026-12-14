import Foundation

/// Works out what to show from something handed to the HTML viewer: a single page, a zipped
/// site, or a folder of files. Pure Foundation (plus `ZipReader`), so Tests/HTMLHarness can
/// check it without a phone.
enum HTMLPackage {
    static let pageExtensions: Set<String> = ["html", "htm", "xhtml", "shtml"]

    enum PackageError: LocalizedError {
        case noPage(String)
        case empty

        var errorDescription: String? {
            switch self {
            case .noPage(let name): return "There's no web page (.html or .htm) in \(name)."
            case .empty: return "There's nothing to show: the page is empty."
            }
        }
    }

    static func isPage(_ path: String) -> Bool {
        pageExtensions.contains((path as NSString).pathExtension.lowercased())
    }

    static func isZip(_ path: String) -> Bool {
        (path as NSString).pathExtension.lowercased() == "zip"
    }

    /// A zip entry's path, made safe to write inside the folder it is unpacked into, or nil to
    /// skip the entry: folders, Mac resource forks, and anything that would climb out with "..".
    static func safeRelativePath(_ name: String) -> String? {
        let unified = name.replacingOccurrences(of: "\\", with: "/")
        if unified.hasSuffix("/") { return nil }
        var parts: [String] = []
        for piece in unified.split(separator: "/", omittingEmptySubsequences: true) {
            let s = String(piece)
            if s == "." { continue }
            if s == ".." { return nil }
            parts.append(s)
        }
        guard let last = parts.last else { return nil }
        if parts.first == "__MACOSX" || last == ".DS_Store" || last.hasPrefix("._") { return nil }
        return parts.joined(separator: "/")
    }

    /// The page to open from a list of relative paths: an index page nearest the top, otherwise
    /// the page nearest the top, alphabetical on a tie.
    static func entryPage(in paths: [String]) -> String? {
        func isIndex(_ p: String) -> Bool {
            ((p as NSString).lastPathComponent as NSString).deletingPathExtension.lowercased() == "index"
        }
        func depth(_ p: String) -> Int { p.split(separator: "/").count }
        return paths.filter(isPage).min { a, b in
            let ka = (isIndex(a) ? 0 : 1, depth(a)), kb = (isIndex(b) ? 0 : 1, depth(b))
            if ka != kb { return ka < kb }
            return a.lowercased() < b.lowercased()
        }
    }

    /// Unpacks a zipped site into `folder` and returns the relative path of the page to open.
    static func unpackSite(zip data: Data, named name: String, into folder: URL) throws -> String {
        let zip = try ZipReader(data)
        let fm = FileManager.default
        var written: [String] = []
        for entry in zip.entries where !entry.isDirectory {
            guard let rel = safeRelativePath(entry.name) else { continue }
            let dest = folder.appendingPathComponent(rel)
            try fm.createDirectory(at: dest.deletingLastPathComponent(), withIntermediateDirectories: true)
            try zip.read(entry).write(to: dest)
            written.append(rel)
        }
        guard let page = entryPage(in: written) else { throw PackageError.noPage(name) }
        return page
    }

    /// Every file under `folder`, as paths relative to it (hidden files left out).
    static func relativeFiles(in folder: URL) -> [String] {
        let base = folder.standardizedFileURL.resolvingSymlinksInPath().path
        guard let walker = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: [.isRegularFileKey],
                                                          options: [.skipsHiddenFiles]) else { return [] }
        var out: [String] = []
        for case let url as URL in walker {
            guard (try? url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true else { continue }
            let path = url.standardizedFileURL.resolvingSymlinksInPath().path
            guard path.hasPrefix(base + "/") else { continue }
            out.append(String(path.dropFirst(base.count + 1)))
        }
        return out
    }

    /// Total size of the files under `folder`, in bytes.
    static func size(of folder: URL) -> Int {
        guard let walker = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: [.fileSizeKey]) else { return 0 }
        var total = 0
        for case let url as URL in walker {
            total += (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        }
        return total
    }

    /// The text of a page's `<title>`, if it has one.
    static func title(ofHTML data: Data) -> String? {
        let head = String(decoding: data.prefix(256_000), as: UTF8.self)
        guard let open = head.range(of: "<title", options: .caseInsensitive) else { return nil }
        let rest = head[open.upperBound...]
        // "<title>" or "<title lang=…>", but not a tag such as "<titlebar>".
        guard let first = rest.first, first == ">" || first == " " || first == "\t" || first == "\n",
              let gt = rest.firstIndex(of: ">") else { return nil }
        let textStart = head.index(after: gt)
        guard let close = head.range(of: "</title", options: .caseInsensitive, range: textStart..<head.endIndex) else { return nil }
        let collapsed = head[textStart..<close.lowerBound]
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")
        let text = decodeEntities(collapsed).trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? nil : String(text.prefix(120))
    }

    /// Decodes the handful of character references that turn up in titles.
    static func decodeEntities(_ s: String) -> String {
        guard s.contains("&") else { return s }
        var out = s
        for (entity, char) in [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&#39;", "'"), ("&apos;", "'"),
                               ("&nbsp;", " "), ("&ndash;", "–"), ("&mdash;", "—"), ("&middot;", "·")] {
            out = out.replacingOccurrences(of: entity, with: char)
        }
        // Numeric references: &#8211; and &#x2013;
        var result = ""
        var rest = Substring(out)
        while let amp = rest.range(of: "&#") {
            result += rest[..<amp.lowerBound]
            let after = rest[amp.upperBound...]
            if let semi = after.firstIndex(of: ";"), after.distance(from: after.startIndex, to: semi) <= 8 {
                let body = after[..<semi]
                let value = body.lowercased().hasPrefix("x") ? UInt32(body.dropFirst(), radix: 16) : UInt32(body)
                if let v = value, let scalar = Unicode.Scalar(v) {
                    result.unicodeScalars.append(scalar)
                    rest = after[after.index(after: semi)...]
                    continue
                }
            }
            result += "&#"
            rest = after
        }
        result += rest
        // "&amp;" last, so "&amp;lt;" stays as the literal text "&lt;".
        return result.replacingOccurrences(of: "&amp;", with: "&")
    }

    /// Reads a page's source as text: UTF-8 if it is, otherwise Latin-1 so nothing is lost.
    static func sourceText(_ data: Data) -> String {
        String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
    }
}
