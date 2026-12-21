//
//  MakerWorldWebView.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/MakerWorldWebView.kt`.
//  In-app `WKWebView` for MakerWorld / Bambu Lab sign-in (`https://bambulab.com/en/sign-in` with
//  the Bambu Studio `wx` bridge, loopback `ASWebAuthenticationSession` third-party OAuth handoff,
//  ticket exchange, and `localStorage`/cookie session polling) and MakerLab Parametric Model Maker
//  fallback (extracting `__NEXT_DATA__` OpenSCAD source and hooking `scad/modelv2` generation results).
//

import SliceKit
import SwiftUI
import UIKit
import WebKit

struct MakerWorldWebViewScreen: View {
    let url: URL
    let title: String
    var bannerHint: String? = nil
    var signInMode: Bool = false
    var customizer: MakerworldCustomizer? = nil
    var parametricInfo: ParametricInfo? = nil
    var accessToken: String = ""
    var tokenPayload: (() async -> String?)? = nil
    var onCookies: (String) -> Void = { _ in }
    var onWebSession: (_ accessToken: String, _ refreshToken: String, _ uid: String) -> Void = { _, _, _ in }
    var onHarvestedScad: (String) -> Void = { _ in }
    var onHarvestedPayload: (String) -> Void = { _ in }
    var onLoadGeneratedModel: (String) -> Void = { _ in }
    var onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var loadingProgress: Double = 0
    @State private var capturedJob: MakerworldRenderJob? = nil
    @State private var downloadingResult = false
    @State private var statusMessage: String? = nil
    @State private var errorMessage: String? = nil

    var body: some View {
        VStack(spacing: 0) {
            // Top bar
            HStack(spacing: 10) {
                Button(action: onDismiss) {
                    Image(systemName: "chevron.left")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                        .frame(width: 36, height: 36)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Back")

                Text(title)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)

                Button("Done", action: onDismiss)
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
            }
            .padding(.horizontal, Space.md)
            .padding(.vertical, 8)
            .background(colors.surface)

            if loadingProgress > 0 && loadingProgress < 1.0 {
                ProgressView(value: loadingProgress)
                    .tint(colors.primary)
            }

            if let err = errorMessage, !err.isEmpty {
                Text(err)
                    .font(.system(size: 12))
                    .foregroundStyle(colors.error)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Space.md)
                    .padding(.vertical, 8)
                    .background(colors.errorContainer.opacity(0.4))
            } else if let status = statusMessage, !status.isEmpty {
                Text(status)
                    .font(.system(size: 12))
                    .foregroundStyle(colors.primary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Space.md)
                    .padding(.vertical, 8)
                    .background(colors.surfaceVariant.opacity(0.65))
            } else if let hint = bannerHint, !hint.isEmpty {
                Text(hint)
                    .font(.system(size: 12))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Space.md)
                    .padding(.vertical, 8)
                    .background(colors.surfaceVariant.opacity(0.65))
            }

            MakerWorldWKRepresentable(
                url: url,
                signInMode: signInMode,
                accessToken: accessToken,
                tokenPayload: tokenPayload,
                onProgress: { loadingProgress = $0 },
                onStatus: { statusMessage = $0 },
                onError: { errorMessage = $0 },
                onCookies: onCookies,
                onWebSession: onWebSession,
                onHarvestedScad: onHarvestedScad,
                onHarvestedPayload: onHarvestedPayload,
                onPmmResult: { json in
                    if let job = MakerworldCustomizer.parseJobFromJSONString(json) {
                        capturedJob = job
                    }
                }
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let job = capturedJob, let customizer {
                VStack(spacing: 0) {
                    Divider()
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Custom model ready")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(colors.onSurface)
                            Text("Load directly into SlicePilot to slice & print")
                                .font(.system(size: 12))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        Spacer()
                        BrandButton(
                            text: downloadingResult ? String(localized: "Loading…") : String(localized: "Load model"),
                            onClick: {
                                guard !downloadingResult else { return }
                                downloadingResult = true
                                errorMessage = nil
                                let stem = parametricInfo?.modelName ?? title
                                Task {
                                    do {
                                        let localURL = try await customizer.downloadResult(job: job, stem: stem)
                                        await MainActor.run {
                                            downloadingResult = false
                                            onLoadGeneratedModel(localURL.path)
                                        }
                                    } catch {
                                        await MainActor.run {
                                            downloadingResult = false
                                            errorMessage = error.localizedDescription
                                        }
                                    }
                                }
                            },
                            role: .Primary,
                            loading: downloadingResult,
                            height: ButtonSize.Small
                        )
                    }
                    .padding(.horizontal, Space.md)
                    .padding(.vertical, 10)
                    .background(colors.surface)
                }
            }
        }
        .background(colors.background)
    }
}

