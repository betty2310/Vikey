import AVFoundation
import Foundation
import UIKit

/// The app's side of voice input (Shared/Dictation.swift): the microphone, OpenAI's live transcription, and the state
/// file the keyboard reads.
///
/// iOS only lets an app start recording while it's on screen, so the keyboard's mic opens the app once ("armed"):
/// the microphone keeps running in the background for `armFor` after each dictation (the orange dot shows), and the
/// keyboard's next dictations start without leaving the app being typed in. Audio goes to OpenAI only between start
/// and stop.
@MainActor
final class DictationService: ObservableObject {
    static let shared = DictationService()

    @Published private(set) var state = Dictation.State()
    @Published private(set) var armed = false
    @Published private(set) var armedUntil = Date.distantPast
    /// The keyboard opened the app for this (vikey://dictate): the listening screen shows.
    @Published var showScreen = false
    @Published private(set) var micDenied = false
    /// Just opened by the keyboard's mic, the microphone a moment from on: the screen already says it's ready.
    @Published private(set) var opening = false

    /// How long the microphone stays ready after a dictation.
    static let armFor: TimeInterval = 300
    /// A dictation ends by itself after this long (a forgotten one must not run up the user's bill).
    static let maxLength: TimeInterval = 600
    /// In the background with no keyboard showing the live text for this long: thrown away.
    static let keyboardGone: TimeInterval = 30

    private let engine = AVAudioEngine()
    private let tap = AudioTap()
    private let darwin = DarwinObserver()
    private var socket: URLSessionWebSocketTask?
    private var ready = false              // OpenAI took the session's settings: audio can go
    private var stopWhenReady = false      // stopped while connecting: commit once the waiting audio is sent
    private var hosted = false             // this dictation goes through Vikey Voice's relay (no key of the user's own)
    private var retried = false            // the relay turned the App Store transaction down once: refreshed, tried again
    private var pending: [Data] = []       // audio from before that
    private var listening = false          // audio goes to OpenAI
    private var sentBytes = 0
    private var order: [String] = []       // OpenAI's items, in the order they came
    private var live: [String: String] = [:]
    private var finals: [String: String] = [:]
    private var committed: Set<String> = []
    private var started = Date()
    private var lastKeyboard = Date()
    private var lastWrite = Date.distantPast
    private var ticker: Timer?
    private var finishTimer: Timer?
    private var finishTask = UIBackgroundTaskIdentifier.invalid   // Turn Off Mic while finishing: see keepRunning()
    private var beginning = 0              // each begin(); cancel() moves it on, so a begin still asking for the mic stops
    /// Each time the microphone goes off. Work that would start it later (a key being checked) gives up if this moved.
    private(set) var offs = 0
    /// The keyboard's mic opened Vikey at this time: once the microphone is on, go back to the app being typed in.

