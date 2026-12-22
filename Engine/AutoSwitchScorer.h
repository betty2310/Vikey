//
//  AutoSwitchScorer.h
//  Vikey
//
//  Auto switch that reads the whole sentence (the Android app). A word that Telex changes has two readings: the letters
//  typed ("max") and their Vietnamese form ("mã"). The scorer weighs one against the other by the words before it, how
//  often people mean each of them in Vietnamese text, the order of the keys and the capitals. Above zero it is the
//  Vietnamese form. A second formula corrects the score once the next word is known.
//
//  It reads the suggestion bar's word files (SuggestVI.bin, SuggestEN.bin) and AutoSwitch.bin where they lie in memory:
//  nothing is parsed or copied. Tools/autoswitch/scorer builds AutoSwitch.bin and tests the scorer.
//  Driver.cpp asks it. Without a scorer (the other platforms) the rules in Engine.cpp decide, as before.
//

#ifndef AutoSwitchScorer_h
#define AutoSwitchScorer_h

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include "Engine.h"

/** The sections of a mapped file, one after the other. */
struct FileSections {
    const uint8_t *start, *p; size_t size;
    FileSections(const void* data, size_t bytes, size_t header) : start((const uint8_t*)data), p(start + header), size(bytes) {}
    template <class T> const T* take(size_t n) { const T* s = (const T*)p; p += n * sizeof(T); return s; }
    void align() { p = start + ((p - start + 3) & ~size_t(3)); }
    bool atEnd() const { return p == start + size; }
};

/** Words sorted by their bytes, one after the other in a blob; a tab ends the part to compare. */
struct WordList {
    uint32_t n = 0; const uint32_t* at = nullptr; const char* blob = nullptr;
    int find(const std::string& w) const {
        int lo = 0, hi = (int)n - 1;
        while (lo <= hi) {
            const int mid = (lo + hi) >> 1; const char* s = blob + at[mid]; size_t len = at[mid + 1] - at[mid];
            if (const void* tab = memchr(s, '\t', len)) len = (const char*)tab - s;
            int c = memcmp(s, w.data(), std::min(len, w.size()));
            if (!c) c = len < w.size() ? -1 : len > w.size() ? 1 : 0;
            if (!c) return mid;
            if (c < 0) lo = mid + 1; else hi = mid - 1;
        }
        return -1;
    }
};

/** One of the suggestion bar's word files (VKLM0002, read as SuggestLM.kt does): how likely a word is after two others. */
class WordModel {
    uint32_t nTri = 0; double total = 1;
    const uint32_t *uni, *biStart, *biTotal, *triKeys, *triStart, *triTotal;
    const float *biBeta, *triBeta; const uint16_t *biIds, *biCounts, *triIds, *triCounts;
    /** The share of `w` among the words counted after some others, or -1 when it never came there. */
    static double share(const uint16_t* ids, const uint16_t* counts, uint32_t from, uint32_t to, uint32_t all, int w) {
        const uint16_t* q = std::lower_bound(ids + from, ids + to, (uint16_t)w);
        return q != ids + to && *q == w ? (exp(counts[q - ids] / 2000.0) - .75) / all : -1;
    }
public:
    WordList words;
    /** Two tokens that aren't words. */
    int sentenceStart() const { return (int)words.n; }
    int comma() const { return (int)words.n + 1; }
    bool open(const void* data, size_t bytes) {
        if (bytes < 32 || memcmp(data, "VKLM0002", 8)) return false;
        uint32_t h[6]; memcpy(h, (const char*)data + 8, sizeof h);
        const uint32_t n = h[0], contexts = n + 2; nTri = h[1]; total = h[5];
        FileSections f(data, bytes, 32);
        words.n = n; words.at = f.take<uint32_t>(n + 1); words.blob = f.take<char>(h[4]); f.align();
        uni = f.take<uint32_t>(n);
        biStart = f.take<uint32_t>(contexts + 1); biTotal = f.take<uint32_t>(contexts); biBeta = f.take<float>(contexts);
        biIds = f.take<uint16_t>(h[2]); biCounts = f.take<uint16_t>(h[2]); f.align();
        triKeys = f.take<uint32_t>(nTri); triStart = f.take<uint32_t>(nTri + 1); triTotal = f.take<uint32_t>(nTri); triBeta = f.take<float>(nTri);
        triIds = f.take<uint16_t>(h[3]); triCounts = f.take<uint16_t>(h[3]); f.align();
        f.take<uint16_t>(64);   // the most common words, for the suggestion bar
        return f.atEnd();
    }
    double p(int w) const { return uni[w] / total; }
    /** After the tokens `before` and `last` (-1: not a word of this file). */
    double p(int w, int before, int last) const {
        if (last < 0) return p(w);
        double p2 = biTotal[last] ? share(biIds, biCounts, biStart[last], biStart[last + 1], biTotal[last], w) : p(w);
        if (p2 < 0) p2 = biBeta[last] * p(w);
        if (before < 0) return p2;
        const uint32_t key = (uint32_t)before << 16 | (uint32_t)last; const uint32_t* t = std::lower_bound(triKeys, triKeys + nTri, key);
        if (t == triKeys + nTri || *t != key) return p2;
        const size_t r = t - triKeys; const double p3 = share(triIds, triCounts, triStart[r], triStart[r + 1], triTotal[r], w);
        return p3 < 0 ? triBeta[r] * p2 : p3;
    }
};

