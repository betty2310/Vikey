import SwiftUI
import UIKit

/// What the app shows when the keyboard's mic opened it (vikey://dictate) and Vikey couldn't go straight back: it's
/// listening, what it hears, and the way back to the app being typed in. One layout whatever the microphone does, so
/// nothing swaps or jumps while the user reads it (Tony, 2026-12-16).
struct DictationScreen: View {
    @ObservedObject var service = DictationService.shared
    @Environment(\.dismiss) private var dismiss
    @State private var key = ""
    @State private var checking = false
    @State private var keyError: LocalizedStringKey?

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                content
                Spacer(minLength: 0)
            }
            .padding(20)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("Đóng") { dismiss() } }
            }
            .navigationTitle("Nhập bằng giọng nói")
            .navigationBarTitleDisplayMode(.inline)
        }
        .tint(Color.brand)
    }

    @ViewBuilder private var content: some View {
        let s = service.state
        switch s.phase {
        case .failed where s.failure == .noKey:
            keyForm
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

    private func mic(_ s: Dictation.State) -> some View {
        // Just opened by the keyboard, the microphone a moment from listening: already looks it (no "off" flash, and
        // not a previous dictation's text)
        let starting = !service.backKnown && (s.phase == .idle || s.phase == .done)
        let on = service.armed || starting, listening = starting || s.phase == .connecting || s.phase == .listening
        let text = starting ? "" : s.text
        let title: LocalizedStringKey = listening ? "Đang nghe" : s.phase == .finishing ? "Đang hoàn tất…" : on ? "Micro đang bật" : "Micro đã tắt"
        let hint: LocalizedStringKey = listening ? "Hãy nói…" : "Chạm micro trên bàn phím để nói."
        return VStack(spacing: 16) {
            Image(systemName: on ? "mic.fill" : "mic.slash.fill")
                .font(.system(size: 30, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 72, height: 72)
                .background(Circle().fill(on ? Color.orange : Color(.systemGray3)))
                .symbolEffect(.pulse, isActive: listening)
                .padding(.top, 8)
            Text(title).font(.title2.weight(.bold))
            LevelMeter(level: s.level, active: s.phase == .listening).frame(height: 28).opacity(on ? 1 : 0.3)
            ScrollView {
                Group { if text.isEmpty { Text(hint).foregroundStyle(.secondary) } else { Text(text).textSelection(.enabled) } }
                    .font(.title3)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(14)
            .frame(height: 150)
            .background(RoundedRectangle(cornerRadius: 14).fill(Color(.secondarySystemBackground)))
            back.frame(height: 52)
            Button("Tắt micro", role: .destructive) { service.disarm() }
                .frame(height: 32)
                .opacity(on ? 1 : 0).disabled(!on)
        }
    }

    /// The way back: a button when Vikey knows the app, else how to swipe back. Its place stays empty while Vikey
    /// is still finding out (a moment after it opens), so the button fades in instead of pushing anything.
    private var back: some View {
        ZStack {
            if let t = service.backTo {
                Button {
                    if HostReturn.shared.go(t) { service.showScreen = false }
                } label: {
                    Text("Quay lại ứng dụng").frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent).controlSize(.large)
            } else if service.backKnown {
                Text("Để quay lại, vuốt sang phải ở cạnh dưới màn hình.")
                    .font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
        }
        .animation(.easeOut(duration: 0.2), value: service.backKnown)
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
                        else { service.clearFailure(.noKey) }               // then "Microphone off", key saved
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

/// Bars that move with the microphone's level.
struct LevelMeter: View {
    var level: Float
    var active: Bool
    @State private var history: [Float] = Array(repeating: 0, count: 28)
    var body: some View {
        HStack(alignment: .center, spacing: 3) {
            ForEach(history.indices, id: \.self) { i in
                Capsule().fill(Color.brand.opacity(active ? 0.9 : 0.35))
                    .frame(width: 4, height: max(4, CGFloat(history[i]) * 44))
            }
        }
        .animation(.easeOut(duration: 0.1), value: history)
        .onChange(of: level) { _, l in history = Array(history.dropFirst()) + [l] }
    }
}

/// Settings › Voice input: the mic on the keyboard and the user's OpenAI key.
struct DictationSettings: View {
    @AppStorage(VKSettings.Key.dictation, store: VKSettings.defaults) private var on = false
    @ObservedObject var service = DictationService.shared
    @State private var saved = OpenAIKey.load()
    @State private var key = ""
    @State private var checking = false
    @State private var note: LocalizedStringKey?

    var body: some View {
        Section {
            Toggle(isOn: $on) { Tip("Nhập bằng giọng nói", "Nút micro trên thanh gợi ý của bàn phím. Lần đầu, Vikey mở ứng dụng để bật micro (iOS chỉ cho ứng dụng bật micro khi đang mở); bạn quay lại ứng dụng đang gõ (vuốt sang phải ở cạnh dưới màn hình, hoặc chạm ◀) và nói. Sau đó micro sẵn sàng 5 phút, không cần mở lại. Cần Truy cập đầy đủ. Âm thanh chỉ được gửi tới OpenAI, bằng khoá của bạn, từ lúc bạn chạm micro tới lúc bấm Xong.") }
            if on {
                if let saved {
                    LabeledContent("Khoá OpenAI", value: OpenAIKey.masked(saved))
                    Button("Xoá khoá", role: .destructive) { OpenAIKey.save(nil); self.saved = nil; note = nil }
                } else {
                    SecureField("Khoá OpenAI API (sk-…)", text: $key)
                        .textContentType(.password).autocorrectionDisabled().textInputAutocapitalization(.never)
                        .disabled(checking)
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
                    .disabled(key.trimmingCharacters(in: .whitespaces).isEmpty || checking)
                }
            }
        } header: {
            Text("Giọng nói")
        } footer: {
            if on {
                VStack(alignment: .leading, spacing: 4) {
                    if let note { Text(note) }
                    Text("Dùng mô hình \(Dictation.model) của OpenAI, khoảng 0,017 USD mỗi phút nói, tính vào tài khoản OpenAI của bạn. Tạo khoá tại platform.openai.com.")
                }
            }
        }
        .onChange(of: on) { _, v in if !v { service.cancel(); service.disarm() } }   // off means off, right away
    }
}
