import SwiftUI
import WebKit

@MainActor
final class BrowserModel: ObservableObject {
    @Published var error: String?
    @Published var showBackup = false
    @Published var showServer = false
    weak var webView: WKWebView?
    func captureAccount() async {
        guard let webView, let url = webView.url, let origin = UserDefaults.standard.string(forKey: "server.origin"), let address = try? ServerAddress(origin), address.contains(url) else { return }
        do {
            let result = try await webView.callAsyncJavaScript("return await fetch('/api/account/status',{credentials:'same-origin',cache:'no-store'}).then(r=>{if(!r.ok)throw Error('status');return r.json()}).then(s=>JSON.stringify(s))", arguments: [:], in: nil, contentWorld: .page)
            guard let text = result as? String, let data = text.data(using: .utf8), let status = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
            guard status["authenticated"] as? Bool == true, let owner = status["id"] as? String else { await ThumbnailCache.shared.signOut(); await BackupManager.shared.adopt(nil); return }
            let cookies = await webView.configuration.websiteDataStore.httpCookieStore.allCookies()
            let cookie = cookies.filter { ["photo_account", "photo_csrf"].contains($0.name) && ($0.domain.trimmingCharacters(in: CharacterSet(charactersIn: ".")) == address.url.host) && ($0.expiresDate ?? .distantFuture) > Date() }.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
            guard cookie.contains("photo_account=") else { return }
            if let old = BackupManager.shared.account, old.owner != owner || old.origin != origin { await ThumbnailCache.shared.signOut() }
            await BackupManager.shared.adopt(Account(origin: origin, owner: owner, name: status["name"] as? String ?? "", cookie: cookie))
        } catch { self.error = "Не удалось проверить вход. Открой фототеку и попробуй снова." }
    }
}

struct ContentView: View {
    @AppStorage("server.origin") private var origin = ""
    @StateObject private var browser = BrowserModel()
    var body: some View {
        Group {
            if origin.isEmpty { ServerSetup { origin = $0 } }
            else { LumiWebView(origin: origin, model: browser).id(origin).ignoresSafeArea(.container).background(Color.black) }
        }
            .alert("Lumi", isPresented: Binding(get: { browser.error != nil }, set: { if !$0 { browser.error = nil } })) {
                Button("Понятно") { browser.error = nil }
            } message: { Text(browser.error ?? "") }
            .sheet(isPresented: $browser.showBackup) { BackupSettingsView() }
            .sheet(isPresented: $browser.showServer) {
                NavigationStack {
                    VStack(spacing: 20) {
                        Text(origin).font(.callout).textSelection(.enabled)
                        Text("При смене сервера текущая очередь остановится. Оригиналы на iPhone и сервере сохранятся.").foregroundStyle(.secondary)
                        ServerSetup { address in
                            Task {
                                await ThumbnailCache.shared.signOut()
                                await BackupManager.shared.adopt(nil)
                                let store = WKWebsiteDataStore.default()
                                await store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast)
                                origin = address; browser.showServer = false
                            }
                        }
                    }.padding().navigationTitle("Сервер")
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Закрыть") { browser.showServer = false } } }
                }
            }
    }
}