/** AutoSwitch.bin (Tools/autoswitch/scorer/pack.py): how often Vietnamese text means each reading of an unclear word
 *  ("max" or "mã"), and next to which words; then the two formulas. */
class AutoSwitchFile {
public:
    /** Standardised inputs, one layer of rectified units, one number. */
    struct Formula {
        uint32_t inputs = 0, units = 0; const float *mean, *spread, *in, *bias, *out, *last;
        double run(const float* f) const {
            float x[32], sum = *last;
            for (uint32_t i = 0; i < inputs; i++) x[i] = (f[i] - mean[i]) / spread[i];
            for (uint32_t j = 0; j < units; j++) {
                float a = bias[j]; for (uint32_t i = 0; i < inputs; i++) a += in[j * inputs + i] * x[i];
                if (a > 0) sum += out[j] * a;
            }
            return sum;
        }
        void read(FileSections& f, uint32_t n, uint32_t h) {
            inputs = n; units = h; mean = f.take<float>(n); spread = f.take<float>(n);
            in = f.take<float>((size_t)n * h); bias = f.take<float>(h); out = f.take<float>(h); last = f.take<float>(1);
        }
    };
    WordList words; const uint32_t *seen = nullptr, *start = nullptr; const uint16_t* second = nullptr; const uint8_t* times = nullptr;
    Formula first, next;
    bool open(const void* data, size_t bytes, int firstInputs, int nextInputs) {
        if (bytes < 32 || memcmp(data, "VKAS0001", 8)) return false;
        uint32_t h[6]; memcpy(h, (const char*)data + 8, sizeof h);   // words, pairs, bytes of words, inputs of each formula, units
        if (h[3] != (uint32_t)firstInputs || h[4] != (uint32_t)nextInputs) return false;
        FileSections f(data, bytes, 32);
        words.n = h[0]; words.at = f.take<uint32_t>(h[0] + 1); words.blob = f.take<char>(h[2]); f.align();
        seen = f.take<uint32_t>(h[0]); start = f.take<uint32_t>(h[0] + 1);
        second = f.take<uint16_t>(h[1]); times = f.take<uint8_t>(h[1]); f.align();
        first.read(f, h[3], h[5]); next.read(f, h[4], h[5]);
        return f.atEnd();
    }
    double count(int w) const { return w < 0 ? 0 : seen[w]; }
    /** How often `b` came right after `a` (kept as round(17 ln n)). */
    double count(int a, int b) const {
        if (a < 0 || b < 0) return 0;
        const uint16_t *from = second + start[a], *to = second + start[a + 1], *q = std::lower_bound(from, to, (uint16_t)b);
        return q != to && *q == b ? exp(times[q - second] / 17.0) : 0;
    }
};

