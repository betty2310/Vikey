// Types the messages of keys.py into the engine.
//   type choices WORDS.tsv > CHOICES.tsv      the plain-letter words that Telex changes, with what it makes of them: the ones that data.py saw 15
//                                             times or more, and the ones of the suggestion bar's word files
//   type inputs FILE.keys OUT.f32 [BIN]       what the scorer's formulas see at every unclear word, and the right answer (for train.py)
//   type say FILE.keys [BIN] [--rules] [--start en]      types the messages as the Android app does and prints them
//   type check FILE.keys [BIN] [--rules] [--start en] [--forget 0.2] [--show 20]
//                                             the same, and counts the words that end up wrong. --rules: without the scorer;
//                                             --start: the language that every message starts in (Vietnamese); --forget: how often the
//                                             keyboard loses the context after a word (a cursor move, a picked suggestion)
//   type cases cases.tsv [BIN]                keys, and what the field must show after them
#include "common.h"
#include <chrono>
#include <cstring>
#include <map>
#include <set>

struct Unit { char kind; std::string keys, text; };      // W a word, S a character between words, X one without a key

static std::vector<std::vector<Unit>> readKeys(const char* path) {
    std::vector<std::vector<Unit>> messages; char line[4096]; FILE* f = fopen(path, "r");
    if (!f) { fprintf(stderr, "no %s\n", path); exit(1); }
    while (fgets(line, sizeof line, f)) {
        line[strcspn(line, "\n")] = 0;
        if (line[0] == 'M') { messages.emplace_back(); continue; }
        char* tab = line[1] ? strchr(line + 2, '\t') : nullptr; Unit u{line[0], "", ""};
        if (tab) { u.keys = std::string(line + 2, tab - line - 2); u.text = tab + 1; } else if (line[1]) u.text = line + 2;
        messages.back().push_back(u);
    }
    fclose(f); return messages;
}

/** A word typed in Vietnamese mode. False when the scorer has nothing to say about it: a key that Telex doesn't know, or a doubled tone key,
 *  which switches to English at once ("miss"). */
static bool typeWord(const std::string& keys, AutoSwitchWord& w) {
    vLanguage = 1; startNewSession(); vAutoSwitchForget(); vAutoSwitchRequest = -1;
    for (char c : keys) {
        Uint16 key; bool shift; if (!keyFor(c, key, shift)) return false;
        vKeyHandleEvent(vKeyEvent::Keyboard, vKeyEventState::KeyDown, key, shift ? 1 : 0, false);
        if (vAutoSwitchRequest == 0) return false;
    }
    return vAutoSwitchCurrentWord(w);
}

static void choices(const char* path) {
    std::set<std::string> words; char line[256]; FILE* f = fopen(path, "r");
    while (fgets(line, sizeof line, f)) { char* tab = strchr(line, '\t'); if (tab && atoi(tab) >= 15) words.insert(std::string(line, tab - line)); }
    fclose(f);
    for (auto& name : {WORDS_VI, WORDS_EN}) {
        const auto file = readFile(name); WordModel m; if (!m.open(file.first, file.second)) exit(1);
        for (uint32_t i = 0; i < m.words.n; i++) { const std::string w(m.words.blob + m.words.at[i], m.words.at[i + 1] - m.words.at[i]); words.insert(w.substr(0, w.find('\t'))); }
    }
    AutoSwitchWord w;
    for (auto& s : words)
        if (s.size() >= 2 && s.size() <= 16 && std::all_of(s.begin(), s.end(), [](char c) { return c >= 'a' && c <= 'z'; }) && typeWord(s, w) && w.tel != w.raw)
            printf("%s\t%s\n", w.raw.c_str(), w.tel.c_str());
}

static void inputs(const std::vector<std::vector<Unit>>& messages, const char* path, const AutoSwitchScorer& scorer) {
    FILE* out = fopen(path, "wb"); long rows = 0, plain = 0;
    for (auto& m : messages) {
        AutoSwitchScorer::Context c = scorer.read(u"", 0);
        for (size_t i = 0; i < m.size(); i++) {
            if (m[i].kind != 'W') { scorer.addMark(c, m[i].kind == 'S' ? m[i].text[0] : u'~'); continue; }
            AutoSwitchWord w; float row[2 + AutoSwitchScorer::FIRST_INPUTS + AutoSwitchScorer::NEXT_INPUTS] = {0};
            if (typeWord(m[i].keys, w) && w.tel != w.raw && (m[i].text == w.tel || m[i].text == w.raw)) {
                row[0] = m[i].text == w.tel; row[1] = i + 2 < m.size() && m[i + 1].text == " " && m[i + 2].kind == 'W';
                scorer.inputs(c, w, row + 2); if (row[1]) scorer.nextInputs(c, w, m[i + 2].text, row + 2 + AutoSwitchScorer::FIRST_INPUTS);
                fwrite(row, sizeof row, 1, out); rows++; plain += !row[0];
            }
            scorer.addWord(c, m[i].text);
        }
    }
    fclose(out); printf("%s: %zu messages, %ld unclear words, %ld of them plain letters\n", path, messages.size(), rows, plain);
}

static std::vector<std::string> wordsOf(const std::u16string& text) {
    std::vector<std::string> words; size_t from = 0;
    for (size_t i = 0; i <= text.size(); i++) if (i == text.size() || !AutoSwitchScorer::isLetter(text[i])) { if (i > from) words.push_back(AutoSwitchScorer::lower(text, from, i)); from = i + 1; }
    return words;
}

