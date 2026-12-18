import CoreHaptics
import UIKit

/// One short, crisp tick per key. A Core Haptics engine is started when the keyboard opens and kept
/// running, so each tick plays right away: UIImpactFeedbackGenerator wakes the vibration motor lazily,
/// which made ticks land late and sometimes feel doubled (Tony, build 16-17). Falls back to it when
/// Core Haptics isn't available, or isn't running yet.
///
/// Core Haptics calls wait for the haptics server, so they all run on `queue`, never on the main thread: starting
/// the engine in viewWillAppear could hold a new keyboard up (Tony, 2026-12-18: in Spotlight one took 18 s to come
/// up, with the last keys frozen on screen meanwhile).
final class KeyHaptics {
    /// One for the process (not one per opening), draining what each call autoreleases.
    private static let queue = DispatchQueue(label: "vikey.haptics", qos: .userInteractive, autoreleaseFrequency: .workItem)
    /// Asked once: the answer doesn't change.
    private static let supported = CHHapticEngine.capabilitiesForHardware().supportsHaptics
    private var queue: DispatchQueue { Self.queue }
    private var engine: CHHapticEngine?            // queue only
    private var player: CHHapticPatternPlayer?     // queue only
    private var ready = false                      // main only: the engine runs, with a player
    private var playing = false                    // main only: a tick on its way (a slow server doesn't pile them up)
    private var active = false                     // main only: between start() and stop()
    /// Main only: each start() and stop() begins a new one, so an answer from an earlier one (a slow start that
    /// ends after the keyboard went away) changes nothing (CodeRabbit on #185).
    private var generation = 0
    private let fallback = UIImpactFeedbackGenerator(style: .light)

    func start() {
        fallback.prepare()
        guard Self.supported else { return }
        active = true
        ready = false
        generation += 1
        let g = generation
        queue.async { [weak self] in self?.startEngine(g) }
    }

    func stop() {
        let wasActive = active
        active = false
        ready = false
        generation += 1
        guard wasActive else { return }
        queue.async { [weak self] in self?.engine?.stop(completionHandler: nil) }
    }

    func tick() {
        guard ready else { fallbackTick(); return }
        guard !playing else { return }
        playing = true
        let g = generation
        queue.async { [weak self] in
            let ok = (try? self?.player?.start(atTime: CHHapticTimeImmediate)) != nil
            DispatchQueue.main.async {
                guard let self else { return }
                self.playing = false
                if !ok, g == self.generation { self.fallbackTick() }   // this key still gets one; the next tries again
            }
        }
    }

    private func fallbackTick() {
        fallback.impactOccurred(intensity: 0.75)
        fallback.prepare()
    }

    /// On `queue`, for generation `g`.
    private func startEngine(_ g: Int) {
        guard Self.supported else { return }
        do {
            if engine == nil {
                let e = try CHHapticEngine()
                e.playsHapticsOnly = true
                e.isAutoShutdownEnabled = false
                e.resetHandler = { [weak self] in   // the server restarted
                    guard let self else { return }
                    self.queue.async { self.player = nil }   // a player from before a reset doesn't work after it
                    DispatchQueue.main.async {
                        self.ready = false
                        guard self.active else { return }    // hidden: the next start() makes a new one
                        let g = self.generation
                        self.queue.async { self.startEngine(g) }
                    }
                }
                e.stoppedHandler = { [weak self] _ in DispatchQueue.main.async { self?.ready = false } }
                engine = e
            }
            try engine?.start()
            if player == nil {
                let tick = CHHapticEvent(eventType: .hapticTransient, parameters: [
                    CHHapticEventParameter(parameterID: .hapticIntensity, value: 0.4),
                    CHHapticEventParameter(parameterID: .hapticSharpness, value: 0.55)], relativeTime: 0)
                player = try engine?.makePlayer(with: CHHapticPattern(events: [tick], parameters: []))
            }
            setReady(player != nil, g)
        } catch {
            engine = nil; player = nil
            setReady(false, g)
        }
    }

    private func setReady(_ on: Bool, _ g: Int) {
        DispatchQueue.main.async { [weak self] in
            guard let self, g == self.generation else { return }
            self.ready = on
        }
    }
}