class AutoSwitchScorer {
    static constexpr double RARE = 1e-8;      // the chance of a word that a file doesn't have
    static constexpr double STAY = 0.96;      // how often the next word is in the language of this one
    /** How much a doubtful word leans to Vietnamese: a broken Vietnamese word is worse than a missed English one (Betty's
     *  choice, 2026-12-22). -0.15 changes the fewest English words and breaks about twice as many Vietnamese ones. */
    static constexpr double LEAN = 0.9;
    static constexpr double CAUTION = 4;      // "sex" for "sẽ" (will) embarrasses the writer, so it needs much more evidence than other words
    static constexpr double NEXT_MOST = 5;    // the most the next word can move a score
    static constexpr double TO_ENGLISH = 3, TO_VIETNAMESE = -2;   // the sentence's odds that move the next word's language
    static constexpr double CHOICE = 3;       // the evidence that the language on the VI/EN key counts for

    WordModel vi, en; AutoSwitchFile file;

    /** hoà -> hòa: the Vietnamese file was counted on text that mostly uses the older tone placement. */
    static bool otherTonePlace(const std::string& w, std::string& out) {
        static const char* const PAIRS[][2] = {{"oà","òa"},{"oá","óa"},{"oả","ỏa"},{"oã","õa"},{"oạ","ọa"},{"oè","òe"},{"oé","óe"},{"oẻ","ỏe"},{"oẽ","õe"},{"oẹ","ọe"},
                                               {"uỳ","ùy"},{"uý","úy"},{"uỷ","ủy"},{"uỹ","ũy"},{"uỵ","ụy"}};
        for (auto& p : PAIRS) {
            const size_t l = strlen(p[0]); if (w.size() < l || w.compare(w.size() - l, l, p[0])) continue;
            if (w[0] == 'q') return false;
            out = w.substr(0, w.size() - l) + p[1]; return true;
        }
        return false;
    }
    /** A word's places in the two suggestion files: vi2 with the tone on the other vowel. */
    struct Ids { int vi = -1, vi2 = -1, en = -1; bool any() const { return vi >= 0 || vi2 >= 0; } };
    Ids find(const std::string& w) const {
        Ids i; i.vi = vi.words.find(w); i.en = en.words.find(w);
        std::string o; if (otherTonePlace(w, o)) i.vi2 = vi.words.find(o);
        return i;
    }

public:
    static constexpr int FIRST_INPUTS = 24, NEXT_INPUTS = 11;

    /** The sentence up to a word. */
    struct Context {
        int v2 = -1, v1 = -1, e2 = -1, e1 = -1;    // the two tokens before it, in each suggestion file
        int prev = -1;                             // the one before it, in AutoSwitch.bin
        double lately = 0;                         // evidence for English, the last words first
        double english = 0;                        // the sentence's log odds of being English
        double last = 0; bool any = false;         // the evidence of the word before it, and whether there is one
    };

    bool open(const void* viData, size_t viBytes, const void* enData, size_t enBytes, const void* data, size_t bytes) {
        if (!vi.open(viData, viBytes) || !en.open(enData, enBytes) || !file.open(data, bytes, FIRST_INPUTS, NEXT_INPUTS)) return false;
        START = file.words.find("<s>"); COMMA = file.words.find("<,>"); OTHER = file.words.find("<o>");
        return true;
    }