    private init() {
        #if DEBUG
        // simulator checks: a key put in Documents goes to the Keychain (never on a launch argument, where `ps` shows
        // it); -EnableDictation turns the keyboard's mic on
        let f = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("openai_key.txt")
        if let k = try? String(contentsOf: f, encoding: .utf8) { OpenAIKey.save(k.replacingOccurrences(of: "OPENAI_API_KEY=", with: "")); try? FileManager.default.removeItem(at: f) }
        if ProcessInfo.processInfo.arguments.contains("-EnableDictation") { VKSettings.defaults.set(true, forKey: VKSettings.Key.dictation) }
        darwin.observe("com.devuap.vikey.test.close") { [weak self] in MainActor.assumeIsolated { self?.showScreen = false } }
        #endif
        // (Darwin notifications come on the main thread)
        darwin.observe(Dictation.ping) { [weak self] in MainActor.assumeIsolated {
            guard let self else { return }
            // Typing in Vikey itself (Try the keyboard): the app is in front, so the microphone turns on right here,
            // and the keyboard listens with no screen over the field. Only for a real mic tap: any app can post the
            // ping, but only Vikey's keyboard writes the request (just before it pings).
            if !self.armed, self.enabled, UIApplication.shared.applicationState == .active,
               AVAudioApplication.shared.recordPermission == .granted, Dictation.hasRequest(.dictate) { try? self.arm() }
            guard self.armed else { return }
            Dictation.post(Dictation.pong)
        } }
        darwin.observe(Dictation.start) { [weak self] in MainActor.assumeIsolated {
            guard let self, Dictation.takeRequest() else { return }   // any app can post this: only Vikey's keyboard writes the request
            self.lastKeyboard = Date(); self.start()
        } }
        darwin.observe(Dictation.stop) { [weak self] in MainActor.assumeIsolated { self?.stop() } }
        darwin.observe(Dictation.cancel) { [weak self] in MainActor.assumeIsolated { self?.cancel() } }
        darwin.observe(Dictation.alive) { [weak self] in MainActor.assumeIsolated { self?.lastKeyboard = Date() } }
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] n in
            guard let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  AVAudioSession.InterruptionType(rawValue: raw) == .began else { return }
            MainActor.assumeIsolated { self?.cancel(); self?.disarm() }   // a phone call: the microphone is gone
        }
        tap.onAudio = { [weak self] data, level in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.audio(data, level: level) } }
        }
    }

    // MARK: the keyboard opened the app

    /// vikey://dictate: start listening right away (the user tapped the keyboard's mic to talk). Only with Voice on and
    /// a fresh request from the keyboard: anyone can open the link.
    func openedFromKeyboard() {
        guard enabled, Dictation.takeRequest() else { return }
        opening = true
        // Already in front (typing in Vikey itself, the microphone not yet allowed): no screen over the field
        showScreen = UIApplication.shared.applicationState != .active
        lastKeyboard = Date()
        begin()
    }

    /// vikey://dictate/fix: the keyboard's Open Vikey after a failure (no key, a bad key, no microphone). The screen
    /// shows what went wrong and how to fix it; nothing starts, and nothing goes back.
    func openedToFix() {
        guard enabled, Dictation.takeRequest(.fix) else { return }
        showScreen = true
        lastKeyboard = Date()
        // A new app (it was closed since the keyboard showed the failure): find what's wrong again, without listening
        guard state.phase != .failed else { return }
        if AVAudioApplication.shared.recordPermission == .denied { fail(.noMic) }
        else if let key = OpenAIKey.load() {
            // a key OpenAI turned down is still saved: ask again (nothing is used), unless something changed meanwhile
            Task {
                guard await OpenAIKey.check(key) == .bad, OpenAIKey.load() == key, showScreen, state.phase == .idle else { return }
                fail(.badKey)
            }
        } else {
            // no key isn't a failure (Vikey Voice), but minutes used up are: ask the relay
            Task {
                await VoicePlan.shared.refreshUsage()
                guard let u = VoicePlan.shared.usage, u.limit - u.used < 1, OpenAIKey.load() == nil, showScreen,
                      state.phase == .idle else { return }
                fail(.quota)
            }
        }
    }

    /// The plans sheet closed: a plan bought (or restored) there from the out-of-minutes screen, so talk now. Closed
    /// without one: the screen and the microphone stay as they were.
    func paywallClosed() {
        guard showScreen, state.phase == .failed, state.failure == .quota else { return }
        let session = state.session
        Task {
            guard await VoicePlan.shared.gotPlanInSheet(), showScreen, state.session == session, state.phase == .failed,
                  state.failure == .quota else { return }
            begin()
        }
    }

    /// Microphone permission, the microphone, then a dictation: the keyboard's mic, Try again, a key just saved.
    func begin() {
        beginning += 1
        let mine = beginning
        Task {
            defer { opening = false }
            let allowed = await micAllowed()
            guard enabled, mine == beginning else { return }   // turned off, or cancelled, while iOS was asking
            micDenied = !allowed
            guard allowed else { fail(.noMic); return }
            do { try arm() } catch { fail(.noMic, detail: error.localizedDescription); return }
            // listening at once: back in the app being typed in, the words are already coming in (Tony, 2026-12-16)
            if state.phase != .connecting && state.phase != .listening { start() }
        }
    }

    /// Settings › Voice. Off: nothing listens, nothing starts.
    private var enabled: Bool { VKSettings.defaults.bool(forKey: VKSettings.Key.dictation) }

    private func micAllowed() async -> Bool {
        switch AVAudioApplication.shared.recordPermission {
        case .granted: return true
        case .denied: return false
        default: return await AVAudioApplication.requestRecordPermission()
        }
    }

    // MARK: the microphone

    func arm() throws {
        armedUntil = Date().addingTimeInterval(Self.armFor)
        guard !armed else { return }
        let s = AVAudioSession.sharedInstance()
        // mixWithOthers: music or a video keeps playing while the microphone is ready
        try s.setCategory(.playAndRecord, mode: .default, options: [.mixWithOthers, .allowBluetoothA2DP, .defaultToSpeaker])
        try s.setActive(true)
        do {
            let input = engine.inputNode, format = input.outputFormat(forBus: 0)
            guard format.sampleRate > 0, format.channelCount > 0 else { throw NSError(domain: "Vikey", code: 1) }
            tap.prepare(from: format)
            input.removeTap(onBus: 0)
            input.installTap(onBus: 0, bufferSize: AVAudioFrameCount(format.sampleRate / 10), format: format) { [tap] buffer, _ in tap.process(buffer) }
            engine.prepare()
            try engine.start()
        } catch {   // not armed: give the tap and the audio session back
            engine.inputNode.removeTap(onBus: 0)
            engine.stop()
            try? s.setActive(false, options: .notifyOthersOnDeactivation)
            armedUntil = .distantPast
            throw error
        }
        armed = true
        ticker?.invalidate()
        ticker = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.tick() } }
    }

    /// Microphone off: the app can be suspended again. A dictation still going ends as with Done: what was said still
    /// goes in (to throw it away, cancel() first).
    func disarm() {
        offs += 1
        beginning += 1   // a begin() still waiting on the permission prompt must not turn it back on
        if listening || state.phase == .connecting { stop() }
        if state.phase == .finishing { keepRunning() }
        ticker?.invalidate(); ticker = nil
        guard armed else { return }
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        armed = false
        armedUntil = .distantPast
    }

    private func tick() {
        let now = Date()
        let busy = state.phase == .connecting || state.phase == .listening || state.phase == .finishing
        if !enabled { if busy { cancel() }; disarm(); return }   // Voice turned off
        // Vikey in front: the user is reading its screen, not gone (they come back to the keyboard after)
        if UIApplication.shared.applicationState == .active { lastKeyboard = now }
        if busy {
            if now.timeIntervalSince(started) > Self.maxLength { stop() }
            else if listening, UIApplication.shared.applicationState == .background, now.timeIntervalSince(lastKeyboard) > Self.keyboardGone { cancel() }
        } else if armed, now > armedUntil {
            disarm()
        }
    }

    private func audio(_ data: Data, level: Float) {
        guard listening else { return }
        sentBytes += data.count
        if ready { send(audio: data) } else if pending.count < 300 { pending.append(data) }   // up to 30 s while connecting
        state.level = level
        publish(throttled: true)
    }

    // MARK: a dictation

    func start() {
        // finishing (Done, Turn Off Mic): its words are still coming back, and a new dictation would take their place
        guard armed, enabled, state.phase != .finishing else { return }
        closeSocket()
        armedUntil = Date().addingTimeInterval(Self.armFor)
        started = Date()
        state = Dictation.State(session: Int(started.timeIntervalSince1970 * 1000), phase: .connecting)
        order = []; live = [:]; finals = [:]; committed = []; pending = []; sentBytes = 0; ready = false; stopWhenReady = false
        retried = false
        listening = true
        publish()
        if let key = OpenAIKey.load() {   // the user's own key: straight to OpenAI, no minutes counted
            hosted = false
            var r = URLRequest(url: URL(string: "wss://api.openai.com/v1/realtime?intent=transcription")!)
            r.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
            connect(r, session: state.session)
        } else {
            hosted = true
            connectHosted(session: state.session)
        }
    }

    /// Vikey Voice: the relay, with the subscription's or the app's App Store transaction. Audio waits in `pending`.
    private func connectHosted(session: Int) {
        Task {
            let c = await VoicePlan.shared.credential()
            guard state.session == session, state.phase == .connecting || state.phase == .listening || state.phase == .finishing else { return }
            guard let c else { fail(.network, detail: "App Store"); return }
            connect(VoiceRelay.request("v1/realtime", c, websocket: true), session: session)
        }
    }

    /// Done talking: OpenAI finishes the text.
    func stop() {
        guard state.phase == .connecting || state.phase == .listening else { return }
        listening = false
        guard sentBytes >= 4800 else { finish(); return }   // under 0.1 s of audio: nothing to say
        // still connecting (or the relay's credentials still coming): the audio waits in `pending`, sent once ready
        if ready { send(json: Self.commit) } else { stopWhenReady = true }
        state.phase = .finishing; state.level = 0
        publish()
        finishTimer?.invalidate()
        finishTimer = Timer.scheduledTimer(withTimeInterval: 10, repeats: false) { [weak self] _ in MainActor.assumeIsolated { self?.finishDeadline() } }
    }

    /// Ten seconds after Done: the text so far goes in. If the audio never reached OpenAI, that's a failure, not an
    /// empty dictation.
    private func finishDeadline() {
        guard state.phase == .finishing else { return }
        if ready || !order.isEmpty { finish() } else { fail(.network, detail: "timeout") }
    }

    /// A failure that no longer applies (`.noKey` once a key is saved): back to "Microphone off". Any other failure,
    /// e.g. a newer attempt's `.noMic`, stays.
    func clearFailure(_ f: Dictation.Failure) {
        guard state.phase == .failed, state.failure == f else { return }
        state = Dictation.State(session: state.session, phase: .idle)
        publish()
    }

    func cancel() {
        beginning += 1
        guard state.phase != .idle, state.phase != .done, state.phase != .failed else { return }
        listening = false
        closeSocket()
        state = Dictation.State(session: state.session, phase: .idle)
        publish()
        endKeepRunning()
    }

    /// Turn Off Mic while OpenAI is still finishing: with the microphone off, iOS may suspend the app as soon as the
    /// user leaves it, before the last words come back (or the 10 s timer fires). A background task keeps it running
    /// until finish() or fail(); if iOS ends it first, the text so far goes in.
    private func keepRunning() {
        guard finishTask == .invalid else { return }
        let session = state.session
        finishTask = UIApplication.shared.beginBackgroundTask(withName: "Dictation finish") { [weak self] in
            MainActor.assumeIsolated {   // only the dictation it was for
                guard let self else { return }
                if self.state.session == session, self.state.phase == .finishing { self.finish() } else { self.endKeepRunning() }
            }
        }
    }

    private func endKeepRunning() {
        guard finishTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(finishTask)
        finishTask = .invalid
    }

    /// The final text: OpenAI's completed transcripts, or what came live if one didn't come.
    private func finish() {
        finishTimer?.invalidate(); finishTimer = nil
        listening = false
        let text = Dictation.combine(order.map { finals[$0] ?? live[$0] ?? "" })
        closeSocket()
        armedUntil = Date().addingTimeInterval(Self.armFor)
        state.phase = .done; state.text = text; state.level = 0
        publish()
        endKeepRunning()
        if hosted { Task { await VoicePlan.shared.refreshUsage() } }
    }

    private func fail(_ f: Dictation.Failure, detail: String? = nil) {
        let active = state.phase == .connecting || state.phase == .listening || state.phase == .finishing
        listening = false
        closeSocket()
        if !active { state.session = Int(Date().timeIntervalSince1970 * 1000) }   // a new one, so the keyboard sees it
        state.phase = .failed; state.failure = f; state.detail = detail; state.level = 0
        publish()
        endKeepRunning()
    }

    // MARK: OpenAI (Realtime API, transcription session, over a WebSocket)

    private func connect(_ r: URLRequest, session: Int) {
        let ws = URLSession.shared.webSocketTask(with: r)
        ws.maximumMessageSize = 4 << 20
        socket = ws
        ws.resume()
        if !hosted { send(json: Dictation.sessionUpdate) }   // the relay sends its own
        receive(ws, session: session)
    }

    private func receive(_ ws: URLSessionWebSocketTask, session: Int) {
        ws.receive { [weak self] result in
            DispatchQueue.main.async { MainActor.assumeIsolated {
                guard let self, self.socket === ws, self.state.session == session else { return }
                switch result {
                case .success(let m):
                    if case .string(let s) = m { self.handle(s) }
                    self.receive(ws, session: session)
                case .failure(let e):
                    guard self.state.phase == .connecting || self.state.phase == .listening || self.state.phase == .finishing else { return }
                    let code = (ws.response as? HTTPURLResponse)?.statusCode
                    if self.hosted, code == 401, !self.retried {
                        // A plan that ended, was refunded or was upgraded is refused: once more, with what StoreKit has
                        // now (the new plan, or the free minutes). No AppTransaction.refresh(): it asks the user to
                        // sign in to their Apple Account, which isn't for the middle of dictation.
                        self.retried = true
                        self.closeSocket(keepDeadline: true)   // Done already pressed: still ends on time
                        Task {
                            await VoicePlan.shared.reloadSubscription()
                            self.connectHosted(session: session)
                        }
                    }
                    else if self.hosted, code == 401 || code == 403 { self.fail(.server, detail: "Vikey Voice \(code ?? 0)") }
                    else if code == 401 || code == 403 { self.fail(.badKey) }
                    else if self.state.phase == .finishing { self.finish() }
                    else { self.fail(.network, detail: e.localizedDescription) }
                }
            } }
        }
    }

    private func handle(_ s: String) {
        guard let ev = Dictation.event(s) else { return }
        switch ev {
        case .ready:
            guard !ready else { return }
            ready = true
            if state.phase == .connecting { state.phase = .listening }
            for d in pending { send(audio: d) }
            pending = []
            if stopWhenReady { stopWhenReady = false; send(json: Self.commit) }
            publish()
        case .delta(let item, let text):
            if !order.contains(item) { order.append(item) }   // a delta can come after its item's commit
            live[item, default: ""] += text
            state.text = Dictation.combine(order.map { finals[$0] ?? live[$0] ?? "" })
            publish(throttled: true)
        case .committed(let item):
            committed.insert(item)
            if !order.contains(item) { order.append(item) }
        case .completed(let item, let text):
            if !order.contains(item) { order.append(item) }
            finals[item] = text
            if state.phase == .finishing, committed.allSatisfy({ finals[$0] != nil }) { finish() }
            else { state.text = Dictation.combine(order.map { finals[$0] ?? live[$0] ?? "" }); publish() }
        case .usage(let u):
            VoicePlan.shared.update(usage: u)
        case .error(let code, let message):
            if code == "vikey_quota" || code == "vikey_session_limit" {   // out of minutes, or 10 minutes in one go
                if order.isEmpty && state.phase != .finishing { fail(code == "vikey_quota" ? .quota : .server, detail: message) }
                else { finish() }   // the relay sent the last words first: they go in; the next mic tap says why
            }
            else if code == "vikey_upstream" { fail(.network, detail: message) }
            else if code == "invalid_api_key" { fail(.badKey) }
            else if state.phase == .finishing { finish() }   // e.g. nothing in the buffer to commit
            else { fail(.server, detail: message) }
        }
    }

    static let commit = #"{"type":"input_audio_buffer.commit"}"#

    private func send(audio: Data) {
        send(json: #"{"type":"input_audio_buffer.append","audio":""# + audio.base64EncodedString() + #""}"#)
    }

    private func send(json: String) {
        socket?.send(.string(json)) { _ in }
    }

    private func closeSocket(keepDeadline: Bool = false) {
        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
        ready = false
        if !keepDeadline { finishTimer?.invalidate(); finishTimer = nil }
    }

    // MARK: the state file

    /// Writes the state for the keyboard and tells it. Level and live-text updates at most ~12 times a second.
    private func publish(throttled: Bool = false) {
        let now = Date()
        if throttled, now.timeIntervalSince(lastWrite) < 0.08 { return }
        lastWrite = now
        state.updated = now.timeIntervalSince1970
        Dictation.write(state)
        Dictation.post(Dictation.changed)
    }
}