// MARK: - Trusted Origin Policy (MakerWorldWebView.kt:208)

private enum MakerWorldOriginPolicy {
    private static let trustedDomains = [
        "makerworld.com",
        "bambulab.com",
        "makerworld.com.cn",
        "bambulab.cn",
    ]

    static func trustedOrigin(of url: URL?) -> String? {
        guard let url,
              let scheme = url.scheme?.lowercased(), scheme == "https",
              url.user == nil, url.password == nil,
              url.port == nil || url.port == 443,
              let host = url.host?.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: ".")),
              !host.isEmpty
        else { return nil }
        let trusted = trustedDomains.contains { domain in
            host == domain || host.hasSuffix(".\(domain)")
        }
        return trusted ? "https://\(host)" : nil
    }

    static func isTrusted(_ url: URL?) -> Bool {
        trustedOrigin(of: url) != nil
    }

    static func isSafeExternalHTTP(_ url: URL?) -> Bool {
        guard let url, let scheme = url.scheme?.lowercased() else { return false }
        return (scheme == "https" || scheme == "http") && (url.host?.isEmpty == false)
    }
}

// MARK: - WKWebView Representable + JS Hooks

private struct MakerWorldWKRepresentable: UIViewRepresentable {
    let url: URL
    let signInMode: Bool
    let accessToken: String
    let tokenPayload: (() async -> String?)?
    let onProgress: (Double) -> Void
    let onStatus: (String?) -> Void
    let onError: (String?) -> Void
    let onCookies: (String) -> Void
    let onWebSession: (String, String, String) -> Void
    let onHarvestedScad: (String) -> Void
    let onHarvestedPayload: (String) -> Void
    let onPmmResult: (String) -> Void

    private static let spHandlerName = "slicepilotBridge"
    private static let wxHandlerName = "wx"

    private static let slicerBridgeShimJS = """
    (function () {
      try {
        if (!window.webkit || !window.webkit.messageHandlers || !window.webkit.messageHandlers.wx) return;
        var forward = function (msg) {
          try {
            window.webkit.messageHandlers.wx.postMessage(typeof msg === 'string' ? msg : JSON.stringify(msg));
          } catch (e) {}
        };
        if (!window.wx) window.wx = { postMessage: forward };
        if (!window.chrome) window.chrome = {};
        if (!window.chrome.webview) window.chrome.webview = { postMessage: forward };
      } catch (e) {}
    })();
    """

    private static let hookJS = """
    try {
      if (!window.__slicepilotHooked) {
        window.__slicepilotHooked = true;
        var postSP = function (obj) {
          try {
            if (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.slicepilotBridge) {
              window.webkit.messageHandlers.slicepilotBridge.postMessage(JSON.stringify(obj));
            }
          } catch (e) {}
        };
        var noteReq = function (url, body) {
          try {
            var u = String(url || '');
            if (/modelv2/.test(u) && body) {
              postSP({ command: 'pmm_request', body: String(body) });
            }
          } catch (e) {}
        };
        var noteResp = function (url, text) {
          try {
            var u = String(url || '');
            if (!/modelv2/.test(u) || !text) return;
            if (text.indexOf('"success"') >= 0 && (text.indexOf('stlUrl') >= 0 || text.indexOf('objUrl') >= 0)) {
              postSP({ command: 'pmm_result', body: String(text) });
            }
          } catch (e) {}
        };
        if (window.fetch) {
          var origFetch = window.fetch;
          window.fetch = function (input, init) {
            var url = typeof input === 'string' ? input : (input && input.url) || '';
            if (init && init.body) noteReq(url, init.body);
            return origFetch.apply(this, arguments).then(function (resp) {
              try {
                if (/modelv2/.test(url)) {
                  resp.clone().text().then(function (t) { noteResp(url, t); }).catch(function () {});
                }
              } catch (e) {}
              return resp;
            });
          };
        }
        var origOpen = XMLHttpRequest.prototype.open;
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.open = function (method, url) {
          this.__spUrl = url;
          return origOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.send = function (body) {
          noteReq(this.__spUrl, body);
          var self = this;
          this.addEventListener('load', function () {
            try { noteResp(self.__spUrl, self.responseText); } catch (e) {}
          });
          return origSend.apply(this, arguments);
        };
      }
    } catch (e) {}
    """