    static bool isLetter(char16_t c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= 0xC0 && c <= 0x1EF9 && c != 0xD7 && c != 0xF7); }
    /** Where the word at the end of the text starts (the end when it doesn't end in a letter). */
    static size_t wordStart(const std::u16string& text) { size_t i = text.size(); while (i > 0 && isLetter(text[i - 1])) i--; return i; }
    /** Lowercase, as UTF-8. */
    static std::string lower(const std::u16string& s, size_t from, size_t to) {
        std::string o;
        for (size_t i = from; i < to; i++) {
            unsigned u = s[i];
            if (u >= 'A' && u <= 'Z') u += 32;
            else if (u >= 0xC0 && u <= 0xDE) u += 32;
            else if (u == 0x102 || u == 0x110 || u == 0x128 || u == 0x168 || u == 0x1A0 || u == 0x1AF || (u >= 0x1EA0 && u <= 0x1EF9 && !(u & 1))) u += 1;
            if (u < 0x80) o += (char)u;
            else if (u < 0x800) { o += (char)(0xC0 | u >> 6); o += (char)(0x80 | (u & 63)); }
            else { o += (char)(0xE0 | u >> 12); o += (char)(0x80 | ((u >> 6) & 63)); o += (char)(0x80 | (u & 63)); }
        }
        return o;
    }

    /** Whether a word is in the suggestion bar's files, which have many more words than the engine's lists. */
    bool knows(const std::string& w) const { return en.words.find(w) >= 0 || vi.words.find(w) >= 0; }

    /** The context at the end of the first `end` characters of a text, from the last 160 of them. `chosen`: the language
     *  that the writer chose for the words from `chosenAt` on (-1: none). */
    Context read(const std::u16string& text, size_t end, int chosen = -1, size_t chosenAt = 0) const {
        Context c = atStart(); size_t i = 0;
        if (end > 160) { i = end - 160; c.v1 = c.e1 = -1; c.prev = OTHER; while (i < end && isLetter(text[i])) i++; }   // not half a word
        if (chosen >= 0 && chosenAt == i) addChoice(c, chosen);
        for (size_t from = i; i <= end; i++) {
            if (i < end && isLetter(text[i])) continue;
            if (i > from) addWord(c, lower(text, from, i));
            if (i < end) addMark(c, text[i]);
            from = i + 1;
            if (chosen >= 0 && chosenAt == from) addChoice(c, chosen);
        }
        return c;
    }
    /** A finished word, lowercase, as it shows. */
    void addWord(Context& c, std::string w) const {
        if (w.size() > 1 && (unsigned char)w.back() < 0x80 && !knows(w)) {      // "ơiiii" counts as "ơi", "nhéee" as "nhé"
            const size_t held = w.find_last_not_of(w.back()) + 1;
            for (const size_t n : {held + 1, held}) if (n < w.size() && knows(w.substr(0, n))) { w.resize(n); break; }
        }
        const Ids i = find(w); addEvidence(c, within(log(inEnglish(c, i) / inVietnamese(c, i)), 6));
        push(c.v2, c.v1, i.vi >= 0 ? i.vi : i.vi2); push(c.e2, c.e1, i.en); c.prev = file.words.find(w);
    }
    /** A character that isn't a letter. */
    void addMark(Context& c, char16_t ch) const {
        if (ch == ' ' || ch == '\'') return;
        if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') { push(c.v2, c.v1, vi.sentenceStart()); push(c.e2, c.e1, en.sentenceStart()); c.prev = START; }
        else if (ch == ',' || ch == ';' || ch == ':') { push(c.v2, c.v1, vi.comma()); push(c.e2, c.e1, en.comma()); c.prev = COMMA; }
        else { c.v2 = c.v1 = c.e2 = c.e1 = -1; c.prev = OTHER; }
    }

    /** The language the next word starts in: 1 Vietnamese, 0 English. It stays `now` until the sentence is clear. */
    int language(const Context& c, int now) const { const double odds = nextOdds(c); return now == 1 ? (odds > TO_ENGLISH ? 0 : 1) : (odds < TO_VIETNAMESE ? 1 : 0); }

    /** The score of an unclear word after `c`: above 0 its Vietnamese form, below 0 the letters typed. */
    double score(const Context& c, const AutoSwitchWord& w) const { float f[FIRST_INPUTS]; inputs(c, w, f); return file.first.run(f) + LEAN + (w.raw == "sex" ? CAUTION : 0); }
    /** The same word's score once the next one is known (lowercase, as it shows; one space between them). */
    double scoreWithNext(const Context& c, const AutoSwitchWord& w, double score, const std::string& next) const {
        float f[NEXT_INPUTS]; nextInputs(c, w, next, f);
        return score + NEXT_MOST * tanh(file.next.run(f) / NEXT_MOST);
    }
    /** The same letters typed twice in a row are one word twice: what that adds to its score. People double "hí" and hardly ever "his". */
    double twice(const AutoSwitchWord& w) const {
        const int a = file.words.find(w.raw), b = file.words.find(w.tel);
        return -pairShift(file.count(a, a), file.count(b, b), log((file.count(a) + .5) / (file.count(b) + .5)));
    }
    /** What the first formula sees. */
    void inputs(const Context& c, const AutoSwitchWord& w, float* f) const {
        const Ids r = find(w.raw), t = find(w.tel); const double rv = inVietnamese(c, r), tv = inVietnamese(c, t), re = inEnglish(c, r);
        const double e = 1 / (1 + exp(-c.lately)); const int order = keyOrder(w.raw, w.tel), capitals = capitalsIn(w);
        const int a = file.words.find(w.raw), b = file.words.find(w.tel); const double meant = log((file.count(a) + .5) / (file.count(b) + .5));
        for (double x : {
            log(rv / tv), log(re / tv), log((1 - e) * rv + e * re) - log((1 - e) * tv + e * 1e-9), c.lately,
            log(alone(r) / alone(t)), log(std::max(r.en >= 0 ? en.p(r.en) : 0, RARE) / alone(t)),
            listed(w.en), listed(w.vn), double(order == 1), double(order == 2), double(order == 3), double(toneBeforeCoda(w.raw)),
            double(capitals == 1 && c.any), double(capitals == 2), double(r.en < 0 && r.vi < 0), double(!t.any()), double(!c.any), double(w.raw.size()),
            double(c.any && c.last > 2), double(c.any && c.last < -2), nextOdds(c),
            meant, log(1 + file.count(a) + file.count(b)), pairShift(file.count(c.prev, a), file.count(c.prev, b), meant),
        }) *f++ = (float)x;
    }
    /** What the second formula sees. */
    void nextInputs(const Context& c, const AutoSwitchWord& w, const std::string& next, float* f) const {
        Context raw = c, tel = c; addWord(raw, w.raw); addWord(tel, w.tel);
        const Ids n = find(next), r = find(w.raw), t = find(w.tel); const double tv = inVietnamese(tel, n);
        const int a = file.words.find(w.raw), b = file.words.find(w.tel), k = file.words.find(next); const double meant = log((file.count(a) + .5) / (file.count(b) + .5));
        for (double x : {
            log(inVietnamese(raw, n) / tv), log(inEnglish(raw, n) / tv), within(log(std::max(n.en >= 0 ? en.p(n.en) : 0, RARE) / alone(n)), 6),
            c.lately, nextOdds(c), double(r.en < 0 && r.vi < 0), double(!t.any()), double(w.raw.size()), pairShift(file.count(a, k), file.count(b, k), meant),
            drawn(en, r.en, n.en), drawn(vi, t.vi >= 0 ? t.vi : t.vi2, n.vi),
        }) *f++ = (float)x;
    }