struct ServerSetup: View {
    var connect: (String) -> Void
    @State private var address = ""
    @State private var error: String?
    var body: some View {
        VStack(spacing: 24) {
            Image("LumiLogo").resizable().scaledToFit().frame(width: 100, height: 100).accessibilityHidden(true)
            Text("Твои фотографии. Твой сервер.").font(.title2.bold()).multilineTextAlignment(.center)
            Text("Подключись к своему серверу Lumi. Вход в аккаунт появится в фототеке.").foregroundStyle(.secondary).multilineTextAlignment(.center)
            TextField("https://lumi.example.com", text: $address)
                .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                .textFieldStyle(.roundedBorder).accessibilityIdentifier("serverAddress")
            if let error { Text(error).font(.footnote).foregroundStyle(.red) }
            Button("Подключиться") {
                do { connect(try ServerAddress(address).url.absoluteString) } catch { self.error = error.localizedDescription }
            }.buttonStyle(.borderedProminent).controlSize(.large).accessibilityIdentifier("connectServer")
            Text("Для подключения по локальной сети iOS запросит разрешение. HTTPS защищает вход и фотографии.").font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }.padding(28).frame(maxWidth: 480).frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct LumiWebView: UIViewRepresentable {
    let origin: String
    @ObservedObject var model: BrowserModel
    func makeCoordinator() -> Coordinator { Coordinator(model: model, origin: origin) }
    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.setURLSchemeHandler(ThumbnailSchemeHandler(), forURLScheme: "lumi-thumbnail")
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        // Observe account changes, including SPA login/logout, without receiving credentials from JS.
        let script = """
        (()=>{const original=window.fetch;window.fetch=async function(...args){const r=await original.apply(this,args);const u=String(args[0]?.url||args[0]);if(u.includes('/api/account/login')||u.includes('/api/account/logout')||u.includes('/api/account/password'))window.webkit.messageHandlers.accountChanged.postMessage('changed');return r;};})();
        """
        config.userContentController.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        config.userContentController.add(context.coordinator, name: "accountChanged")
        if let file = Bundle.main.url(forResource: "NativeSettings", withExtension: "js"), let bridge = try? String(contentsOf: file, encoding: .utf8) {
            config.userContentController.addUserScript(WKUserScript(source: bridge, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        }
        config.userContentController.add(context.coordinator, name: "nativeSettings")
        config.userContentController.add(context.coordinator, name: "thumbnailManifest")
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = context.coordinator
        view.uiDelegate = context.coordinator
        view.allowsBackForwardNavigationGestures = true
        view.isInspectable = false
        view.isOpaque = false
        view.backgroundColor = .black
        view.scrollView.backgroundColor = .black
        view.scrollView.contentInsetAdjustmentBehavior = .never
        model.webView = view
        view.load(URLRequest(url: URL(string: origin)!))
        return view
    }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "accountChanged")
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "nativeSettings")
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "thumbnailManifest")
        uiView.stopLoading()
    }
    @MainActor final class Coordinator: NSObject, WKNavigationDelegate, WKUIDelegate, WKScriptMessageHandler, WKDownloadDelegate {
        let model: BrowserModel
        let address: ServerAddress
        private var manifestSequence = 0
        init(model: BrowserModel, origin: String) { self.model = model; self.address = try! ServerAddress(origin) }
        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.frameInfo.isMainFrame, let url = message.frameInfo.request.url, address.contains(url) else { return }
            if message.name == "thumbnailManifest", let rows = message.body as? [[String: Any]], rows.count <= 100000 {
                manifestSequence += 1
                let sequence = manifestSequence
                let list = rows.compactMap { row -> ThumbnailAsset? in
                    guard let index = row["index"] as? Int, index >= 0, let identity = row["identity"] as? String, identity.count <= 256, let revision = row["revision"] as? String, revision.count <= 128 else { return nil }
                    return ThumbnailAsset(index: index, identity: identity, revision: revision)
                }
                Task {
                    await model.captureAccount()
                    guard sequence == manifestSequence, let account = BackupManager.shared.account, account.origin == address.url.absoluteString else { return }
                    ThumbnailCache.shared.changed = { [weak webView = model.webView] done, total in
                        webView?.evaluateJavaScript("window.LumiNative?.thumbnailProgress(\(done),\(total))")
                    }
                    do {
                        let entries = try await ThumbnailCache.shared.configure(account: account, assets: list)
                        guard sequence == manifestSequence else { return }
                        let data = try JSONSerialization.data(withJSONObject: entries)
                        if let json = String(data: data, encoding: .utf8) { _ = try? await model.webView?.evaluateJavaScript("window.LumiNative?.setThumbnails(\(json))") }
                    } catch { /* Existing online thumbnails remain the fallback. */ }
                }
            } else if message.name == "nativeSettings", let action = message.body as? String {
                if action == "backup" { Task { await model.captureAccount(); model.showBackup = true } }
                if action == "server" { model.showServer = true }
            } else { Task { await model.captureAccount() } }
        }
        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { Task { await model.captureAccount(); _ = try? await webView.evaluateJavaScript("window.LumiNative?.requestManifest()") } }
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url else { decisionHandler(.cancel); return }
            if navigationAction.shouldPerformDownload { decisionHandler(.download) }
            else if address.contains(url) || url.scheme == "blob" || url.absoluteString == "about:blank" { decisionHandler(.allow) }
            else {
                if navigationAction.navigationType == .linkActivated, ["https", "http", "mailto"].contains(url.scheme ?? "") { UIApplication.shared.open(url) }
                decisionHandler(.cancel)
            }
        }
        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
            if let url = navigationAction.request.url, address.contains(url) { webView.load(navigationAction.request) }
            return nil
        }
        func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
            decisionHandler(navigationResponse.canShowMIMEType ? .allow : .download)
        }
        func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) { download.delegate = self }
        func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) { download.delegate = self }
        private var downloadedFile: URL?
        func download(_ download: WKDownload, decideDestinationUsing response: URLResponse, suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
            let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                let filename = URL(fileURLWithPath: suggestedFilename).lastPathComponent
                let file = directory.appendingPathComponent(filename.isEmpty ? "Lumi-original" : filename)
                downloadedFile = file; completionHandler(file)
            } catch { model.error = "Не удалось сохранить файл на iPhone."; completionHandler(nil) }
        }
        func downloadDidFinish(_ download: WKDownload) {
            guard let file = downloadedFile, let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
                  var controller = scene.windows.first(where: \.isKeyWindow)?.rootViewController else { return }
            while let presented = controller.presentedViewController { controller = presented }
            let share = UIActivityViewController(activityItems: [file], applicationActivities: nil)
            share.popoverPresentationController?.sourceView = controller.view
            share.popoverPresentationController?.sourceRect = CGRect(x: controller.view.bounds.midX, y: controller.view.bounds.midY, width: 1, height: 1)
            share.completionWithItemsHandler = { _, _, _, _ in try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
            controller.present(share, animated: true)
        }
        func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) { model.error = "Не удалось скачать оригинал. Проверь подключение." }
        private var presenter: UIViewController? {
            guard let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
                  var controller = scene.windows.first(where: \.isKeyWindow)?.rootViewController else { return nil }
            while let next = controller.presentedViewController { controller = next }
            return controller is UIAlertController ? nil : controller
        }
        func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
            guard let url = frame.request.url, address.contains(url), let presenter else { completionHandler(); return }
            let alert = UIAlertController(title: "Lumi", message: message, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "Понятно", style: .default) { _ in completionHandler() })
            presenter.present(alert, animated: true)
        }
        func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
            guard let url = frame.request.url, address.contains(url), let presenter else { completionHandler(false); return }
            let alert = UIAlertController(title: "Lumi", message: message, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "Отмена", style: .cancel) { _ in completionHandler(false) })
            alert.addAction(UIAlertAction(title: "Продолжить", style: .default) { _ in completionHandler(true) })
            presenter.present(alert, animated: true)
        }
        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            guard (error as NSError).code != NSURLErrorCancelled else { return }
            let html = "<html><meta name='viewport' content='width=device-width,initial-scale=1'><body style='font:18px -apple-system;padding:36px;color:#777'><h2>Lumi недоступна</h2><p>Проверь сеть и адрес сервера.</p><a href='\(address.url.absoluteString)'>Повторить подключение</a></body></html>"
            webView.loadHTMLString(html, baseURL: address.url)
        }
    }
}