    private static let readSessionJS = """
    (function () {
      try {
        var uid = '';
        try { uid = JSON.parse(localStorage.getItem('bbl-app-user-profile') || '{}').uidStr || ''; } catch (e) {}
        var access = localStorage.getItem('bbl-app-access-token') || '';
        var refresh = localStorage.getItem('bbl-app-refresh-token') || '';
        return JSON.stringify({ access: access, refresh: refresh, uid: uid });
      } catch (e) { return ''; }
    })();
    """

    private static let extractSourceJS = """
    (function () {
      var hits = [];
      function scan(o, depth) {
        if (!o || depth > 7) return;
        var keys = Object.keys(o);
        for (var i = 0; i < keys.length; i++) {
          var k = keys[i], v = o[k];
          if (typeof v === 'string' && v.length > 200 &&
              (k === 'protectedScadContent' || k === 'scadContent' || k === 'code' ||
               (v.indexOf('/* [') >= 0 && v.indexOf('=') > 0))) hits.push(v);
          else if (v && typeof v === 'object') scan(v, depth + 1);
        }
      }
      try {
        var el = document.getElementById('__NEXT_DATA__');
        if (el) scan(JSON.parse(el.textContent), 0);
      } catch (e) {}
      if (!hits.length) return '';
      hits.sort(function (a, b) { return b.length - a.length; });
      return hits[0];
    })();
    """

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .default()
        cfg.allowsInlineMediaPlayback = true
        if signInMode {
            // Bambu Studio's slicer UA token unlocks get_localhost_url + thirdparty_login +
            // user_ticket_login on bambulab.com/en/sign-in.
            cfg.applicationNameForUserAgent = BambuSocialLogin.slicerUserAgentToken
        } else {
            // BBL-App enables MakerWorld's mobile customizer token bridge.
            let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1"
            cfg.applicationNameForUserAgent = "BBL-App/\(build) SlicePilot"
        }

