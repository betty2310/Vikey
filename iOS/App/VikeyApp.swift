import SwiftUI

@main
struct VikeyApp: App {
    init() {
        VKSettings.register()
        VoicePlan.shared.start()    // Vikey Voice purchases and renewals
    }
    var body: some Scene {
        WindowGroup { RootView() }
    }
}

struct RootView: View {
    @AppStorage("didOnboard") private var didOnboard = false
    @Environment(\.openURL) private var openURL
    @ObservedObject private var dictation = DictationService.shared
    @ObservedObject private var plan = VoicePlan.shared
    var body: some View {
        Group {
            if didOnboard || ProcessInfo.processInfo.arguments.contains("-SkipOnboarding") {
                MainView()
            } else {
                OnboardingView { didOnboard = true }
            }
        }
        // Under the voice screen nothing takes the keyboard: a field focused before (Try the keyboard) would bring
        // Vikey's keyboard up over the screen and hide it (Tony, 2026-12-16)
        .disabled(dictation.showScreen)
        // The keyboard's nudge: vikey://review (the App Store's review page). Its mic: vikey://dictate.
        .onOpenURL { url in
            if url.scheme == "vikey", url.host == "dictate" {
                if url.path == "/fix" { dictation.openedToFix() } else { dictation.openedFromKeyboard() }
            }
            else { ReviewPrompt.handle(url, openURL: openURL) }
        }
        .safeAreaInset(edge: .bottom) { MicOnBar() }   // the microphone is on: one tap turns it off, on any screen
        // Over the whole app, already there as Vikey appears: not a sheet sliding up over it (Tony, 2026-12-16)
        .overlay { if dictation.showScreen { DictationScreen() } }
        // Vikey Voice's plans, from Settings or the out-of-minutes screen. Here, at the root and after .disabled,
        // so nothing redrawing under it closes it, and it isn't disabled with the content under the voice screen.
        .sheet(isPresented: $plan.paywallShown, onDismiss: { dictation.paywallClosed() }) { VoicePaywall() }
    }
}
