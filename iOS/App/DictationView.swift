import SwiftUI
import UIKit

/// What the app shows when the keyboard's mic opened it (vikey://dictate): the microphone is ready, go back to the app
/// being typed in, where it's already listening. One layout whatever the microphone does, so nothing swaps
/// or jumps while the user reads it (Tony, 2026-12-16).
struct DictationScreen: View {
    @ObservedObject var service = DictationService.shared
    @State private var key = ""
    @State private var checking = false
    @State private var keyError: LocalizedStringKey?
    @AppStorage("debugMenu") private var debugMenu = false   // the user's own OpenAI key: only with the hidden menu on

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                content
                Spacer(minLength: 0)
                if service.state.phase != .failed, SwipeBackHint.available { SwipeBackHint() }
            }
            .padding(20)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("Đóng") { service.showScreen = false } }
            }
            .navigationTitle("Nhập bằng giọng nói")
            .navigationBarTitleDisplayMode(.inline)
        }
        .tint(Color.brand)
        .background(Color(.systemBackground).ignoresSafeArea())
    }

    @ViewBuilder private var content: some View {
        let s = service.state
        switch s.phase {
        case .failed where s.failure == .quota:
            quota
        case .failed where s.failure == .noMic:
            Label("Vikey cần dùng micro", systemImage: "mic.slash").font(.title3.weight(.semibold))
            Text("Bật Micro cho Vikey trong Cài đặt, rồi chạm micro trên bàn phím lần nữa.").foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button("Mở Cài đặt") { KeyboardStatus.openSettings() }.buttonStyle(.borderedProminent)
        case .failed:
            Label("Chưa nghe được", systemImage: "exclamationmark.triangle").font(.title3.weight(.semibold))
            Text(DictationText.failure(s.failure, detail: s.detail)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button("Thử lại") { service.begin() }.buttonStyle(.borderedProminent)
        case .connecting, .listening, .finishing, .done, .idle:
            mic(s)
        }
    }

    /// Just a message: the microphone is ready, go back. No words (they only ever show in the keyboard, the one place
    /// the user dictates) and no buttons (Tony, 2026-12-16). Vikey doesn't go back by itself: the private way to do that
    /// sent Tony's iPhone to the Home Screen (2026-12-16), so the user swipes back.
    private func mic(_ s: Dictation.State) -> some View {
        // Just opened by the keyboard, the microphone a moment from on: already says ready (no "off" flash)
        let starting = service.opening && (s.phase == .idle || s.phase == .done)
        let on = service.armed || starting
        return VStack(spacing: 14) {
            Image(systemName: on ? "mic.fill" : "mic.slash.fill")
                .font(.system(size: 30, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 72, height: 72)
                .background(Circle().fill(on ? Color.orange : Color(.systemGray3)))
                .padding(.top, 24)
            Text(on ? "Micro đã sẵn sàng" : "Micro đã tắt").font(.title2.weight(.bold))
            Text(on ? "Quay lại ứng dụng trước để bắt đầu nói." : "Chạm micro trên bàn phím để nói.")
                .font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
            // One tap to stop (opened from the orange mic indicator, say), high up: not where the thumb swipes back
            // along the bottom edge. Its place stays when the mic is off, so nothing moves (Tony, 2026-12-16).
            Button("Tắt micro", role: .destructive) { service.disarm() }
                .buttonStyle(.bordered).controlSize(.large).tint(.red)
                .padding(.top, 10)
                .opacity(on ? 1 : 0).disabled(!on)
        }
    }

    /// Vikey Voice's minutes ran out: a plan, or the user's own OpenAI key.
    private var quota: some View {
        VStack(spacing: 14) {
            Label("Hết phút Vikey Voice", systemImage: "hourglass").font(.title3.weight(.semibold))
            if let u = VoicePlan.shared.usage, let ends = u.periodEnds {
                Text("Phút mới từ \(ends.formatted(date: .abbreviated, time: .omitted)). Mua gói để nói tiếp ngay.")
                    .foregroundStyle(.secondary).multilineTextAlignment(.center)
            } else {
                Text("Mua gói để nói tiếp.").foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            // the sheet is the app root's (VoicePlan.paywallShown): attached here, a redraw would close it
            Button { VoicePlan.shared.paywallShown = true } label: { Text("Xem các gói").frame(maxWidth: .infinity) }
                .buttonStyle(.borderedProminent).controlSize(.large)
            if debugMenu { DisclosureGroup("Dùng khoá OpenAI của bạn") { keyForm.padding(.top, 8) } }
        }
    }

    private var keyForm: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("Thêm khoá OpenAI", systemImage: "key").font(.title3.weight(.semibold))
            Text("Vikey dùng khoá OpenAI API của bạn để chuyển giọng nói thành chữ. Tạo khoá tại platform.openai.com › API keys.")
                .foregroundStyle(.secondary)
            SecureField("sk-…", text: $key)
                .textContentType(.password).autocorrectionDisabled().textInputAutocapitalization(.never)
                .disabled(checking)
                .padding(12).background(RoundedRectangle(cornerRadius: 10).fill(Color(.secondarySystemBackground)))
            if let keyError { Text(keyError).font(.footnote).foregroundStyle(.red) }
            Button {
                Task {
                    let k = key   // the key that gets checked is the one saved
                    let offs = service.offs   // Turn Off Mic while checking: save the key, don't start
                    checking = true; keyError = nil
                    let r = await OpenAIKey.check(k)
                    checking = false
                    switch r {
                    case .ok:
                        OpenAIKey.save(k); key = ""
                        if service.offs == offs { service.begin() }   // the microphone may have gone off meanwhile:
                        else { service.clearFailure(.quota) }               // then "Microphone off", key saved
                    case .bad: keyError = "Khoá không đúng. Kiểm tra lại rồi dán lần nữa."
                    case .offline: keyError = "Không kết nối được OpenAI. Kiểm tra mạng rồi thử lại."
                    }
                }
            } label: {
                HStack { if checking { ProgressView() }; Text("Lưu và bắt đầu nói") }.frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).controlSize(.large)
            .disabled(key.trimmingCharacters(in: .whitespaces).isEmpty || checking)
        }
    }
}

