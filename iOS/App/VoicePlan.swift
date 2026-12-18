import StoreKit
import SwiftUI

/// Vikey Voice in the App Store: the subscription the user has (if any), the plans for sale, and the minutes left on
/// Vikey's relay. Without a subscription the app's own App Store transaction gets the free minutes. People with their
/// own OpenAI key don't use any of this.
@MainActor
final class VoicePlan: ObservableObject {
    static let shared = VoicePlan()

    /// The plans for sale, cheapest first (empty until the App Store answers).
    @Published private(set) var products: [Product] = []
    /// The active Vikey Voice subscription: its product and signed transaction (what the relay checks).
    @Published private(set) var subscription: (product: String, jws: String)?
    /// Minutes used and allowed, from the relay, for the plan above (cleared when the plan changes).
    @Published private(set) var usage: VoiceRelay.Usage?
    /// The relay was asked at least once (answered or not): Settings stops showing a spinner.
    @Published private(set) var usageAsked = false
    /// The plans sheet, shown from the app's root (RootView), so a redraw of the screen asking for it can't close it.
    @Published var paywallShown = false { didSet { if paywallShown, !oldValue { boughtInSheet = false; hadAtOpen = subscription != nil } } }
    /// Since the plans sheet opened: a purchase went through.
    private(set) var boughtInSheet = false
    private var hadAtOpen = false

    private var updates: Task<Void, Never>?
    /// The first look at the subscription: until it's done, `subscription` nil doesn't mean "none".
    private var firstLoad: Task<Void, Never>?
    /// Moves on with every new minutes reading and plan change: an older answer from the relay is dropped.
    private var usageGeneration = 0

    /// At launch: follow purchases, renewals and refunds made anywhere (another device, Settings, Ask to Buy).
    func start() {
        guard updates == nil else { return }
        updates = Task { [weak self] in
            for await r in Transaction.updates {
                if case .verified(let t) = r { await t.finish() }
                await self?.refresh()
            }
        }
        let first = Task { await loadSubscription() }
        firstLoad = first
        Task { await first.value; await refreshUsage() }
    }

    /// The subscription now, then the minutes.
    func refresh() async {
        await loadSubscription()
        await refreshUsage()
    }

    /// The subscription now; the minutes follow without being waited for (a reconnect shouldn't wait on them).
    func reloadSubscription() async {
        await loadSubscription()
        Task { await refreshUsage() }
    }

    private func loadSubscription() async {
        var found: (String, String)?
        for await r in Transaction.currentEntitlements {
            guard case .verified(let t) = r, VoiceRelay.products.contains(t.productID), t.revocationDate == nil,
                  (t.expirationDate ?? .distantFuture) > Date() else { continue }
            found = (t.productID, r.jwsRepresentation)
        }
        if found?.0 != subscription?.product {   // another plan: its minutes aren't the old plan's
            usageGeneration += 1
            usage = nil
        }
        subscription = found.map { (product: $0.0, jws: $0.1) }
    }

    /// The plans sheet closed: true if the user bought or restored a plan there (the out-of-minutes screen goes on).
    func gotPlanInSheet() async -> Bool {
        await refresh()   // a restore doesn't come through Transaction.updates
        return subscription != nil && (boughtInSheet || !hadAtOpen)
    }

    func purchased() async {
        boughtInSheet = true
        await refresh()
    }

    func loadProducts() async {
        guard products.isEmpty, let p = try? await Product.products(for: VoiceRelay.products) else { return }
        products = p.sorted { $0.price < $1.price }
    }

    /// What the relay checks: the subscription, else the app's own transaction plus this device (free minutes).
    func credential() async -> VoiceRelay.Credential? {
        #if DEBUG   // with the local relay: the free-plan JWS and install id serve.ts printed (-VoiceRelayJWS, -VoiceRelayInstall)
        if let j = UserDefaults.standard.string(forKey: "VoiceRelayJWS") {
            // -VoiceRelayDelay <s>: the credential comes late (a slow App Store), to test Done before it
            let late = UserDefaults.standard.double(forKey: "VoiceRelayDelay")
            if late > 0 { try? await Task.sleep(for: .seconds(late)) }
            return VoiceRelay.Credential(jws: j, install: UserDefaults.standard.string(forKey: "VoiceRelayInstall"), subscription: false)
        }
        #endif
        await firstLoad?.value   // just launched: a subscriber must not go out on the free minutes
        if let s = subscription { return VoiceRelay.Credential(jws: s.jws, install: nil, subscription: true) }
        guard let a = try? await AppTransaction.shared else { return nil }
        return VoiceRelay.Credential(jws: a.jwsRepresentation, install: AppStore.deviceVerificationID?.uuidString, subscription: false)
    }

    /// Asks the relay for the minutes. Only with voice typing on and no key of the user's own (the relay isn't used
    /// otherwise: nothing goes out).
    func refreshUsage() async {
        guard VKSettings.defaults.bool(forKey: VKSettings.Key.dictation), OpenAIKey.load() == nil else { return }
        defer { usageAsked = true }
        usageGeneration += 1
        let mine = usageGeneration
        guard let c = await credential(),
              let (data, response) = try? await URLSession.shared.data(for: VoiceRelay.request("v1/usage", c)),
              (response as? HTTPURLResponse)?.statusCode == 200,
              mine == usageGeneration else { return }   // a newer reading, or another plan, came meanwhile
        usage = VoiceRelay.usage(data)
    }

    /// The relay's reading during a dictation: newer than any answer still on its way.
    func update(usage u: VoiceRelay.Usage) {
        usageGeneration += 1
        usage = u
    }

    /// The plan's name for Settings.
    var planName: LocalizedStringKey {
        switch subscription?.product {
        case VoiceRelay.products[0]: return "Gói tuần"
        case VoiceRelay.products[1]: return "Gói tháng"
        case VoiceRelay.products[2]: return "Gói năm"
        default: return "Miễn phí"
        }
    }
}

/// The Vikey Voice plans (App Store's own subscription screen: prices, trial, restore, terms).
struct VoicePaywall: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SubscriptionStoreView(groupID: VoiceRelay.group) {
            VStack(spacing: 10) {
                Image(systemName: "waveform").font(.system(size: 40, weight: .semibold)).foregroundStyle(Color.brand)
                Text("Vikey Voice").font(.largeTitle.weight(.bold))
                Text("Nói tiếng Việt hoặc tiếng Anh, chữ hiện ngay trên bàn phím.")   // the key isn't offered (only in the hidden menu)
                    .multilineTextAlignment(.center).foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)   // Change plan squeezed it to "…and the text a…"
            }
            .padding(.horizontal, 24)
        }
        .subscriptionStoreControlStyle(.prominentPicker)
        .storeButton(.visible, for: .restorePurchases)
        .subscriptionStorePolicyDestination(url: URL(string: "https://vikey.app/privacy")!, for: .privacyPolicy)
        .subscriptionStorePolicyDestination(url: URL(string: "https://www.apple.com/legal/internet-services/itunes/dev/stdeula/")!, for: .termsOfService)
        .onInAppPurchaseCompletion { _, result in
            if case .success(.success) = result { await VoicePlan.shared.purchased(); dismiss() }
        }
        .tint(Color.brand)
    }
}