/// The microphone's buffers as 24 kHz mono 16-bit PCM (what OpenAI takes), with their level. Runs on the audio thread.
final class AudioTap: @unchecked Sendable {
    var onAudio: (@Sendable (Data, Float) -> Void)?
    private var converter: AVAudioConverter?
    private let out = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 24000, channels: 1, interleaved: true)!

    func prepare(from format: AVAudioFormat) { converter = AVAudioConverter(from: format, to: out) }

    func process(_ buffer: AVAudioPCMBuffer) {
        guard let converter, buffer.frameLength > 0 else { return }
        let capacity = AVAudioFrameCount(Double(buffer.frameLength) * out.sampleRate / buffer.format.sampleRate) + 32
        guard let o = AVAudioPCMBuffer(pcmFormat: out, frameCapacity: capacity) else { return }
        var given = false
        var error: NSError?
        converter.convert(to: o, error: &error) { _, status in
            if given { status.pointee = .noDataNow; return nil }
            given = true; status.pointee = .haveData; return buffer
        }
        guard error == nil, o.frameLength > 0, let p = o.int16ChannelData?[0] else { return }
        let n = Int(o.frameLength)
        var sum: Double = 0
        for i in 0..<n { let v = Double(p[i]) / 32768; sum += v * v }
        let db = 20 * log10(max(sqrt(sum / Double(n)), 1e-6))
        let level = Float(min(max((db + 55) / 45, 0), 1))   // -55 dB silent, -10 dB loud
        onAudio?(Data(bytes: p, count: n * 2), level)
    }
}
