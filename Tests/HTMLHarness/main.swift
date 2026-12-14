// Logic tests for the HTML viewer's file handling, compiled with its pure-Foundation core and the
// app's zip reader and writer:
//   swiftc -O OBRAEssentials/Tools/HTMLViewer/Core/*.swift OBRAEssentials/Speed/Core/ZipReader.swift \
//     OBRAEssentials/Speed/Core/ZipWriter.swift Tests/HTMLHarness/main.swift -o html-harness && ./html-harness
// Covers picking the page to open, keeping zip entries inside their folder, and reading titles.

import Foundation

var failures: [String] = []
func check(_ ok: Bool, _ message: String) {
    print((ok ? "  PASS " : "  FAIL ") + message)
    if !ok { failures.append(message) }
}

print("\nWhich files are pages")
do {
    check(HTMLPackage.isPage("report.html"), ".html is a page")
    check(HTMLPackage.isPage("OLD/REPORT.HTM"), ".HTM in capitals is a page")
    check(HTMLPackage.isPage("a.xhtml"), ".xhtml is a page")
    check(!HTMLPackage.isPage("style.css"), ".css is not a page")
    check(!HTMLPackage.isPage("html"), "a bare name is not a page")
    check(HTMLPackage.isZip("site.ZIP"), ".ZIP is a zip")
}

print("\nPage to open")
do {
    check(HTMLPackage.entryPage(in: ["about.html", "index.html", "css/a.css"]) == "index.html", "index.html beats another page")
    check(HTMLPackage.entryPage(in: ["readme.html", "site/index.html"]) == "site/index.html", "an index page in a subfolder beats a plain page at the top")
    check(HTMLPackage.entryPage(in: ["a/b/index.html", "a/index.htm"]) == "a/index.htm", "the index nearest the top wins")
    check(HTMLPackage.entryPage(in: ["b.html", "A.html", "deep/a.html"]) == "A.html", "no index: shallowest, then alphabetical")
    check(HTMLPackage.entryPage(in: ["pic.png", "data.json"]) == nil, "no page at all gives nothing")
}

print("\nZip entry paths")
do {
    check(HTMLPackage.safeRelativePath("site/index.html") == "site/index.html", "ordinary path is kept")
    check(HTMLPackage.safeRelativePath("./site//img/a.png") == "site/img/a.png", "dots and double slashes are tidied")
    check(HTMLPackage.safeRelativePath("site\\img\\a.png") == "site/img/a.png", "Windows backslashes become slashes")
    check(HTMLPackage.safeRelativePath("/etc/passwd") == "etc/passwd", "a leading slash stays inside the folder")
    check(HTMLPackage.safeRelativePath("../../evil.html") == nil, "climbing out with .. is refused")
    check(HTMLPackage.safeRelativePath("site/../../evil.html") == nil, ".. part-way through is refused")
    check(HTMLPackage.safeRelativePath("site/") == nil, "folder entries are skipped")
    check(HTMLPackage.safeRelativePath("__MACOSX/site/._index.html") == nil, "Mac resource forks are skipped")
    check(HTMLPackage.safeRelativePath("site/.DS_Store") == nil, ".DS_Store is skipped")
}

print("\nTitles")
do {
    func t(_ s: String) -> String? { HTMLPackage.title(ofHTML: Data(s.utf8)) }
    check(t("<html><head><title>Run report</title></head></html>") == "Run report", "plain title")
    check(t("<TITLE lang=\"en\">\n   Skidpad\n   results  </TITLE>") == "Skidpad results", "attributes, capitals and whitespace")
    check(t("<title>Brakes &amp; tyres &#8211; FS&#x41;I</title>") == "Brakes & tyres – FSAI", "named and numeric references")
    check(t("<title>&amp;lt;tag&amp;gt;</title>") == "&lt;tag&gt;", "an escaped ampersand is decoded once")
    check(t("<titlebar>nope</titlebar>") == nil, "<titlebar> is not a title")
    check(t("<title>   </title>") == nil, "an empty title gives nothing")
    check(t("<p>no title</p>") == nil, "no title tag gives nothing")
}

print("\nUnpacking a zipped site")
do {
    let fm = FileManager.default
    let work = fm.temporaryDirectory.appendingPathComponent("html-harness-\(UUID().uuidString)", isDirectory: true)
    defer { try? fm.removeItem(at: work) }
    let folder = work.appendingPathComponent("unpacked", isDirectory: true)
    try! fm.createDirectory(at: folder, withIntermediateDirectories: true)

    var zip = ZipWriter()
    zip.add("report/index.html", "<html><head><title>Report</title><link rel=stylesheet href=css/s.css></head><body><img src=img/p.png></body></html>")
    zip.add("report/css/s.css", "body { color: red }")
    zip.add("report/img/p.png", Data([0x89, 0x50, 0x4E, 0x47]), compress: false)
    zip.add("report/extra.html", "<p>more</p>")
    zip.add("__MACOSX/report/._index.html", "junk")
    zip.add("../escaped.html", "<p>should never be written</p>")
    let data = zip.finish()

    do {
        let page = try HTMLPackage.unpackSite(zip: data, named: "report.zip", into: folder)
        check(page == "report/index.html", "opens report/index.html")
        let files = Set(HTMLPackage.relativeFiles(in: folder))
        check(files == ["report/index.html", "report/css/s.css", "report/img/p.png", "report/extra.html"],
              "keeps the site's files and nothing else (got \(files.sorted()))")
        check(!fm.fileExists(atPath: work.appendingPathComponent("escaped.html").path), "nothing written outside the folder")
        let css = try String(contentsOf: folder.appendingPathComponent("report/css/s.css"), encoding: .utf8)
        check(css == "body { color: red }", "stored file reads back intact")
        let index = try Data(contentsOf: folder.appendingPathComponent("report/index.html"))
        check(HTMLPackage.title(ofHTML: index) == "Report", "deflated page reads back intact")
        check(HTMLPackage.size(of: folder) > 0, "folder size is counted")
    } catch {
        check(false, "unpacking threw \(error)")
    }

    var noPage = ZipWriter()
    noPage.add("data.csv", "a,b\n1,2\n")
    do {
        _ = try HTMLPackage.unpackSite(zip: noPage.finish(), named: "data.zip", into: work.appendingPathComponent("np"))
        check(false, "a zip without a page should be refused")
    } catch {
        check(error.localizedDescription.contains("data.zip"), "a zip without a page is refused with its name")
    }
}

print("\nSource text")
do {
    check(HTMLPackage.sourceText(Data("<p>café</p>".utf8)) == "<p>café</p>", "UTF-8 is read as UTF-8")
    check(HTMLPackage.sourceText(Data([0x3C, 0x70, 0x3E, 0xE9])) == "<p>é", "Latin-1 falls back without losing bytes")
}

print("")
if failures.isEmpty {
    print("All HTML viewer checks passed.")
} else {
    print("\(failures.count) check(s) failed:")
    failures.forEach { print("  - " + $0) }
    exit(1)
}
