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
    /// Minutes used and allowed, from the relay.
    @Published var usage: VoiceRelay.Usage?
    /// The relay was asked at least once (answered or not): Settings stops showing a spinner.
    @Published private(set) var usageAsked = false
    /// The plans sheet, shown from the app's root (RootView), so a redraw of the screen asking for it can't close it.
    @Published var paywallShown = false

    private var updates: Task<Void, Never>?

    /// At launch: follow purchases, renewals and refunds made anywhere (another device, Settings, Ask to Buy).
    func start() {
        guard updates == nil else { return }
        updates = Task { [weak self] in
            for await r in Transaction.updates {
                if case .verified(let t) = r { await t.finish() }
                await self?.refresh()
            }
        }
        Task { await refresh() }
    }

    /// The subscription now, then the minutes.
    func refresh() async {
        var found: (String, String)?
        for await r in Transaction.currentEntitlements {
            guard case .verified(let t) = r, VoiceRelay.products.contains(t.productID), t.revocationDate == nil,
                  (t.expirationDate ?? .distantFuture) > Date() else { continue }
            found = (t.productID, r.jwsRepresentation)
        }
        subscription = found.map { (product: $0.0, jws: $0.1) }
        await refreshUsage()
    }

    func loadProducts() async {
        guard products.isEmpty, let p = try? await Product.products(for: VoiceRelay.products) else { return }
        products = p.sorted { $0.price < $1.price }
    }

    /// What the relay checks: the subscription, else the app's own transaction plus this device (free minutes).
    func credential() async -> VoiceRelay.Credential? {
        #if DEBUG   // with the local relay: the free-plan JWS and install id serve.ts printed (-VoiceRelayJWS, -VoiceRelayInstall)
        if let j = UserDefaults.standard.string(forKey: "VoiceRelayJWS") {
            return VoiceRelay.Credential(jws: j, install: UserDefaults.standard.string(forKey: "VoiceRelayInstall"), subscription: false)
        }
        #endif
        if let s = subscription { return VoiceRelay.Credential(jws: s.jws, install: nil, subscription: true) }
        guard let a = try? await AppTransaction.shared else { return nil }
        return VoiceRelay.Credential(jws: a.jwsRepresentation, install: AppStore.deviceVerificationID?.uuidString, subscription: false)
    }

    /// The relay turned the app's transaction down (e.g. an old cached one): ask the App Store for a fresh one.
    func refreshAppTransaction() async {
        _ = try? await AppTransaction.refresh()
    }

    /// Asks the relay for the minutes. Only for people without their own key (the relay isn't used otherwise).
    func refreshUsage() async {
        guard OpenAIKey.load() == nil else { return }
        defer { usageAsked = true }
        guard let c = await credential(),
              let (data, response) = try? await URLSession.shared.data(for: VoiceRelay.request("v1/usage", c)),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return }
        usage = VoiceRelay.usage(data)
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
            if case .success(.success) = result { await VoicePlan.shared.refresh(); dismiss() }
        }
        .tint(Color.brand)
    }
}