/** "owiiii": a letter held down. Many people's keyboards leave the keys there, so what they wrote is no right answer. */
static bool isHeld(const std::string& w) {
    const size_t n = w.find_last_not_of("sfrxjw") + 1;
    return n >= 2 && w[n - 1] == w[n - 2] && ((n >= 3 && w[n - 3] == w[n - 1]) || strchr("iuyncghmpt", w[n - 1]));
}

static void check(const std::vector<std::vector<Unit>>& messages, const AutoSwitchScorer* scorer, int start, double forget, int show, bool say) {
    Field f; f.driver.setScorer(scorer); srand48(1);
    long words = 0, keys = 0, wrong[2][2] = {{0, 0}, {0, 0}}; std::map<std::string, long> what[2]; double seconds = 0;
    for (auto& m : messages) {
        f.driver.resetContext(); f.text.clear(); std::vector<std::string> want; std::vector<int> marked;      // -1: not counted (Telex can't type "café")
        AutoSwitchWord w;
        for (auto& u : m) if (u.kind == 'W') { want.push_back(u.text); marked.push_back(isHeld(u.text) ? -1 : u.text == AutoSwitchScorer::lower(utf16(u.keys), 0, u.keys.size()) ? 0 : typeWord(u.keys, w) && w.tel == u.text ? 1 : -1); }
        vLanguage = start; f.driver.resetContext();
        const auto begin = std::chrono::steady_clock::now();
        for (auto& u : m) {
            for (char c : u.kind == 'W' ? u.keys : u.kind == 'S' ? u.text : "~") { f.type(c); keys++; }
            if (u.kind == 'W' && forget > 0 && drand48() < forget) f.driver.resetContext();
        }
        f.pause(); seconds += std::chrono::duration<double>(std::chrono::steady_clock::now() - begin).count();
        if (say) { printf("%s\n", utf8(f.text).c_str()); continue; }
        const std::vector<std::string> got = wordsOf(f.text); words += want.size();
        if (got.size() != want.size()) continue;      // a mark of another script
        for (size_t i = 0; i < want.size(); i++) if (got[i] != want[i] && marked[i] >= 0) { wrong[marked[i]][i + 1 == want.size()]++; what[marked[i]][want[i] + " > " + got[i]]++; }
    }
    if (say) return;
    printf("%zu messages, %ld words, %.1f us per key\n", messages.size(), words, seconds / keys * 1e6);
    for (int vietnamese : {1, 0}) {
        printf("%s: %ld, and %ld at the end of a message\n", vietnamese ? "Vietnamese words broken" : "plain words changed", wrong[vietnamese][0], wrong[vietnamese][1]);
        std::vector<std::pair<long, std::string>> most; for (auto& x : what[vietnamese]) most.push_back({-x.second, x.first});
        std::sort(most.begin(), most.end()); for (int i = 0; i < show && i < (int)most.size(); i++) printf("  %ld %s\n", -most[i].first, most[i].second.c_str());
    }
}

/** Runs cases.tsv. True when all pass. */
static bool cases(const char* path, const AutoSwitchScorer* scorer) {
    int all = 0, passed = 0; char line[1024]; FILE* f = fopen(path, "r");
    if (!f) { fprintf(stderr, "no %s\n", path); exit(1); }
    while (fgets(line, sizeof line, f)) {
        line[strcspn(line, "\n")] = 0; if (line[0] == '#' || !line[0]) continue;
        std::vector<std::string> column(1); for (const char* c = line; *c; c++) if (*c == '\t') column.emplace_back(); else column.back() += *c;
        Field field; field.driver.setScorer(scorer); vLanguage = atoi(column[0].c_str()); double now = 0;
        for (char c : column[1]) {
            now += .1;
            if (c == '~') field.pause(); else if (c == '#') { field.driver.manualSwitch(now); now += 10; } else if (c == '@') field.driver.resetContext(); else field.type(c == '|' ? '\n' : c, now);
        }
        std::string got = utf8(field.text); std::replace(got.begin(), got.end(), '\n', '|'); const int language = field.driver.sentenceLanguage();
        const bool ok = got == column[2] && language == atoi(column[3].c_str()); all++; passed += ok;
        if (!ok) printf("FAIL %s: got '%s' and %s, want '%s' (%s)\n", column[1].c_str(), got.c_str(), language ? "Vietnamese" : "English", column[2].c_str(), column[4].c_str());
    }
    fclose(f); printf("sentence cases: %d/%d pass\n", passed, all); return passed == all;
}

int main(int argc, char** argv) {
    const std::string mode = argc > 1 ? argv[1] : ""; std::string file = DATA; bool rules = false; int start = 1, show = 0; double forget = 0;
    if (mode == "choices" && argc > 2) { choices(argv[2]); return 0; }
    if (mode == "inputs" && argc > 3) { inputs(readKeys(argv[2]), argv[3], *loadScorer(argc > 4 ? argv[4] : file)); return 0; }
    if (mode == "cases" && argc > 2) return cases(argv[2], loadScorer(argc > 3 ? argv[3] : file)) ? 0 : 1;
    if ((mode != "check" && mode != "say") || argc < 3) { fprintf(stderr, "see the top of type.cpp\n"); return 1; }
    for (int i = 3; i < argc; i++) {
        const std::string a = argv[i];
        if (a == "--rules") rules = true; else if (a == "--start") start = strcmp(argv[++i], "en") ? 1 : 0; else if (a == "--forget") forget = atof(argv[++i]);
        else if (a == "--show") show = atoi(argv[++i]); else file = a;
    }
    check(readKeys(argv[2]), rules ? nullptr : loadScorer(file), start, forget, show, mode == "say");
}
