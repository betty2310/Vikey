import UIKit

/// Back to the app being typed in, right after the keyboard's mic opened Vikey to turn the microphone on (Tony,
/// 2026-12-16: close Vikey right away, as Wispr Flow does, so nobody has to go back by hand).
///
/// iOS has no public way to do this. Two private pieces, each checked before use; without them the screen asks the
/// user to go back by hand, as before:
/// - which app the keyboard shows in: `_UIRemoteKeyboards.currentState.sourceBundleIdentifier` (UIKit);
/// - opening that app as it was, like tapping its icon: `LSApplicationWorkspace.openApplicationWithBundleID:`.
/// Not used: iOS's own "◀ <app>" link (`UIApplication._systemNavigationAction` stays nil in a scene-based app) and
/// apps' own links (`messages://` opens a new message instead of the conversation).
final class HostReturn: NSObject {
    static let shared = HostReturn()

    private var keyboards: NSObject?
    private var host: String?
    private var seen = Date.distantPast

    /// At launch: from now on, note which app the keyboard shows in (it comes ~0.6 s after a launch by the keyboard).
    func start() {
        dispatchPrecondition(condition: .onQueue(.main))
        guard keyboards == nil, let cls = NSClassFromString("_UIRemoteKeyboards") as? NSObject.Type else { return }
        let shared = NSSelectorFromString("sharedRemoteKeyboards")
        guard cls.responds(to: shared), let k = cls.perform(shared)?.takeUnretainedValue() as? NSObject,
              k.responds(to: NSSelectorFromString("currentState")) else { return }
        keyboards = k
        k.addObserver(self, forKeyPath: "currentState", options: [.initial, .new], context: nil)
    }

    override func observeValue(forKeyPath keyPath: String?, of object: Any?, change: [NSKeyValueChangeKey: Any]?, context: UnsafeMutableRawPointer?) {
        let state = change?[.newKey] as? NSObject
        let sel = NSSelectorFromString("sourceBundleIdentifier")
        let id = state?.responds(to: sel) == true ? state?.perform(sel)?.takeUnretainedValue() as? String : nil
        DispatchQueue.main.async { self.saw(id) }
    }

    private func saw(_ id: String?) {
        guard let id, !id.isEmpty, !id.hasPrefix("com.devuap.vikey") else { return }
        host = id; seen = Date()
    }

    /// The app being typed in (its bundle id), if Vikey can go back to it. `since`: when the keyboard opened Vikey.
    /// iOS tells Vikey the app a moment after it opens: look for up to 2.5 s.
    @MainActor func target(since: Date) async -> String? {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-NoHostReturn") { return nil }   // simulator checks: no way back
        #endif
        guard workspace() != nil else { return nil }
        for _ in 0..<25 {
            if let host, seen > since.addingTimeInterval(-10) { return host }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return nil
    }

    /// Opens that app as it was (same screen, same text field). true: on its way there.
    @MainActor func go(_ bundleID: String) -> Bool {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-HostReturnFails") { return false }   // simulator checks: iOS says no
        #endif
        guard let (ws, open) = workspace() else { return false }
        typealias Open = @convention(c) (NSObject, Selector, NSString) -> Bool
        return unsafeBitCast(ws.method(for: open), to: Open.self)(ws, open, bundleID as NSString)
    }

    private func workspace() -> (NSObject, Selector)? {
        let open = NSSelectorFromString("openApplicationWithBundleID:")
        guard let cls = NSClassFromString("LSApplicationWorkspace") as? NSObject.Type,
              let ws = cls.perform(NSSelectorFromString("defaultWorkspace"))?.takeUnretainedValue() as? NSObject,
              ws.responds(to: open) else { return nil }
        return (ws, open)
    }
}