private:
    int START = -1, COMMA = -1, OTHER = -1;    // the marks of AutoSwitch.bin
    static void addEvidence(Context& c, double odds) { c.last = odds; c.lately = within(.8 * c.lately + odds, 8); c.english = within(nextOdds(c) + odds, 12); c.any = true; }
    /** The language that the VI/EN key shows counts like a word of it. */
    static void addChoice(Context& c, int language) { addEvidence(c, language == 1 ? -CHOICE : CHOICE); }
    Context atStart() const { Context c; c.v1 = vi.sentenceStart(); c.e1 = en.sentenceStart(); c.prev = START; return c; }
    static double within(double x, double most) { return x < -most ? -most : x > most ? most : x; }
    static void push(int& before, int& last, int x) { before = x < 0 ? -1 : last; last = x; }
    /** The word's chance after `c`, as Vietnamese and as English. */
    double inVietnamese(const Context& c, const Ids& i) const { return std::max((i.vi >= 0 ? vi.p(i.vi, c.v2, c.v1) : 0) + (i.vi2 >= 0 ? vi.p(i.vi2, c.v2, c.v1) : 0), RARE); }
    double inEnglish(const Context& c, const Ids& i) const { return std::max(i.en >= 0 ? en.p(i.en, c.e2, c.e1) : 0, RARE); }
    double alone(const Ids& i) const { return std::max((i.vi >= 0 ? vi.p(i.vi) : 0) + (i.vi2 >= 0 ? vi.p(i.vi2) : 0), RARE); }
    /** The sentence's log odds of English for the word after it. */
    static double nextOdds(const Context& c) { const double s = 1 / (1 + exp(-c.english)), q = s * STAY + (1 - s) * (1 - STAY); return log(q / (1 - q)); }
    /** How much likelier the next word is right after this one than elsewhere: "week" after "last". */
    static double drawn(const WordModel& m, int word, int next) { return word >= 0 && next >= 0 ? within(log(m.p(next, -1, word) / m.p(next)), 8) : 0; }
    static double listed(int score) { return score <= -1000 ? -1.5 : (score + 10) / 10.0; }
    /** How much a neighbour moves the odds of the letters typed against what the two readings say alone. */
    static double pairShift(double raw, double tel, double meant) { return raw + tel > 0 ? log((raw + .5) / (tel + .5)) - meant : 0; }
    /** 0 none (or not the first letter), 1 "Max", 2 more than one. */
    static int capitalsIn(const AutoSwitchWord& w) {
        int n = 0; for (int i = 0; i < w.count; i++) if (w.keys[i] & CAPS_MASK) n++;
        return n > 1 ? 2 : n && (w.keys[0] & CAPS_MASK) ? 1 : 0;
    }

    // ---- the order of the keys ----
    static bool isVowel(char c) { return c && strchr("aeiouy", c); }
    static bool isTone(char c) { return c && strchr("sfrxj", c); }
    /** Whether the reading has a hat, a horn, a breve or a đ, and whether it has a đ. */
    static bool hasHat(const std::string& tel, bool& dd) {
        bool hat = dd = false;
        for (size_t i = 0; i < tel.size(); ) {
            const unsigned char c = tel[i]; unsigned u = c; int l = 1;
            if (c >= 0xE0) { u = (c & 15) << 12 | (tel[i + 1] & 63) << 6 | (tel[i + 2] & 63); l = 3; } else if (c >= 0x80) { u = (c & 31) << 6 | (tel[i + 1] & 63); l = 2; }
            i += l;
            if (u == 0x111) dd = hat = true;
            else if (u == 0xE2 || u == 0xEA || u == 0xF4 || u == 0x103 || u == 0x1A1 || u == 0x1B0 || (u >= 0x1EA4 && u <= 0x1EB7) || (u >= 0x1EBE && u <= 0x1EC7) ||
                     (u >= 0x1ED0 && u <= 0x1EE3) || (u >= 0x1EE8 && u <= 0x1EF1)) hat = true;
        }
        return hat;
    }
    /** aa ee oo dd, aw ow uw; the key at `skip` is left out. */
    static int hatPairs(const std::string& k, int skip = -1) {
        int n = 0;
        for (int i = 0; i + 1 < (int)k.size(); i++) {
            const char a = k[i], b = k[i + 1];
            if (i + 1 != skip && ((a == b && strchr("aeod", a)) || (b == 'w' && strchr("aou", a)))) n++;
        }
        return n;
    }
    /** How people would have to type the Vietnamese reading. 0: the usual way, the tone last or right before the last
     *  consonant. 1: the tone inside a group of vowels. 2: a hat after the last consonant. 3: hardly ever ("here" for "hể"). */
    static int keyOrder(const std::string& k, const std::string& tel) {
        int tone = -1, tones = 0; bool vowel = false; const int n = (int)k.size();
        for (int i = 0; i < n; i++) { if (vowel && isTone(k[i])) { if (tone < 0) tone = i; tones++; } if (isVowel(k[i])) vowel = true; }
        if (tones > 1) return 3;
        std::string rest = k; if (tone >= 0) rest.erase(tone, 1);
        bool dd, late = false;
        if (hasHat(tel, dd)) {
            const int side = hatPairs(rest); if (!side || (dd && rest.find("dd") == std::string::npos)) late = true;
            if (tone >= 0 && side && !hatPairs(rest, tone)) return 3;
        }
        if (late) return tone >= 0 && tone < n - 1 ? 3 : 2;
        return tone < 0 || tone == n - 1 || !isVowel(k[tone + 1]) ? 0 : 1;
    }
    /** "theset": the tone right before the last consonant. */
    static bool toneBeforeCoda(const std::string& k) {
        for (const char* c : {"t", "c", "p", "ch", "n", "ng", "nh", "m"}) {
            const size_t l = strlen(c), n = k.size();
            if (n >= l + 2 && !k.compare(n - l, l, c) && isTone(k[n - l - 1]) && (isVowel(k[n - l - 2]) || k[n - l - 2] == 'w')) return true;
        }
        return false;
    }
};

#endif
