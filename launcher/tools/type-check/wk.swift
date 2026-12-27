import WebKit
import AppKit
// wk <url> <query> <w> <h> <out prefix> <js file>: a page in the system's WebKit, no window shown. Built and run by webkit.mjs
let a = CommandLine.arguments
let app = NSApplication.shared; app.setActivationPolicy(.prohibited)
class D: NSObject, WKNavigationDelegate, WKScriptMessageHandler { 
  func userContentController(_ c: WKUserContentController, didReceive m: WKScriptMessage) { print("LOG", m.body); fflush(stdout) }
  func webView(_ w: WKWebView, didFinish n: WKNavigation!) { print("loaded"); fflush(stdout)
    DispatchQueue.main.asyncAfter(deadline: .now() + 6) { Task { @MainActor in
      let js = try! String(contentsOfFile: a[6], encoding: .utf8)
      for (i, part) in js.components(separatedBy: "//----\n").enumerated() {
        do { let r = try await w.callAsyncJavaScript(part, arguments: [:], in: nil, contentWorld: .page); print("R\(i)", r ?? "nil") } catch { print("ERR\(i)", error) }
        try? await Task.sleep(nanoseconds: 300_000_000)
        let c = WKSnapshotConfiguration(); c.afterScreenUpdates = true
        do { let im = try await w.takeSnapshot(configuration: c); if let t = im.tiffRepresentation, let b = NSBitmapImageRep(data: t) { try b.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: a[5] + "\(i).png")); print("snap", b.pixelsWide, b.pixelsHigh) } } catch { print("SNAPERR", error) }
        fflush(stdout)
      }
      exit(0) } } }
  func webView(_ w: WKWebView, didFail n: WKNavigation!, withError e: Error) { print("fail", e); exit(1) }
  func webView(_ w: WKWebView, didFailProvisionalNavigation n: WKNavigation!, withError e: Error) { print("failp", e); exit(1) }
}
let d = D(); let cfg = WKWebViewConfiguration(); cfg.websiteDataStore = .nonPersistent(); cfg.userContentController.add(d, name: "log")
let frame = NSRect(x: 0, y: 0, width: Double(a[3])!, height: Double(a[4])!)
let win = NSWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
let w = WKWebView(frame: frame, configuration: cfg); w.navigationDelegate = d; win.contentView = w; if let s = ProcessInfo.processInfo.environment["WK_SCALE"], let v = Double(s) { let sel = NSSelectorFromString("_setOverrideDeviceScaleFactor:"); if w.responds(to: sel) { typealias F = @convention(c) (AnyObject, Selector, CGFloat) -> Void; unsafeBitCast(w.method(for: sel), to: F.self)(w, sel, CGFloat(v)) } else { print("no scale hook") } }
var u = URLComponents(url: URL(string: a[1])!, resolvingAgainstBaseURL: false)!; u.percentEncodedQuery = a[2]
w.load(URLRequest(url: u.url!))
DispatchQueue.main.asyncAfter(deadline: .now() + 45) { print("timeout"); exit(2) }
app.run()