/// While the microphone is on (iOS shows its orange dot), a bar at the bottom of every screen turns it off in one tap:
/// no looking for it in Settings (Tony, 2026-12-16).
struct MicOnBar: View {
    @ObservedObject var service = DictationService.shared
    var body: some View {
        Group {
            if service.armed {
                let phase = service.state.phase
                let listening = phase == .connecting || phase == .listening
                HStack(spacing: 12) {
                    Image(systemName: "mic.fill").font(.body.weight(.semibold)).foregroundStyle(.white)
                        .frame(width: 34, height: 34).background(Circle().fill(Color.orange))
                        .symbolEffect(.pulse, isActive: listening)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(listening ? String(localized: "Đang nghe") : String(localized: "Micro đang bật"))
                            .font(.subheadline.weight(.semibold))
                        if !listening && phase != .finishing {   // the idle timeout: it doesn't stop a dictation
                            Text("Tự tắt lúc \(service.armedUntil.formatted(date: .omitted, time: .shortened))")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength: 8)
                    Button("Tắt micro", role: .destructive) { service.disarm() }
                        .buttonStyle(.borderedProminent).tint(.red)
                }
                .padding(.leading, 8).padding(.trailing, 10).padding(.vertical, 8)
                .background(Capsule().fill(.regularMaterial).shadow(color: .black.opacity(0.18), radius: 10, y: 3))
                .padding(.horizontal, 16).padding(.bottom, 6)
                .frame(maxWidth: 560)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.snappy, value: service.armed)
    }
}

/// Settings › Voice input: the mic on the keyboard and the user's OpenAI key.
struct DictationSettings: View {
    @AppStorage(VKSettings.Key.dictation, store: VKSettings.defaults) private var on = false
    @ObservedObject var service = DictationService.shared
    @ObservedObject var plan = VoicePlan.shared
    @State private var saved = OpenAIKey.load()
    @State private var key = ""
    @State private var checking = false
    @State private var note: LocalizedStringKey?
    @AppStorage("debugMenu") private var debugMenu = false   // the OpenAI key box: only with the hidden menu on (Tony, 2026-12-16)

