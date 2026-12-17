import XCTest

/// Vikey Voice's relay contract (server/voice/README.md): headers, the usage body / event, the quota errors.
final class VoiceRelayTests: XCTestCase {
    func testRequestHeaders() {
        let free = VoiceRelay.Credential(jws: "a.b.c", install: "5F0C1A2E-8B7D-4C3F-9A1E-2D4B6C8E0F13", subscription: false)
        let ws = VoiceRelay.request("v1/realtime", free, websocket: true)
        XCTAssertEqual(ws.url?.absoluteString, "wss://voice.vikey.app/v1/realtime")
        XCTAssertEqual(ws.value(forHTTPHeaderField: "Authorization"), "Bearer a.b.c")
        XCTAssertEqual(ws.value(forHTTPHeaderField: "X-Vikey-Install"), "5F0C1A2E-8B7D-4C3F-9A1E-2D4B6C8E0F13")

        let sub = VoiceRelay.Credential(jws: "x.y.z", install: nil, subscription: true)
        let get = VoiceRelay.request("v1/usage", sub)
        XCTAssertEqual(get.url?.absoluteString, "https://voice.vikey.app/v1/usage")
        XCTAssertNil(get.value(forHTTPHeaderField: "X-Vikey-Install"))
    }

    func testUsageBody() {
        let body = #"{"plan":"monthly","used_seconds":754.5,"limit_seconds":12000,"period_ends":"2027-01-16T02:00:00.000Z"}"#
        let u = VoiceRelay.usage(Data(body.utf8))
        XCTAssertEqual(u?.plan, "monthly")
        XCTAssertEqual(u?.minutesLimit, 200)
        XCTAssertEqual(u?.minutesLeft, 187)   // (12000 - 754.5) / 60 = 187.4
        XCTAssertEqual(u?.periodEnds, ISO8601DateFormatter().date(from: "2027-01-16T02:00:00Z"))

        let free = VoiceRelay.usage(Data(#"{"plan":"free","used_seconds":1900,"limit_seconds":1800,"period_ends":null}"#.utf8))
        XCTAssertEqual(free?.minutesLeft, 0)   // over the limit (sessions running at once): never negative
        XCTAssertNil(free?.periodEnds)
        XCTAssertNil(VoiceRelay.usage(Data(#"{"error":"unauthorized"}"#.utf8)))
    }

    func testRelayEvents() {
        let e = Dictation.event(#"{"type":"vikey.usage","plan":"free","used_seconds":60,"limit_seconds":1800,"period_ends":null}"#)
        XCTAssertEqual(e, .usage(VoiceRelay.Usage(plan: "free", used: 60, limit: 1800, periodEnds: nil)))
        XCTAssertEqual(Dictation.event(#"{"type":"error","error":{"code":"vikey_quota","message":"No minutes left"}}"#),
                       .error(code: "vikey_quota", message: "No minutes left"))
    }
}
