//
//  Driver.h
//  Vikey
//
//  Everything a platform keeps around the engine, without the platform: the English-mode word
//  buffer, auto switch both ways, the end-of-word fix after a doubled tone key, Backspace undo of
//  an auto-fix, and the pause after a manual switch. A keyboard sends keys in and applies the
//  returned edits. Used by the iOS keyboard and by the simulator (so the simulator tests it).
//  Mirrors App/Core/VikeyCore.mm, which does the same inside the macOS event tap.
//

#ifndef VikeyDriver_h
#define VikeyDriver_h

#include "Engine.h"
#include "AutoSwitchScorer.h"
#include <string>
#include <unordered_map>

struct VKEdit {
    int deleteCount = 0;      // characters to delete before the cursor
    std::u16string text;      // then insert this
    bool languageChanged = false;
    bool undone = false;      // Backspace put a word back to the keys typed: it deleted none of them
};

/** What this writer meant by the same letters before: a number for every word corrected by hand, added to its score. */
class AutoSwitchMemory {
    std::unordered_map<std::string, float> words;
public:
    bool changed = false;     // since the platform last saved it
    double shift(const std::string& raw) const { auto i = words.find(raw); return i == words.end() ? 0 : i->second; }
    /** The score the word had, and the reading the writer put in its place. */
    void corrected(const std::string& raw, double score, bool vietnamese);
    std::string save() const;                  // "max -4.2\n..."
    void load(const std::string& saved);
};

class VikeyDriver {
public:
    VikeyDriver();
    /** A key press (letters, digits, punctuation, KEY_SPACE, KEY_RETURN, KEY_DELETE). now: seconds, any clock. */
    VKEdit press(Uint16 key, bool shift, double now = 0);
    /** The user switched language by hand (VI/EN key). */
    void manualSwitch(double now = 0);
    /** Set the language without counting as a manual switch (start of a field). */
    void setLanguage(int language);
    int language() const { return vLanguage; }
    /** The cursor moved or the text field changed: nothing to look back on, the next word starts fresh. */
    void resetContext();
    /** Pause auto switch for this many seconds after a manual switch (0 = off). */
    double pauseAfterManual = 5;
    /** The user's auto switch setting (the pause turns the engine's switch off temporarily). */
    bool autoSwitch = true;
    int autoSwitches = 0, undos = 0;

    // With a scorer (AutoSwitchScorer.h; Android), the whole sentence decides the unclear words, not the engine's rules.
    void setScorer(const AutoSwitchScorer* s);
    AutoSwitchMemory memory;
    bool learns = true;       // off in private fields: a correction there leaves no trace
    /** Before a key or a pause: the text before the cursor as the app has it, its last FOLLOWS characters or all of it.
     *  The scorer reads the sentence there after anything the driver didn't see (a cursor move, a paste, a picked suggestion). */
    void follow(const std::u16string& before);
    static constexpr size_t FOLLOWS = 200;
    /** The typing stopped for a moment: decides the word being typed as if a space had come (a message's last word gets none). */
    VKEdit pause();
    /** Delete is held: it only deletes, and doesn't put back the word that auto switch has just changed. */
    void dropUndo() { undoActive = false; }
    /** The language of the sentence. A single word may be typed in the other one (language()). */
    int sentenceLanguage() const { return home < 0 ? vLanguage : home; }
    /** The language to go on in after this text (a word that wasn't typed was added). */
    int languageAfter(const std::u16string& before) const;

private:
    vKeyHookState* H;
    Uint32 enKeys[MAX_BUFF]; int enCount = 0; bool enValid = true; bool enAfterDouble = false;
    Uint32 prevKeys[2][MAX_BUFF]; int prevCounts[2] = {0, 0}; int prevN = 0;
    bool prevRestored = false;   // prevKeys[0] was put back to English by auto switch (D35)
    bool undoActive = false, undoBreakGone = false; int undoRemove = 0; int undoLanguage = 1; std::u16string undoText;
    Uint32 undoKeys[MAX_BUFF]; int undoKeyCount = 0;   // keys of the original word (English can go on typing it)
    Uint32 undoneKeys[MAX_BUFF]; int undoneCount = 0;  // the word Backspace put back: finished unchanged, it stays
    double pauseUntil = 0; bool paused = false;
    bool tapped = false;         // VI/EN went to English in this field, and no word has ended since
    /** The word that VI/EN was tapped for: an English one stays, also once the pause is over (D21). Not when its Vietnamese
     *  form scores 15 points more, so it is 30 times as common: "cos" becomes "có", "max" stays. */
    bool keepsEnglish(const AutoSwitchWord& w) const { return tapped && w.en != -1000 && w.vn - w.en < 15; }
    void engineOutput(VKEdit& e, Uint16 key, bool shift);
    void rememberFix(int corrected, Uint16 key, bool shift);
    void switchTo(int lang);
    void updatePause(double now);
    VKEdit pressRules(Uint16 key, bool shift, double now);

    // ---- with a scorer ----
    const AutoSwitchScorer* scorer = nullptr;
    struct Choice : AutoSwitchWord { bool on = false, twice = false; size_t at = 0; double score = 0; std::u16string text; };   // text: as the app shows it
    std::u16string line;                       // the text before the cursor
    int home = -1;                             // the sentence's language while a word is typed in the other one; -1: the same
    int chosen = -1; size_t chosenAt = 0;      // the language chosen for the words from there on: with the VI/EN key, or English at the start of a text
    AutoSwitchScorer::Context context, contextOfLast; bool contextOk = false;   // the words before this one, and before the last one
    Choice last;                               // the word before this one, while the next word can still change it
    std::u16string gone; size_t goneAt = 0;    // a word Backspace went into: how it was, where it starts
    int undoHome = 1;                          // the sentence's language when the word that Backspace puts back began
    bool putBack = false;                      // Backspace has just put the word back: it stays
    bool held = false;                         // a letter of the word is held down ("nhéee"): it stays too
    VKEdit pressScored(Uint16 key, bool shift, double now);
    void letterTyped(size_t at);
    void letterDeleted(size_t at, int sentence);
    void wordEnded(Choice& word, size_t at, Uint16 key);
    void scoreWord(Choice& w, size_t at);
    bool reviseLast(const Choice& word, size_t& at);
    void contextTo(size_t at);
    bool readWord(AutoSwitchWord& w, size_t at) const;
    bool learnFix(size_t at);
    void startMode(int language);
    void showLetters(const AutoSwitchWord& w, size_t at);
    std::u16string typeAgain(const Uint32* keys, int n);
};

#endif