        let ucc = WKUserContentController()
        ucc.add(context.coordinator, name: Self.spHandlerName)
        ucc.add(context.coordinator, name: Self.wxHandlerName)
        if signInMode {
            ucc.addUserScript(WKUserScript(source: Self.slicerBridgeShimJS, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        } else {
            ucc.addUserScript(WKUserScript(source: Self.hookJS, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        }
        cfg.userContentController = ucc

        let webView = WKWebView(frame: .zero, configuration: cfg)
        webView.navigationDelegate = context.coordinator
        webView.allowsBackForwardNavigationGestures = true
        context.coordinator.attach(webView)
        if MakerWorldOriginPolicy.isTrusted(url) {
            if !signInMode, !accessToken.isEmpty,
               let cookie = HTTPCookie(properties: [
                   .domain: ".makerworld.com",
                   .path: "/",
                   .name: "token",
                   .value: accessToken,
                   .secure: "TRUE",
               ])
            {
                let targetURL = url
                webView.configuration.websiteDataStore.httpCookieStore.setCookie(cookie) { [weak webView] in
                    Task { @MainActor in
                        _ = webView?.load(URLRequest(url: targetURL))
                    }
                }
            } else {
                webView.load(URLRequest(url: url))
            }
        }
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {
        context.coordinator.parent = self
    }

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: spHandlerName)
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: wxHandlerName)
        coordinator.teardown()
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate, WKScriptMessageHandler {
        var parent: MakerWorldWKRepresentable
        private weak var webView: WKWebView?
        private var progressObs: NSKeyValueObservation?
        private var pollTask: Task<Void, Never>?
        private var loopbackServer: BambuLoopbackServer?
        private var lastAccessToken = ""
        private var initialCookieToken: String? = nil
        private var didCaptureInitialCookie = false

        init(_ parent: MakerWorldWKRepresentable) {
            self.parent = parent
        }

        func attach(_ webView: WKWebView) {
            self.webView = webView
            if parent.signInMode {
                webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                    let existing = cookies.first {
                        ($0.domain.localizedCaseInsensitiveContains("makerworld")
                            || $0.domain.localizedCaseInsensitiveContains("bambulab"))
                            && $0.name == "token"
                    }?.value.trimmingCharacters(in: .whitespacesAndNewlines)
                    Task { @MainActor in
                        self?.initialCookieToken = existing
                        self?.didCaptureInitialCookie = true
                    }
                }
            }
            progressObs = webView.observe(\.estimatedProgress, options: [.new]) { [weak self] wv, _ in
                let p = wv.estimatedProgress
                Task { @MainActor in
                    self?.parent.onProgress(p)
                }
            }
            // Poll session tokens periodically so client-side SPA sign-in completions on
            // bambulab.com/en/sign-in (including after CAPTCHA/2FA) are captured immediately.
            pollTask = Task { [weak self] in
                for _ in 0..<120 {
                    try? await Task.sleep(for: .seconds(2))
                    guard !Task.isCancelled, let self, let wv = self.webView else { break }
                    if MakerWorldOriginPolicy.isTrusted(wv.url) {
                        self.harvestCookiesAndSession(wv)
                        if !self.parent.signInMode {
                            self.harvestScadSource(wv)
                        }
                    }
                }
            }
        }

        func teardown() {
            progressObs?.invalidate()
            progressObs = nil
            pollTask?.cancel()
            pollTask = nil
            loopbackServer?.close()
            loopbackServer = nil
        }

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping @MainActor @Sendable (WKNavigationActionPolicy) -> Void
        ) {
            guard navigationAction.targetFrame?.isMainFrame != false else {
                decisionHandler(.allow)
                return
            }
            guard let target = navigationAction.request.url else {
                decisionHandler(.cancel)
                return
            }
            if MakerWorldOriginPolicy.isTrusted(target) {
                decisionHandler(.allow)
                return
            }
            // Keep Cloudflare challenge frames / same-page redirects working while routing
            // third-party OAuth providers (Google/Apple/Facebook) to ASWebAuthenticationSession.
            if let host = target.host?.lowercased(), host.contains("cloudflare") || host.contains("challenges.cloudflare.com") {
                decisionHandler(.allow)
                return
            }
            if MakerWorldOriginPolicy.isSafeExternalHTTP(target) {
                if parent.signInMode {
                    launchThirdPartySignIn(jumpURLString: target.absoluteString)
                } else {
                    UIApplication.shared.open(target)
                }
            }
            decisionHandler(.cancel)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            if parent.signInMode, MakerWorldOriginPolicy.isTrusted(webView.url) {
                webView.evaluateJavaScript(MakerWorldWKRepresentable.slicerBridgeShimJS, completionHandler: nil)
            }
            harvestCookiesAndSession(webView)
            if !parent.signInMode {
                harvestScadSource(webView)
            }
        }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            let obj: [String: Any]
            if let dict = message.body as? [String: Any] {
                obj = dict
            } else if let text = message.body as? String,
                      let data = text.data(using: .utf8),
                      let parsed = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            {
                obj = parsed
            } else {
                return
            }
            guard let cmd = obj["command"] as? String else { return }

            if message.name == MakerWorldWKRepresentable.spHandlerName {
                if let body = obj["body"] as? String {
                    if cmd == "pmm_request" {
                        parent.onHarvestedPayload(body)
                    } else if cmd == "pmm_result" {
                        parent.onPmmResult(body)
                    }
                }
                return
            }

            // Slicer `wx` bridge: enforce trusted MakerWorld / Bambu Lab origin.
            guard let wv = webView,
                  let verifiedOrigin = MakerWorldOriginPolicy.trustedOrigin(of: wv.url)
            else { return }
            handleWxCommand(wv: wv, verifiedOrigin: verifiedOrigin, command: cmd, obj: obj)
        }

