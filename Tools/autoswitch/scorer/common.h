// What the programs here share: the engine's settings, keys, text and the scorer's files. Run them from this folder.
#include "Driver.h"
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

int vLanguage = 1, vSwitchKeyStatus = 0, vCheckSpelling = 1, vUseModernOrthography = 1, vRestoreIfWrongSpelling = 1,
    vFixRecommendBrowser = 1, vUseSmartSwitchKey = 0, vOtherLanguage = 0, vAutoSwitchByTyping = 1;

/** The key of a character, as in vikey_jni.cpp. False for one that the engine doesn't know. */
static bool keyFor(char c, Uint16& key, bool& shift) {
    static const Uint16 letters[26] = {KEY_A,KEY_B,KEY_C,KEY_D,KEY_E,KEY_F,KEY_G,KEY_H,KEY_I,KEY_J,KEY_K,KEY_L,KEY_M,KEY_N,KEY_O,KEY_P,KEY_Q,KEY_R,KEY_S,KEY_T,KEY_U,KEY_V,KEY_W,KEY_X,KEY_Y,KEY_Z};
    static const Uint16 digits[10] = {KEY_0,KEY_1,KEY_2,KEY_3,KEY_4,KEY_5,KEY_6,KEY_7,KEY_8,KEY_9};
    static const struct { char c; Uint16 key; bool shift; } marks[] = {
        {' ', KEY_SPACE, false}, {'\n', KEY_RETURN, false}, {',', KEY_COMMA, false}, {'.', KEY_DOT, false}, {';', KEY_SEMICOLON, false}, {':', KEY_SEMICOLON, true},
        {'?', KEY_SLASH, true}, {'/', KEY_SLASH, false}, {'!', KEY_1, true}, {'\'', KEY_QUOTE, false}, {'"', KEY_QUOTE, true}, {'(', KEY_9, true}, {')', KEY_0, true}, {'-', KEY_MINUS, false}};
    shift = c >= 'A' && c <= 'Z';
    if (shift || (c >= 'a' && c <= 'z')) { key = letters[(c | 32) - 'a']; return true; }
    if (c >= '0' && c <= '9') { key = digits[c - '0']; return true; }
    for (auto& m : marks) if (m.c == c) { key = m.key; shift = m.shift; return true; }
    return false;
}

static std::string utf8(const std::u16string& s) {
    std::string o;
    for (char16_t c : s) {
        if (c < 0x80) o += (char)c;
        else if (c < 0x800) { o += (char)(0xC0 | c >> 6); o += (char)(0x80 | (c & 63)); }
        else { o += (char)(0xE0 | c >> 12); o += (char)(0x80 | ((c >> 6) & 63)); o += (char)(0x80 | (c & 63)); }
    }
    return o;
}

static std::u16string utf16(const std::string& s) {
    std::u16string o;
    for (size_t i = 0; i < s.size(); ) {
        const unsigned char c = s[i];
        if (c < 0x80) { o += (char16_t)c; i++; }
        else if (c < 0xE0) { o += (char16_t)((c & 31) << 6 | (s[i + 1] & 63)); i += 2; }
        else { o += (char16_t)((c & 15) << 12 | (s[i + 1] & 63) << 6 | (s[i + 2] & 63)); i += 3; }
    }
    return o;
}

static const std::string DATA = "../../../Android/app/src/main/assets/AutoSwitch.bin", WORDS_VI = "../../../Android/app/src/main/assets/SuggestVI.bin", WORDS_EN = "../../../Android/app/src/main/assets/SuggestEN.bin";

/** A file in memory, for good. */
static std::pair<const void*, size_t> readFile(const std::string& name) {
    FILE* f = fopen(name.c_str(), "rb");
    if (!f) { fprintf(stderr, "no %s\n", name.c_str()); exit(1); }
    fseek(f, 0, SEEK_END); const size_t bytes = ftell(f); rewind(f);
    void* data = new uint32_t[bytes / 4 + 1];
    if (fread(data, 1, bytes, f) != bytes) exit(1);
    fclose(f); return {data, bytes};
}

static const AutoSwitchScorer* loadScorer(const std::string& autoSwitch = DATA) {
    static AutoSwitchScorer scorer; const auto vi = readFile(WORDS_VI), en = readFile(WORDS_EN), data = readFile(autoSwitch);
    if (!scorer.open(vi.first, vi.second, en.first, en.second, data.first, data.second)) { fprintf(stderr, "the scorer can't read its files\n"); exit(1); }
    return &scorer;
}

/** A text field: what the driver's edits make of the keys. */
struct Field {
    VikeyDriver driver; std::u16string text;
    void apply(const VKEdit& e) { text.resize(text.size() - std::min(text.size(), (size_t)e.deleteCount)); text += e.text; }
    /** One key as the app sends it: with the text before the cursor, for the scorer. */
    void type(char c, double now = 0) {
        Uint16 key; bool shift;
        driver.follow(text.substr(text.size() - std::min(text.size(), VikeyDriver::FOLLOWS)));
        if (c == '<') apply(driver.press(KEY_DELETE, false, now));
        else if (keyFor(c, key, shift)) apply(driver.press(key, shift, now));
        else { driver.resetContext(); text += (char16_t)(unsigned char)c; }
    }
    void pause() { driver.follow(text.substr(text.size() - std::min(text.size(), VikeyDriver::FOLLOWS))); apply(driver.pause()); }
};
