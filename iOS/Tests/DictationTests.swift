import XCTest
import UIKit

/// Voice input (Shared/Dictation.swift, Keyboard/KeyboardDictation.swift): OpenAI's events, the state file, and the
/// keyboard's side of the conversation with the app, with the Darwin posts and the state file faked.
final class DictationTests: XCTestCase {
    override func setUp() {
        super.setUp()
        UserDefaults.standard.removeObject(forKey: "dictationInserted")
        UserDefaults.standard.removeObject(forKey: "dictationOrigin")
        UserDefaults.standard.removeObject(forKey: "dictationAsked")
    }

    // MARK: OpenAI's server events (the Realtime API's transcription session; examples from OpenAI's guide)

    func testEvents() {
        XCTAssertEqual(Dictation.event(#"{"type":"session.updated","session":{"type":"transcription"}}"#), .ready)
        XCTAssertEqual(Dictation.event(#"{"type":"conversation.item.input_audio_transcription.delta","item_id":"item_003","content_index":0,"delta":"Hello,"}"#),
                       .delta(item: "item_003", text: "Hello,"))
        XCTAssertEqual(Dictation.event(#"{"type":"conversation.item.input_audio_transcription.completed","item_id":"item_003","content_index":0,"transcript":"Hello, how are you?"}"#),
                       .completed(item: "item_003", text: "Hello, how are you?"))
        XCTAssertEqual(Dictation.event(#"{"type":"input_audio_buffer.committed","item_id":"item_003"}"#), .committed("item_003"))
        XCTAssertEqual(Dictation.event(#"{"type":"error","error":{"type":"invalid_request_error","code":"invalid_api_key","message":"Incorrect API key"}}"#),
                       .error(code: "invalid_api_key", message: "Incorrect API key"))
        XCTAssertNil(Dictation.event(#"{"type":"session.created"}"#))
        XCTAssertNil(Dictation.event("not json"))
    }

    /// What the app sends first: the transcription model, Vietnamese and English, no turn detection.
    func testSessionSettings() throws {
        let s = Dictation.sessionUpdate
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(s.utf8)) as? [String: Any])
        XCTAssertEqual(o["type"] as? String, "session.update")
        let session = try XCTUnwrap(o["session"] as? [String: Any])
        XCTAssertEqual(session["type"] as? String, "transcription")
        let input = try XCTUnwrap((session["audio"] as? [String: Any])?["input"] as? [String: Any])
        XCTAssertEqual((input["format"] as? [String: Any])?["rate"] as? Int, 24000)
        XCTAssertEqual((input["transcription"] as? [String: Any])?["model"] as? String, "gpt-live-transcribe")
        XCTAssertEqual((input["transcription"] as? [String: Any])?["languages"] as? [String], ["vi", "en"])
        XCTAssertTrue(input["turn_detection"] is NSNull)
    }

    func testCombineTurns() {
        // OpenAI's turns start with a space: joining them as they come gave "feature to  the Viki app"
        XCTAssertEqual(Dictation.combine(["Let's add a feature to", " the Vikey app", "", "  "]), "Let's add a feature to the Vikey app")
        XCTAssertEqual(Dictation.combine([" Let's add a feature to  the Vikey app\n"]), "Let's add a feature to the Vikey app")
        XCTAssertEqual(Dictation.combine([" Chiều nay"]), "Chiều nay")
        XCTAssertEqual(Dictation.combine([]), "")
    }

    func testJoined() {
        XCTAssertEqual(Dictation.joined("Xin chào.", after: ""), "Xin chào.")
        XCTAssertEqual(Dictation.joined("Xin chào.", after: "Hello"), " Xin chào.")
        XCTAssertEqual(Dictation.joined(" Xin chào. ", after: "Hello "), "Xin chào.")
        XCTAssertEqual(Dictation.joined("Xin chào", after: "line\n"), "Xin chào")
        XCTAssertEqual(Dictation.joined("Xin chào", after: "say (\u{201C}"), "Xin chào")
        XCTAssertEqual(Dictation.joined("   ", after: "Hello"), "")
    }

    func testStateFileRoundTrip() {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("dictation-\(UUID()).json")
        let s = Dictation.State(session: 42, phase: .listening, text: "xin chào", level: 0.5, failure: nil, detail: nil, updated: 1000)
        Dictation.write(s, to: url)
        XCTAssertEqual(Dictation.read(from: url), s)
        try? FileManager.default.removeItem(at: url)
    }

    // MARK: the keyboard's side

    private final class FakeApp {
        var posts: [String] = []
        var requests = 0
        var asks: [Dictation.Ask] = []
        var withdrawn = 0
        var state: Dictation.State?
        var clock = Date(timeIntervalSince1970: 1_000_000)
        var field = "field-A"   // the text field being typed in
    }

    private func make(_ app: FakeApp) -> (KeyboardDictation, () -> [KeyboardDictation.Show], () -> [String]) {
        let d = KeyboardDictation(observe: false)
        var shows: [KeyboardDictation.Show] = [], inserted: [String] = []
        d.post = { app.posts.append($0) }
        d.request = { app.requests += 1; app.asks.append($0) }
        d.withdraw = { app.withdrawn += 1 }
        d.document = { app.field }
        d.read = { app.state }
        d.now = { app.clock }
        d.onShow = { shows.append($0) }
        d.onInsert = { inserted.append($0) }
        return (d, { shows }, { inserted })
    }

    private func state(_ session: Int, _ phase: Dictation.Phase, _ text: String = "", _ app: FakeApp, failure: Dictation.Failure? = nil) -> Dictation.State {
        Dictation.State(session: session, phase: phase, text: text, level: 0.3, failure: failure, detail: nil, updated: app.clock.timeIntervalSince1970)
    }

    func testWithoutFullAccessItSaysSo() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: false)
        XCTAssertEqual(d.show, .needsFullAccess)
        XCTAssertEqual(app.posts, [])
    }

    /// The app's microphone is ready: ping, pong, start; live text; Done; the final text goes in once.
    func testReadyAppDictatesAndTheTextGoesInOnce() {
        let app = FakeApp()
        app.state = state(1, .done, "earlier", app)
        let (d, _, inserted) = make(app)
        d.tapMic(fullAccess: true)
        XCTAssertEqual(d.show, .waiting)
        XCTAssertEqual(app.posts, [Dictation.ping])
        d.appReady()
        XCTAssertEqual(app.posts, [Dictation.ping, Dictation.start])
        XCTAssertEqual(app.asks, [.dictate, .dictate])   // before the ping (the app arms for it only then) and before start
        d.apply(state(1, .done, "earlier", app))   // the old dictation's state: not ours
        XCTAssertEqual(d.show, .waiting)
        d.apply(state(2, .connecting, "", app))
        XCTAssertEqual(d.show, .live(text: "", level: 0.3, connecting: true))
        d.apply(state(2, .listening, "xin chào", app))
        XCTAssertEqual(d.show, .live(text: "xin chào", level: 0.3, connecting: false))
        d.done()
        XCTAssertEqual(app.posts.last, Dictation.stop)
        XCTAssertEqual(d.show, .finishing("xin chào"))
        let final = state(2, .done, "Xin chào các bạn.", app)
        d.apply(final)
        XCTAssertEqual(inserted(), ["Xin chào các bạn."])
        XCTAssertEqual(d.show, .hidden)
        app.state = final
        d.apply(final); d.resume()                  // again, or in the next keyboard: not twice
        XCTAssertEqual(inserted(), ["Xin chào các bạn."])
    }

    /// The mic opened the app, which started listening; the keyboard, off screen, heard that, then iOS put it to
    /// sleep while the user read Vikey's screen. Waking up when the user swipes back must not call the app gone and
    /// cancel the dictation: it's picked up, listening, and the app hears the keyboard is back.
    func testAKeyboardAsleepWhileTheAppOpensDoesNotCancelIt() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.openApp = {}
        d.tapMic(fullAccess: true)
        let e = expectation(description: "opened")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { e.fulfill() }
        wait(for: [e], timeout: 2)
        XCTAssertEqual(d.show, .opening)
        app.state = state(30, .listening, "", app)
        d.apply(app.state!)                          // heard just before going off screen
        d.pause()
        app.clock = app.clock.addingTimeInterval(20)  // asleep: no updates, the clock jumps
        app.state = state(30, .listening, "", app)
        d.tick(); d.changed()                         // a late timer, a late notification: nothing decided
        XCTAssertFalse(app.posts.contains(Dictation.cancel))
        d.resume()
        XCTAssertEqual(d.show, .live(text: "", level: 0.3, connecting: false))
        XCTAssertEqual(app.posts.last, Dictation.alive)
        app.clock = app.clock.addingTimeInterval(2); d.tick()
        XCTAssertFalse(app.posts.contains(Dictation.cancel))
    }

    /// The app it opened failed (no key) while the keyboard was away and ignoring changes; the user comes back 20 s
    /// later. The failure shows, with Open Vikey, not a wait for "couldn't open the Vikey app".
    func testAFailureWhileAwayShowsWhenBack() {
        let app = FakeApp()
        app.state = state(1, .idle, "", app)
        let (d, _, _) = make(app)
        d.openApp = {}
        d.tapMic(fullAccess: true)
        let e = expectation(description: "opened")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { e.fulfill() }
        wait(for: [e], timeout: 2)
        d.pause()
        app.state = state(40, .failed, "", app, failure: .noKey)
        d.changed()
        XCTAssertEqual(d.show, .opening)
        app.clock = app.clock.addingTimeInterval(20)
        d.resume()
        if case .failed(_, let open) = d.show { XCTAssertTrue(open) } else { XCTFail("\(d.show)") }

        // an old failure (from before this mic tap) isn't shown again
        let app2 = FakeApp()
        app2.state = state(41, .failed, "", app2, failure: .noKey)
        let (d2, _, _) = make(app2)
        d2.openApp = {}
        d2.tapMic(fullAccess: true)
        let e2 = expectation(description: "opened2")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { e2.fulfill() }
        wait(for: [e2], timeout: 2)
        d2.pause()
        app2.clock = app2.clock.addingTimeInterval(20)
        d2.resume()
        XCTAssertEqual(d2.show, .opening)
    }

    /// Cancel before the app answered: the request written for the ping is taken back, so a vikey://dictate link
    /// opened a moment later can't start the abandoned take.
    func testCancelBeforeTheAppAnswersWithdrawsTheRequest() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        XCTAssertEqual(app.asks, [.dictate])
        d.cancel()
        XCTAssertEqual(app.withdrawn, 1)
        XCTAssertEqual(d.show, .hidden)
    }

    /// A failure shown while the keyboard was on screen, then closed: the next keyboard doesn't show it again.
    func testAFailureSeenLiveIsNotShownAgain() {
        let app = FakeApp()
        app.state = state(3, .idle, "", app)
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        d.appReady()
        app.clock = app.clock.addingTimeInterval(1)
        app.state = state(4, .failed, "", app, failure: .noMic)
        d.apply(app.state!)
        if case .failed = d.show {} else { XCTFail("\(d.show)") }
        d.cancel()
        let (next, _, _) = make(app)
        next.resume()
        XCTAssertEqual(next.show, .hidden)
    }

    /// A take still running, picked up in a field that isn't the mic's: if it ends by itself (time limit, stopped
    /// from the app) its words are offered, not typed in; Done pressed here types them in this field.
    func testALiveTakeInAnotherFieldIsOfferedUnlessDoneHere() {
        let app = FakeApp()
        app.state = state(10, .idle, "", app)
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        d.appReady()
        d.apply(state(11, .listening, "xin", app))
        d.pause()
        app.field = "field-B"
        app.state = state(11, .listening, "xin chào", app)
        let (b, shows, inserted) = make(app)
        b.resume()
        XCTAssertEqual(b.show, .live(text: "xin chào", level: 0.3, connecting: false))
        b.apply(state(11, .finishing, "xin chào", app))
        b.apply(state(11, .done, "Xin chào.", app))
        XCTAssertEqual(inserted(), [])
        XCTAssertEqual(b.show, .offer("Xin chào."))
        _ = shows

        let app2 = FakeApp()
        app2.state = state(20, .idle, "", app2)
        let (d2, _, _) = make(app2)
        d2.tapMic(fullAccess: true)
        d2.appReady()
        d2.apply(state(21, .listening, "một", app2))
        d2.pause()
        app2.field = "field-B"
        app2.state = state(21, .listening, "một hai", app2)
        let (b2, _, inserted2) = make(app2)
        b2.resume()
        b2.done()
        b2.apply(state(21, .done, "Một hai.", app2))
        XCTAssertEqual(inserted2(), ["Một hai."])
    }

    /// iOS makes a new keyboard after the app: a failure the app wrote after this keyboard's mic tap still shows there
    /// (with Open Vikey), once; one from before the tap doesn't.
    func testAFailureShowsInTheNewKeyboardAfterTheApp() {
        let app = FakeApp()
        app.state = state(7, .idle, "", app)
        let (d, _, _) = make(app)
        d.openApp = {}
        d.tapMic(fullAccess: true)
        let e = expectation(description: "opened")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { e.fulfill() }
        wait(for: [e], timeout: 2)
        d.pause()
        app.clock = app.clock.addingTimeInterval(3)
        app.state = state(8, .failed, "", app, failure: .noKey)
        app.clock = app.clock.addingTimeInterval(40)
        let (fresh, _, _) = make(app)   // the new keyboard: nothing on its panel, no session
        fresh.resume()
        if case .failed(_, let open) = fresh.show { XCTAssertTrue(open) } else { XCTFail("\(fresh.show)") }
        let (again, _, _) = make(app)   // the next keyboard: already shown, not again
        again.resume()
        XCTAssertEqual(again.show, .hidden)

        // a failure from before the tap: not this keyboard's
        let app2 = FakeApp()
        app2.state = state(9, .failed, "", app2, failure: .noKey)
        app2.clock = app2.clock.addingTimeInterval(5)
        let (d2, _, _) = make(app2)
        d2.openApp = {}
        d2.tapMic(fullAccess: true)
        let e2 = expectation(description: "opened2")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { e2.fulfill() }
        wait(for: [e2], timeout: 2)
        d2.pause()
        let (fresh2, _, _) = make(app2)
        fresh2.resume()
        XCTAssertEqual(fresh2.show, .hidden)
    }

    /// No answer from the app: the keyboard opens it (it starts listening as it opens).
    func testNoAnswerOpensTheApp() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        var opened = 0
        d.openApp = { opened += 1 }
        d.tapMic(fullAccess: true)
        let e = expectation(description: "opened")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { e.fulfill() }
        wait(for: [e], timeout: 2)
        XCTAssertEqual(opened, 1)
        XCTAssertEqual(app.asks, [.dictate, .dictate])
        XCTAssertEqual(d.show, .opening)
        d.appReady()   // a late pong changes nothing
        XCTAssertFalse(app.posts.contains(Dictation.start))
        app.clock = app.clock.addingTimeInterval(KeyboardDictation.openTimeout + 1); d.tick()   // it never opened
        if case .failed(_, let open) = d.show { XCTAssertFalse(open) } else { XCTFail("\(d.show)") }
        XCTAssertFalse(app.posts.contains(Dictation.cancel))
    }

    /// Back from the app that opened and is listening: a new keyboard picks the dictation up; a stale one doesn't.
    func testANewKeyboardPicksUpTheRunningDictation() {
        let app = FakeApp()
        app.state = state(5, .listening, "đang nói", app)
        let (d, _, _) = make(app)
        d.resume()
        XCTAssertEqual(d.show, .live(text: "đang nói", level: 0.3, connecting: false))

        let app2 = FakeApp()
        app2.state = state(6, .listening, "old", app2)
        app2.clock = app2.clock.addingTimeInterval(20)
        let (d2, _, _) = make(app2)
        d2.resume()
        XCTAssertEqual(d2.show, .hidden)
    }

    /// Done in the app (its own Done button): the keyboard that comes back in the same field types it in, even a
    /// minute later; after 2 minutes it's gone (the app's Copy still has it).
    func testDoneInTheAppGoesInWhenTheKeyboardIsBack() {
        let app = FakeApp()
        app.state = state(7, .done, "Hẹn gặp lại.", app)
        app.clock = app.clock.addingTimeInterval(60)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"
        d.resume()
        XCTAssertEqual(inserted(), ["Hẹn gặp lại."])
        XCTAssertEqual(d.show, .hidden)

        let app2 = FakeApp()
        app2.state = state(70, .done, "cũ", app2)
        app2.clock = app2.clock.addingTimeInterval(KeyboardDictation.keepDone + 1)
        let (d2, _, inserted2) = make(app2)
        d2.origin = "field-A"
        d2.resume()
        XCTAssertEqual(inserted2(), [])
        XCTAssertEqual(d2.show, .hidden)
    }

    /// Finished in the app, but the keyboard came back in another field: offered, never typed in by surprise.
    func testDoneInAnotherFieldIsOffered() {
        let app = FakeApp()
        app.state = state(12, .done, "Gửi chị Lan.", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"; app.field = "field-B"
        d.resume()
        XCTAssertEqual(d.show, .offer("Gửi chị Lan."))
        XCTAssertEqual(inserted(), [])
        d.done()                                   // Insert
        XCTAssertEqual(inserted(), ["Gửi chị Lan."])
        XCTAssertEqual(d.show, .hidden)
        d.resume()                                 // once
        XCTAssertEqual(inserted(), ["Gửi chị Lan."])

        app.state = state(13, .done, "Bỏ đi.", app)
        d.resume()
        XCTAssertEqual(d.show, .offer("Bỏ đi."))
        d.cancel()                                 // thrown away: not offered again
        d.resume()
        XCTAssertEqual(d.show, .hidden)
        XCTAssertEqual(inserted(), ["Gửi chị Lan."])
    }

    /// Turn Off Mic in the app while finishing, then the keyboard in another field: the words weren't said there, so
    /// they're offered when they come, not typed in.
    func testFinishingFoundInAnotherFieldIsOffered() {
        let app = FakeApp()
        app.state = state(15, .finishing, "Gửi anh Nam", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"; app.field = "field-B"
        d.resume()
        XCTAssertEqual(d.show, .finishing("Gửi anh Nam"))
        d.apply(state(15, .done, "Gửi anh Nam.", app))
        XCTAssertEqual(d.show, .offer("Gửi anh Nam."))
        XCTAssertEqual(inserted(), [])
        d.done()                                   // Insert
        XCTAssertEqual(inserted(), ["Gửi anh Nam."])
        d.resume()                                 // once
        XCTAssertEqual(d.show, .hidden)
    }

    /// The same, back in the mic's field: it goes in, as with Done.
    func testFinishingFoundInTheMicsFieldGoesIn() {
        let app = FakeApp()
        app.state = state(16, .finishing, "Hẹn mai", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"
        d.resume()
        d.apply(state(16, .done, "Hẹn mai.", app))
        XCTAssertEqual(inserted(), ["Hẹn mai."])
        XCTAssertEqual(d.show, .hidden)
    }

    /// A keyboard that found it finishing in another field, back in the mic's field once it's done: it goes in there
    /// (the earlier "offer it" doesn't stick to a reused keyboard).
    func testAReusedKeyboardDecidesAgain() {
        let app = FakeApp()
        app.state = state(17, .finishing, "Mai gặp", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"; app.field = "field-B"
        d.resume()
        app.field = "field-A"; app.state = state(17, .done, "Mai gặp nhé.", app)
        d.resume()
        XCTAssertEqual(inserted(), ["Mai gặp nhé."])
        XCTAssertEqual(d.show, .hidden)
    }

    /// Done in one field, then another field before the words come back: offered there, not typed in.
    func testMovedOnWhileFinishingIsOffered() {
        let app = FakeApp()
        let (d, _, inserted) = make(app)
        d.tapMic(fullAccess: true); d.appReady()
        d.apply(state(18, .listening, "Gửi chị", app))
        d.done()
        app.field = "field-B"
        d.apply(state(18, .done, "Gửi chị Lan.", app))
        XCTAssertEqual(d.show, .offer("Gửi chị Lan."))
        XCTAssertEqual(inserted(), [])
    }

    /// Moved on to a field iOS gives no identifier: it can't prove it's the same field, so offered too.
    func testMovedOnToAFieldWithoutAnIdentifierIsOffered() {
        let app = FakeApp()
        let (d, _, inserted) = make(app)
        d.document = { app.field.isEmpty ? nil : app.field }
        d.tapMic(fullAccess: true); d.appReady()
        d.apply(state(20, .listening, "Nhắn", app))
        d.done()
        app.field = ""
        d.apply(state(20, .done, "Nhắn mẹ.", app))
        XCTAssertEqual(d.show, .offer("Nhắn mẹ."))
        XCTAssertEqual(inserted(), [])
    }

    /// The same after Turn Off Mic in the app, found finishing in the mic's field: moving on before the text comes
    /// offers it.
    func testFinishingFoundHereThenMovedOnIsOffered() {
        let app = FakeApp()
        app.state = state(19, .finishing, "Hẹn", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"
        d.resume()
        app.field = "field-B"
        d.apply(state(19, .done, "Hẹn gặp.", app))
        XCTAssertEqual(d.show, .offer("Hẹn gặp."))
        XCTAssertEqual(inserted(), [])
    }

    /// Still listening when the keyboard comes back (the mic opened the app, the user came back): Done here types it
    /// in, even if iOS gave the field a new identifier. (Ending by itself, it's offered: see
    /// testALiveTakeInAnotherFieldIsOfferedUnlessDoneHere.)
    func testListeningFoundGoesIn() {
        let app = FakeApp()
        app.state = state(17, .listening, "Xin", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"; app.field = "field-A2"
        d.resume()
        d.done()
        d.apply(state(17, .done, "Xin chào.", app))
        XCTAssertEqual(inserted(), ["Xin chào."])
    }

    /// A new identifier can't prove it's the same field (not even the same text before the cursor: two fields can
    /// both say "Hello"), so it's asked.
    func testANewIdentifierIsAsked() {
        let app = FakeApp()
        let (d, _, inserted) = make(app)
        d.tapMic(fullAccess: true)                  // remembers the field
        d.close()
        app.field = "field-A2"
        app.state = state(14, .done, "Xin chào.", app)
        d.resume()
        XCTAssertEqual(d.show, .offer("Xin chào."))
        XCTAssertEqual(inserted(), [])
    }

    /// Cancel right after start, before the app's first state: the app still hears it (it would keep sending audio).
    func testCancelBeforeTheFirstState() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        d.appReady()
        d.cancel()
        XCTAssertEqual(app.posts.last, Dictation.cancel)
        XCTAssertEqual(d.show, .hidden)
    }

    /// The app answered but never started (gone right after): the panel doesn't wait forever.
    func testTheAppNotStartingIsNoticed() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        d.appReady()
        app.clock = app.clock.addingTimeInterval(3); d.tick()
        XCTAssertEqual(d.show, .waiting)
        app.clock = app.clock.addingTimeInterval(KeyboardDictation.startTimeout); d.tick()
        if case .failed(_, let open) = d.show { XCTAssertFalse(open) } else { XCTFail("\(d.show)") }
        XCTAssertEqual(app.posts.last, Dictation.cancel)   // in case it starts after all
    }

    /// Only a fresh request from the keyboard starts the app's microphone, and it's used once.
    func testTheRequestStamp() {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("dictation-request-test")
        let t = Date(timeIntervalSince1970: 2_000_000)
        Dictation.request(at: url, now: t)
        XCTAssertTrue(Dictation.takeRequest(at: url, now: t.addingTimeInterval(1)))
        XCTAssertFalse(Dictation.takeRequest(at: url, now: t.addingTimeInterval(1)))   // used up
        Dictation.request(at: url, now: t)
        XCTAssertFalse(Dictation.takeRequest(at: url, now: t.addingTimeInterval(60)))  // too old
        XCTAssertFalse(Dictation.takeRequest(at: nil))
        // Open Vikey's request opens the app on what to fix: it never starts listening, and the ping can't arm for it
        Dictation.request(.fix, at: url, now: t)
        XCTAssertFalse(Dictation.hasRequest(.dictate, at: url, now: t.addingTimeInterval(1)))
        XCTAssertFalse(Dictation.takeRequest(.dictate, at: url, now: t.addingTimeInterval(1)))
        XCTAssertTrue(Dictation.takeRequest(.fix, at: url, now: t.addingTimeInterval(1)))   // still there for the fix link
        Dictation.request(.dictate, at: url, now: t)
        XCTAssertTrue(Dictation.hasRequest(.dictate, at: url, now: t.addingTimeInterval(1)))
        XCTAssertTrue(Dictation.hasRequest(.dictate, at: url, now: t.addingTimeInterval(1)))   // looking doesn't use it up
        XCTAssertFalse(Dictation.takeRequest(.fix, at: url, now: t.addingTimeInterval(1)))
        try? FileManager.default.removeItem(at: url)
    }

    func testCancel() {
        let app = FakeApp()
        app.state = state(8, .listening, "abc", app)
        let (d, _, inserted) = make(app)
        d.resume()
        d.cancel()
        XCTAssertEqual(app.posts.last, Dictation.cancel)
        XCTAssertEqual(d.show, .hidden)
        d.apply(state(8, .idle, "", app))
        XCTAssertEqual(inserted(), [])
    }

    /// Cancel while finishing, and the app finishes before it hears it: the text never goes in.
    func testCancelWhileFinishing() {
        let app = FakeApp()
        app.state = state(15, .listening, "abc", app)
        let (d, _, inserted) = make(app)
        d.origin = "field-A"
        d.resume()
        d.done()
        XCTAssertEqual(d.show, .finishing("abc"))
        d.cancel()
        app.state = state(15, .done, "Abc.", app)
        d.resume()                                 // back in the same field
        XCTAssertEqual(inserted(), [])
        XCTAssertEqual(d.show, .hidden)
    }

    /// The app went quiet (killed, crashed): after 4 s without a word from it the panel says so.
    func testTheAppGoingQuietIsNoticed() {
        let app = FakeApp()
        app.state = state(9, .listening, "abc", app)
        let (d, _, _) = make(app)
        d.resume()
        app.clock = app.clock.addingTimeInterval(2); d.tick()
        if case .live = d.show {} else { XCTFail("still live after 2 s") }
        XCTAssertEqual(app.posts.last, Dictation.alive)
        app.clock = app.clock.addingTimeInterval(3); d.tick()
        if case .failed(_, let open) = d.show { XCTAssertFalse(open) } else { XCTFail("\(d.show)") }
    }

    func testNoKeyOffersToOpenTheApp() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        d.appReady()
        d.apply(state(10, .failed, "", app, failure: .noKey))
        if case .failed(_, let open) = d.show { XCTAssertTrue(open) } else { XCTFail("\(d.show)") }
        var fixes = 0, opens = 0
        d.openFix = { fixes += 1 }
        d.openApp = { opens += 1 }
        d.openAppNow()   // the app opens on the problem: not the mic's link, which would start and come straight back
        XCTAssertEqual(fixes, 1)
        XCTAssertEqual(opens, 0)
        XCTAssertEqual(d.show, .hidden)
    }

    /// Vikey Voice's minutes ran out: the keyboard says so and offers the app (plans, or the user's own key).
    func testOutOfMinutesOffersToOpenTheApp() {
        let app = FakeApp()
        let (d, _, _) = make(app)
        d.tapMic(fullAccess: true)
        d.appReady()
        d.apply(state(10, .failed, "", app, failure: .quota))
        if case .failed(let text, let open) = d.show { XCTAssertTrue(open); XCTAssertTrue(text.contains("Vikey Voice")) } else { XCTFail("\(d.show)") }
    }

    // MARK: the keyboard

    /// The text goes in after what was typed, a space between; the panel covers the keys and goes away after.
    func testTheTextGoesInAfterTheTypedText() {
        let vc = KeyboardViewController()
        let p = CursorProxy()
        vc.proxy = p
        vc.loadViewIfNeeded()
        vc.view.frame = CGRect(x: 0, y: 0, width: 402, height: 300)
        vc.view.layoutIfNeeded()
        vc.viewWillAppear(false)
        vc.setLanguageForTests(0)
        let sender = KeyboardView()
        for ch in "hello" { vc.keyboard(sender, didTap: .char(String(ch))) }
        let app = FakeApp()
        let d = vc.makeDictation()
        d.post = { app.posts.append($0) }
        d.read = { app.state }
        d.now = { app.clock }
        app.state = state(11, .listening, "xin", app)
        d.resume()
        XCTAssertNotNil(vc.dictationPanelForTests)
        XCTAssertTrue(vc.keyboardViewForTests.isHidden)
        d.done()
        d.apply(state(11, .done, "Xin chào.", app))
        XCTAssertEqual(p.text, "Hello Xin chào.")   // (auto-capitalized at the start)
        XCTAssertNil(vc.dictationPanelForTests)
        XCTAssertFalse(vc.keyboardViewForTests.isHidden)
    }

    /// The mic sits at the strip's right end when voice input is on, and turns the strip on.
    func testMicInTheStrip() {
        KeyboardView.dictationOn = true; KeyboardView.barOn = true
        defer { KeyboardView.dictationOn = false; KeyboardView.barOn = false }
        let kb = KeyboardView(frame: CGRect(x: 0, y: 0, width: 402, height: KeyboardView.keyboardHeight(compactHeight: false, width: 402)))
        kb.layoutIfNeeded()
        XCTAssertFalse(kb.micButton.isHidden)
        XCTAssertEqual(kb.micButton.frame.maxX, 402 - KeyboardView.side(402, compactHeight: false), accuracy: 0.5)
        XCTAssertLessThanOrEqual(kb.bar.frame.maxX, kb.micButton.frame.minX + 0.5)
        KeyboardView.dictationOn = false
        kb.setNeedsLayout(); kb.layoutIfNeeded()
        XCTAssertTrue(kb.micButton.isHidden)
    }

    /// A field with no documentIdentifier (iOS can give none): the mic must not crash the keyboard.
    func testNoDocumentIdentifierIsNil() {
        final class Field: NSObject { @objc var documentIdentifier: NSUUID? }
        let f = Field()
        XCTAssertNil(KeyboardViewController.documentID(of: f))
        let id = UUID()
        f.documentIdentifier = id as NSUUID
        XCTAssertEqual(KeyboardViewController.documentID(of: f), id.uuidString)
        XCTAssertNotNil(KeyboardViewController.documentID(of: CursorProxy()))
    }
}