        private func postToOrigin(_ wv: WKWebView, origin: String, jsonObject: [String: Any], asString: Bool) {
            guard let data = try? JSONSerialization.data(withJSONObject: jsonObject),
                  let json = String(data: data, encoding: .utf8),
                  let originData = try? JSONSerialization.data(withJSONObject: [origin]),
                  let originArr = String(data: originData, encoding: .utf8)
            else { return }
            // Extract JSON-quoted origin string safely from single-element array.
            let quotedOrigin = String(originArr.dropFirst().dropLast())
            let payloadExpr: String
            if asString,
               let strData = try? JSONSerialization.data(withJSONObject: [json]),
               let strArr = String(data: strData, encoding: .utf8)
            {
                payloadExpr = String(strArr.dropFirst().dropLast())
            } else {
                payloadExpr = json
            }
            wv.evaluateJavaScript("window.postMessage(\(payloadExpr), \(quotedOrigin))", completionHandler: nil)
        }

        private func ensureLoopbackServer() throws -> BambuLoopbackServer {
            if let existing = loopbackServer { return existing }
            let server = try BambuLoopbackServer()
            loopbackServer = server
            return server
        }

        private func handleWxCommand(wv: WKWebView, verifiedOrigin: String, command: String, obj: [String: Any]) {
            switch command {
            case "getSupportedCommands":
                var reply: [String: Any] = [
                    "response": [
                        "getSupportedCommands",
                        "request_user_token_from_app",
                        "get_localhost_url",
                        "thirdparty_login",
                        "user_ticket_login",
                        "user_login",
                    ],
                ]
                if let seq = obj["sequence_id"] { reply["sequence_id"] = seq }
                postToOrigin(wv, origin: verifiedOrigin, jsonObject: reply, asString: true)

            case "request_user_token_from_app":
                guard let provider = parent.tokenPayload else { return }
                let seq = obj["sequence_id"]
                Task { @MainActor in
                    guard let raw = await provider(),
                          !raw.isEmpty,
                          let data = raw.data(using: .utf8),
                          let payloadObj = try? JSONSerialization.jsonObject(with: data)
                    else { return }
                    var reply: [String: Any] = ["response": payloadObj]
                    if let seq { reply["sequence_id"] = seq }
                    self.postToOrigin(wv, origin: verifiedOrigin, jsonObject: reply, asString: true)
                }

            case "get_localhost_url":
                guard let server = try? ensureLoopbackServer() else { return }
                var reply: [String: Any] = [
                    "command": "get_localhost_url",
                    "response": [
                        "base_url": server.baseURL,
                        "result": "success",
                    ],
                ]
                if let seq = obj["sequence_id"] { reply["sequence_id"] = seq }
                postToOrigin(wv, origin: verifiedOrigin, jsonObject: reply, asString: false)

            case "thirdparty_login":
                guard let data = obj["data"] as? [String: Any],
                      let urlStr = data["url"] as? String,
                      MakerWorldOriginPolicy.isSafeExternalHTTP(URL(string: urlStr))
                else { return }
                launchThirdPartySignIn(jumpURLString: urlStr)

            case "user_ticket_login":
                guard let data = obj["data"] as? [String: Any],
                      let ticket = data["ticket"] as? String,
                      !ticket.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                else { return }
                finishTicketSignIn(ticket)

            case "user_login":
                guard let data = obj["data"] as? [String: Any] else { return }
                let access = ((data["token"] as? String) ?? (data["access_token"] as? String) ?? "")
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                guard !access.isEmpty else { return }
                let refresh = (data["refresh_token"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let userObj = data["user"] as? [String: Any]
                let uid = ((userObj?["uid"] as? String) ?? (data["uid"] as? String) ?? "")
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                deliverSession(access: access, refresh: refresh, uid: uid)

            case "new_webpage":
                if let data = obj["data"] as? [String: Any],
                   let urlStr = data["url"] as? String,
                   let ext = URL(string: urlStr),
                   MakerWorldOriginPolicy.isSafeExternalHTTP(ext)
                {
                    UIApplication.shared.open(ext)
                }

            default:
                break
            }
        }

        private func launchThirdPartySignIn(jumpURLString: String) {
            Task { @MainActor in
                let server: BambuLoopbackServer
                do {
                    server = try self.ensureLoopbackServer()
                } catch {
                    self.parent.onError(String(localized: "Could not start local sign-in callback listener."))
                    return
                }
                let rewritten = BambuSocialLogin.rewriteLoopbackURL(jumpURLString, port: server.port)
                guard let startURL = URL(string: rewritten) else {
                    self.parent.onError(String(localized: "Invalid third-party sign-in URL."))
                    return
                }
                self.parent.onError(nil)
                self.parent.onStatus(String(localized: "Finish sign-in in your browser…"))
                do {
                    _ = try await WebAuthSession.authenticate(
                        url: startURL,
                        callbackURLScheme: BambuSocialLogin.appCallbackScheme
                    )
                    var captured = server.latestResult()
                    for _ in 0..<10 where captured == nil {
                        try? await Task.sleep(for: .milliseconds(50))
                        captured = server.latestResult()
                    }
                    self.loopbackServer?.close()
                    self.loopbackServer = nil
                    guard let result = captured else {
                        self.parent.onStatus(nil)
                        self.parent.onError(String(localized: "Sign-in didn't return a session. Please try again."))
                        return
                    }
                    switch result {
                    case .ticket(let ticket):
                        self.finishTicketSignIn(ticket)
                    case .directToken(let access, let refresh):
                        self.finishDirectTokenSignIn(access: access, refresh: refresh)
                    case .error(let msg):
                        self.parent.onStatus(nil)
                        self.parent.onError(msg)
                    }
                } catch WebAuthSessionError.cancelled {
                    self.parent.onStatus(nil)
                } catch {
                    self.parent.onStatus(nil)
                    self.parent.onError(error.localizedDescription)
                }
            }
        }

        private func finishTicketSignIn(_ ticket: String) {
            parent.onError(nil)
            parent.onStatus(String(localized: "Completing MakerWorld sign-in…"))
            Task {
                do {
                    let session = try await BambuSocialLogin.exchangeTicket(ticket)
                    await MainActor.run {
                        self.parent.onStatus(nil)
                        self.deliverSession(access: session.accessToken, refresh: session.refreshToken, uid: session.uid)
                    }
                } catch {
                    await MainActor.run {
                        self.parent.onStatus(nil)
                        self.parent.onError(error.localizedDescription)
                    }
                }
            }
        }

        private func finishDirectTokenSignIn(access: String, refresh: String) {
            parent.onError(nil)
            parent.onStatus(String(localized: "Completing MakerWorld sign-in…"))
            Task {
                let uid = await BambuSocialLogin.fetchProfileUid(accessToken: access)
                await MainActor.run {
                    self.parent.onStatus(nil)
                    self.deliverSession(access: access, refresh: refresh, uid: uid)
                }
            }
        }

        private func deliverSession(access: String, refresh: String, uid: String) {
            guard !access.isEmpty, access != lastAccessToken else { return }
            lastAccessToken = access
            parent.onWebSession(access, refresh, uid)
        }

        private func harvestCookiesAndSession(_ webView: WKWebView) {
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                let mwCookies = cookies.filter {
                    $0.domain.localizedCaseInsensitiveContains("makerworld")
                        || $0.domain.localizedCaseInsensitiveContains("bambulab")
                }
                let header = mwCookies.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
                let tokenCookie = mwCookies.first {
                    $0.name == "token" && !$0.value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                }?.value.trimmingCharacters(in: .whitespacesAndNewlines)

                Task { @MainActor in
                    guard let self else { return }
                    if !header.isEmpty {
                        self.parent.onCookies(header)
                    }
                    if self.parent.signInMode,
                       self.didCaptureInitialCookie,
                       let tok = tokenCookie,
                       !tok.isEmpty,
                       tok != self.initialCookieToken,
                       tok != self.lastAccessToken
                    {
                        let uid = await BambuSocialLogin.fetchProfileUid(accessToken: tok)
                        if !uid.isEmpty {
                            self.deliverSession(access: tok, refresh: "", uid: uid)
                        }
                    }
                }
            }
            webView.evaluateJavaScript(MakerWorldWKRepresentable.readSessionJS) { [weak self] result, _ in
                guard let self,
                      let raw = result as? String, !raw.isEmpty,
                      let data = raw.data(using: .utf8),
                      let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
                else { return }
                let access = (obj["access"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let refresh = (obj["refresh"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let uid = (obj["uid"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                if !access.isEmpty {
                    self.deliverSession(access: access, refresh: refresh, uid: uid)
                }
            }
        }

        private func harvestScadSource(_ webView: WKWebView) {
            webView.evaluateJavaScript(MakerWorldWKRepresentable.extractSourceJS) { [weak self] result, _ in
                guard let scad = result as? String, scad.count > 100 else { return }
                self?.parent.onHarvestedScad(scad)
            }
        }
    }
}