    var body: some View {
        Section {
            Toggle(isOn: $on) { Tip("Nhập bằng giọng nói", "Nút micro trên thanh gợi ý của bàn phím. Lần đầu, Vikey mở ứng dụng để bật micro (iOS chỉ cho ứng dụng bật micro khi đang mở), rồi quay lại ứng dụng bạn đang gõ. Sau đó micro sẵn sàng 5 phút, không cần mở lại. Cần Truy cập đầy đủ. Âm thanh chỉ được gửi đi từ lúc bạn chạm micro tới lúc bấm Xong.") }
            if on {
                if saved == nil {
                    LabeledContent {
                        if let u = plan.usage { Text("Còn \(u.minutesLeft)/\(u.minutesLimit) phút") } else if !plan.usageAsked { ProgressView() }
                    } label: {
                        Text("Vikey Voice")
                        Text(plan.planName)
                    }
                    // the sheet is the app root's: attached in this list, the minutes loading redrew the row and closed
                    // it right after it opened (Tony, 2026-12-16)
                    Button(plan.subscription == nil ? "Mua thêm phút" : "Đổi gói") { plan.paywallShown = true }
                }
                if let saved {
                    LabeledContent("Khoá OpenAI của bạn", value: OpenAIKey.masked(saved))
                    Button("Xoá khoá", role: .destructive) { OpenAIKey.save(nil); self.saved = nil; note = nil; Task { await plan.refreshUsage() } }
                } else if debugMenu {
                    SecureField("Khoá OpenAI (không bắt buộc)", text: $key)
                        .textContentType(.password).autocorrectionDisabled().textInputAutocapitalization(.never)
                        .disabled(checking)
                    if !key.trimmingCharacters(in: .whitespaces).isEmpty || checking {
                        Button {
                            Task {
                                let k = key
                                checking = true; note = nil
                                let r = await OpenAIKey.check(k)
                                checking = false
                                switch r {
                                case .ok: OpenAIKey.save(k); saved = OpenAIKey.load(); key = ""; note = "Đã lưu khoá."
                                case .bad: note = "Khoá không đúng. Kiểm tra lại rồi dán lần nữa."
                                case .offline: note = "Không kết nối được OpenAI. Kiểm tra mạng rồi thử lại."
                                }
                            }
                        } label: { HStack { Text("Lưu khoá"); if checking { Spacer(); ProgressView() } } }
                        .disabled(checking)
                    }
                }
            }
        } header: {
            Text("Giọng nói")
        } footer: {
            if on {
                VStack(alignment: .leading, spacing: 4) {
                    if let note { Text(note) }
                    if saved != nil {
                        Text("Dùng khoá của bạn: không tính phút Vikey Voice. Mô hình \(Dictation.model) của OpenAI, khoảng 0,017 USD mỗi phút nói, tính vào tài khoản OpenAI của bạn.")
                    } else {
                        Text("Vikey Voice gửi âm thanh qua máy chủ của Vikey tới OpenAI để chuyển thành chữ, không lưu lại.")
                    }
                }
            }
        }
        .onChange(of: on) { _, v in if !v { service.cancel(); service.disarm() } }   // off means off, right away
        .task(id: on) { if on { await plan.refresh() } }
    }
}

/// Swipe right along the bottom edge: iOS's way back to the app the user came from. A finger slides along a home bar
/// over and over, so the gesture is shown, not explained. Only on phones with that bar (none with a Home button).
struct SwipeBackHint: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    static var available: Bool {
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
        return (window?.safeAreaInsets.bottom ?? 0) > 0
    }

    var body: some View {
        VStack(spacing: 10) {
            TimelineView(.animation(paused: reduceMotion)) { context in
                Canvas { g, size in
                    let track: CGFloat = 150
                    let x0 = (size.width - track) / 2
                    let y = size.height / 2
                    g.fill(Path(roundedRect: CGRect(x: x0, y: y - 2.5, width: track, height: 5), cornerRadius: 2.5),
                           with: .color(.secondary.opacity(0.35)))
                    // 0…1 slide, then a pause; still in the middle when motion is reduced
                    let period = 2.2
                    let t = reduceMotion ? 0.5 : context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: period) / 1.4
                    guard t <= 1 else { return }
                    let p = t < 0.5 ? 2 * t * t : 1 - pow(-2 * t + 2, 2) / 2   // ease in-out
                    let fade = reduceMotion ? 1 : min(1, t * 8, (1 - t) * 8)
                    let x = x0 + 14 + (track - 28) * p
                    g.fill(Path(CGRect(x: x0 + 14, y: y - 2.5, width: x - x0 - 14, height: 5)),
                           with: .color(Color.brand.opacity(0.35 * fade)))
                    let finger = CGRect(x: x - 15, y: y - 15, width: 30, height: 30)
                    g.fill(Path(ellipseIn: finger), with: .color(Color.brand.opacity(0.9 * fade)))
                    g.stroke(Path(ellipseIn: finger), with: .color(.white.opacity(0.9 * fade)), lineWidth: 2.5)
                }
            }
            .frame(height: 34)
            Label("Vuốt sang phải ở cạnh dưới để quay lại", systemImage: "arrow.right")
                .labelStyle(.titleAndIcon).font(.footnote.weight(.medium)).foregroundStyle(.secondary)
        }
        .padding(.bottom, 4)
        .accessibilityElement(children: .combine)
    }
}
