//
//  WebAuthSession.swift
//
//  Native iOS `ASWebAuthenticationSession` launcher (iOS equivalent of Android Chrome Custom Tabs
//  for Elegoo FAC Google OAuth and Bambu Lab / MakerWorld Google OAuth) + reusable Google sign-in
//  button & divider matching Android's `ConnectSheet.kt` and `BrowseScreen.kt`.
//

import AuthenticationServices
import SwiftUI
import UIKit

enum WebAuthSessionError: LocalizedError {
    case cancelled
    case failed(String)

    var errorDescription: String? {
        switch self {
        case .cancelled: nil
        case .failed(let msg): msg
        }
    }
}

@MainActor
final class WebAuthSession: NSObject, ASWebAuthenticationPresentationContextProviding {
    private static var activeHolder: WebAuthSession?
    private var session: ASWebAuthenticationSession?

    static func authenticate(url: URL, callbackURLScheme: String) async throws -> URL {
        let holder = WebAuthSession()
        activeHolder = holder
        defer {
            holder.session = nil
            if activeHolder === holder { activeHolder = nil }
        }
        return try await holder.run(url: url, callbackURLScheme: callbackURLScheme)
    }

    private func run(url: URL, callbackURLScheme: String) async throws -> URL {
        try await withCheckedThrowingContinuation { cont in
            let auth = ASWebAuthenticationSession(
                url: url,
                callbackURLScheme: callbackURLScheme
            ) { callbackURL, error in
                if let callbackURL {
                    cont.resume(returning: callbackURL)
                } else if let nsErr = error as NSError?,
                          nsErr.domain == ASWebAuthenticationSessionErrorDomain,
                          nsErr.code == ASWebAuthenticationSessionError.canceledLogin.rawValue
                {
                    cont.resume(throwing: WebAuthSessionError.cancelled)
                } else {
                    cont.resume(throwing: WebAuthSessionError.failed(error?.localizedDescription ?? String(localized: "Sign-in was cancelled.")))
                }
            }
            auth.presentationContextProvider = self
            // Share Safari cookies so the user's Google account is already available.
            auth.prefersEphemeralWebBrowserSession = false
            self.session = auth
            if !auth.start() {
                cont.resume(throwing: WebAuthSessionError.failed(String(localized: "Unable to open sign-in browser.")))
            }
        }
    }

    func presentationAnchor(for _: ASWebAuthenticationSession) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let active = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        if let key = active?.windows.first(where: \.isKeyWindow) ?? active?.windows.first {
            return key
        }
        return ASPresentationAnchor()
    }
}

// MARK: - Reusable Google Sign-In Button & Divider (`ConnectSheet.kt:642`, `BrowseScreen.kt:1878`)

struct GoogleSignInButton: View {
    var title: String = String(localized: "Sign in with Google")
    var loading: Bool = false
    var enabled: Bool = true
    var height: CGFloat = 50
    let action: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                if loading {
                    ProgressView()
                        .controlSize(.small)
                } else {
                    GoogleGMark()
                        .frame(width: 20, height: 20)
                }
                Text(loading ? String(localized: "Signing in…") : title)
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(colors.onSurface)
            }
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: 16, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .circular)
                    .strokeBorder(colors.outline.opacity(0.65), lineWidth: 1)
            )
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .circular))
            .opacity(enabled ? 1.0 : 0.55)
        }
        .buttonStyle(.plain)
        .disabled(!enabled || loading)
    }
}

struct GoogleOrDivider: View {
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(spacing: 8) {
            Rectangle()
                .fill(colors.outlineVariant)
                .frame(height: 1)
            Text("or")
                .font(.system(size: 12))
                .foregroundStyle(colors.onSurfaceVariant)
            Rectangle()
                .fill(colors.outlineVariant)
                .frame(height: 1)
        }
        .frame(maxWidth: .infinity)
    }
}

/// Crisp 4-colour Google "G" mark drawn natively with vector paths (no asset catalog dependency).
private struct GoogleGMark: View {
    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height
            let center = CGPoint(x: w / 2, y: h / 2)
            let stroke = min(w, h) * 0.21
            let radius = (min(w, h) - stroke) / 2

            func arc(startDeg: Double, endDeg: Double, color: Color) {
                var p = Path()
                p.addArc(
                    center: center,
                    radius: radius,
                    startAngle: .degrees(startDeg),
                    endAngle: .degrees(endDeg),
                    clockwise: false
                )
                ctx.stroke(p, with: .color(color), style: StrokeStyle(lineWidth: stroke, lineCap: .butt))
            }

            // Red (top-left to top-right)
            arc(startDeg: 215, endDeg: 320, color: Color(argb: 0xFFEA4335))
            // Yellow (left)
            arc(startDeg: 145, endDeg: 218, color: Color(argb: 0xFFFBBC05))
            // Green (bottom)
            arc(startDeg: 40, endDeg: 148, color: Color(argb: 0xFF34A853))
            // Blue (right arc)
            arc(startDeg: -5, endDeg: 44, color: Color(argb: 0xFF4285F4))

            // Horizontal blue crossbar of the "G"
            let barRect = CGRect(
                x: center.x,
                y: center.y - stroke * 0.48,
                width: radius + stroke * 0.45,
                height: stroke * 0.96
            )
            ctx.fill(Path(barRect), with: .color(Color(argb: 0xFF4285F4)))
        }
    }
}
