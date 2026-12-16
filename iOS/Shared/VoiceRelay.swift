import Foundation

/// Vikey Voice: voice typing through Vikey's relay (voice.vikey.app, server/voice in this repo) for people without
/// their own OpenAI key. The relay checks an App Store transaction signed by Apple (a Vikey Voice subscription, or the
/// app itself for the free minutes), meters the minutes, and passes the audio to OpenAI with Vikey's key.
enum VoiceRelay {
    static var base: URL {
        #if DEBUG   // a Debug build can use the relay run locally (server/voice/test/e2e/serve.ts): -VoiceRelayBase <url>
        if let s = UserDefaults.standard.string(forKey: "VoiceRelayBase"), let u = URL(string: s) { return u }
        #endif
        return URL(string: "https://voice.vikey.app")!
    }
    /// The App Store subscription group "Vikey Voice" and its plans, cheapest first.
    static let group = "22711704"
    static let products = ["com.devuap.vikey.ios.voice.weekly", "com.devuap.vikey.ios.voice.monthly",
                           "com.devuap.vikey.ios.voice.yearly"]

    /// What the relay checks: a JWS signed by Apple, and for the free minutes the device's
    /// `AppStore.deviceVerificationID` (the free plan is bound to the device).
    struct Credential: Equatable {
        var jws: String
        var install: String?
        var subscription: Bool
    }

    /// `GET /v1/usage`, or the realtime WebSocket (`websocket`), with the relay's headers.
    static func request(_ path: String, _ c: Credential, websocket: Bool = false) -> URLRequest {
        var u = URLComponents(url: base.appendingPathComponent(path), resolvingAgainstBaseURL: false)!
        if websocket { u.scheme = u.scheme == "http" ? "ws" : "wss" }
        var r = URLRequest(url: u.url!)
        r.setValue("Bearer \(c.jws)", forHTTPHeaderField: "Authorization")
        if let i = c.install { r.setValue(i, forHTTPHeaderField: "X-Vikey-Install") }
        return r
    }

    /// Minutes used and allowed in the current period.
    struct Usage: Equatable {
        /// weekly, monthly, yearly, sandbox (TestFlight) or free.
        var plan: String
        var used: Double
        var limit: Double
        /// When the minutes start over (nil: the free minutes never do).
        var periodEnds: Date?
        var minutesLeft: Int { Int(max(0, limit - used) / 60) }
        var minutesLimit: Int { Int(limit / 60) }
    }

    /// The relay's usage: the body of `GET /v1/usage`, or its `vikey.usage` event (same fields plus `type`).
    static func usage(_ o: [String: Any]) -> Usage? {
        guard let plan = o["plan"] as? String, let used = (o["used_seconds"] as? NSNumber)?.doubleValue,
              let limit = (o["limit_seconds"] as? NSNumber)?.doubleValue else { return nil }
        var ends: Date?
        if let s = o["period_ends"] as? String {
            let f = ISO8601DateFormatter()
            f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
            ends = f.date(from: s) ?? ISO8601DateFormatter().date(from: s)
        }
        return Usage(plan: plan, used: used, limit: limit, periodEnds: ends)
    }

    static func usage(_ data: Data) -> Usage? {
        ((try? JSONSerialization.jsonObject(with: data)) as? [String: Any]).flatMap { usage($0) }
    }
}
