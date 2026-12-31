//
//  Driver.cpp
//  Vikey
//

#include "Driver.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>

static Uint16 letterKeys[26] = {KEY_A,KEY_B,KEY_C,KEY_D,KEY_E,KEY_F,KEY_G,KEY_H,KEY_I,KEY_J,KEY_K,KEY_L,KEY_M,KEY_N,
                                KEY_O,KEY_P,KEY_Q,KEY_R,KEY_S,KEY_T,KEY_U,KEY_V,KEY_W,KEY_X,KEY_Y,KEY_Z};
static bool isLetterKey(Uint16 key) { for (Uint16 k : letterKeys) if (k == key) return true; return false; }
static bool isMark(Uint16 key) { return key == KEY_S || key == KEY_F || key == KEY_R || key == KEY_X || key == KEY_J || key == KEY_W; }
static bool isWhitespace(Uint16 key) { return key == KEY_SPACE || key == KEY_RETURN || key == KEY_ENTER || key == KEY_TAB; }
static bool isWordStart(Uint16 key, bool shift) {
    return isWhitespace(key) || (key == KEY_9 && shift) || key == KEY_LEFT_BRACKET || key == KEY_QUOTE ||
           (vAutoSwitchScorer && (key == KEY_SLASH || key == KEY_MINUS));   // the scorer: ăn/uống
}
static char16_t charOf(Uint32 d) { return (d & CHAR_CODE_MASK) ? (char16_t)(d & 0xFFFF) : (char16_t)keyCodeToCharacter(d); }
static char16_t typedChar(Uint16 key, bool shift) {
    if (key == KEY_RETURN || key == KEY_ENTER) return u'\n';
    return keyCodeToCharacter(key | (shift ? CAPS_MASK : 0));
}

VikeyDriver::VikeyDriver() { H = (vKeyHookState*)vKeyInit(); }

void VikeyDriver::engineOutput(VKEdit& e, Uint16 key, bool shift) {
    e.deleteCount = H->backspaceCount;
    for (int i = H->newCharCount - 1; i >= 0; i--) e.text.push_back(charOf(H->charData[i]));
    if (H->code == vRestore || H->code == vRestoreAndStartNewSession) { char16_t ch = typedChar(key, shift); if (ch) e.text.push_back(ch); }
    if (H->code == vRestoreAndStartNewSession) startNewSession();
}

void VikeyDriver::rememberFix(int corrected, Uint16 key, bool shift) {
    undoActive = false;
    char16_t brk = typedChar(key, shift);
    if (!brk || brk == u'\n' || vAutoSwitchUndoCount <= 0 || corrected <= 0) return;
    //only a fix of the last word is undone; one that also fixed earlier words stays (D20)
    for (int x = 0; x < vAutoSwitchUndoCount; x++)
        if ((vAutoSwitchUndoData[x] & 0xFFFF) == KEY_SPACE && !(vAutoSwitchUndoData[x] & CHAR_CODE_MASK)) return;
    undoText.clear();
    for (int x = 0; x < vAutoSwitchUndoCount; x++) undoText.push_back(charOf(vAutoSwitchUndoData[x]));
    //like the Mac: Backspace takes the break key too, the cursor ends up at the end of the original word
    undoKeyCount = 0;
    for (int x = 0; x < vAutoSwitchUndoCount && x < MAX_BUFF; x++) {
        if (vAutoSwitchUndoData[x] & CHAR_CODE_MASK) { undoKeyCount = 0; break; }
        undoKeys[undoKeyCount++] = vAutoSwitchUndoData[x];
    }
    undoRemove = corrected + 1;
    undoLanguage = vLanguage;
    undoBreakGone = false;
    undoActive = true;
}

void VikeyDriver::switchTo(int lang) { vLanguage = lang; startNewSession(); vAutoSwitchForget(); autoSwitches++; }

void VikeyDriver::updatePause(double now) {
    if (paused && now >= pauseUntil) {
        paused = false;
        vAutoSwitchByTyping = autoSwitch ? 1 : 0;
        if (enCount > 0) { enCount = 0; enValid = false; }   //a word that began during the pause stays as typed
    }
    if (!paused) vAutoSwitchByTyping = autoSwitch ? 1 : 0;
}

void VikeyDriver::manualSwitch(double now) {
    undoActive = false; undoneCount = 0;
    vLanguage = sentenceLanguage() ? 0 : 1; home = -1; last.on = contextOk = putBack = held = false;
    chosen = vLanguage; chosenAt = AutoSwitchScorer::wordStart(line); tapped = vLanguage == 0;
    enValid = scorer ? chosenAt == line.size() : enValid && enCount == 0;   //in the middle of a word: the rest of it stays as typed
    enCount = 0; prevN = 0; enAfterDouble = false; vAutoSwitchForget();
    startNewSession();
    if (pauseAfterManual > 0) { paused = true; pauseUntil = now + pauseAfterManual; vAutoSwitchByTyping = 0; }
}

void VikeyDriver::setLanguage(int language) {
    tapped = false;
    if (sentenceLanguage() == language) return;
    vLanguage = language; home = -1;
    resetContext();
}

void VikeyDriver::resetContext() {
    learnFix(AutoSwitchScorer::wordStart(line));
    if (home >= 0) { vLanguage = home; home = -1; }
    line.clear(); gone.clear(); last.on = contextOk = putBack = held = false; chosen = -1;
    undoActive = false; undoneCount = 0;
    enCount = 0; enValid = true; prevN = 0; enAfterDouble = false;
    startNewSession();
    vAutoSwitchForget();
}

VKEdit VikeyDriver::press(Uint16 key, bool shift, double now) {
    vAutoSwitchScorer = autoSwitch ? scorer : nullptr;
    return vAutoSwitchScorer ? pressScored(key, shift, now) : pressRules(key, shift, now);
}

VKEdit VikeyDriver::pressRules(Uint16 key, bool shift, double now) {
    VKEdit e;
    updatePause(now);
    //Backspace right after an auto-fix: the first one takes only the break key, the fixed word stays
    //("được " ⌫ "," -> "được,"); a second one right after puts the typed keys and the language back
    bool keepUndo = false;
    if (key == KEY_DELETE && undoActive && !undoBreakGone) { undoBreakGone = true; keepUndo = true; }
    else if (key == KEY_DELETE && undoActive) {
        undoActive = false;
        e.deleteCount = undoRemove - 1;   // the break key is gone already
        e.text = undoText; e.undone = true;
        if (vLanguage != undoLanguage) { vLanguage = undoLanguage; e.languageChanged = true; }
        startNewSession();
        vAutoSwitchForget();
        enCount = 0; enValid = false; prevN = 0; enAfterDouble = false; undoneCount = 0;
        //back in English with the typed keys on screen: they are the current word again ("vaay" + "j" -> "vậy")
        if (vLanguage == 0 && undoKeyCount > 0) {
            memcpy(enKeys, undoKeys, undoKeyCount * sizeof(Uint32)); enCount = undoKeyCount; enValid = true;
            memcpy(undoneKeys, undoKeys, undoKeyCount * sizeof(Uint32)); undoneCount = undoKeyCount;
        }
        undos++;
        return e;
    }
    undoActive = keepUndo;
    if (vLanguage == 1) {
        enValid = isWordStart(key, shift);   //for a switch by hand after this key
        if (!isLetterKey(key) && key != KEY_DELETE) tapped = false;
        vAutoSwitchRequest = -1;
        vKeyHandleEvent(vKeyEvent::Keyboard, vKeyEventState::KeyDown, key, shift ? 1 : 0, false);
        if (H->code == vDoNothing) {
            if (key == KEY_DELETE) e.deleteCount = 1;
            else { char16_t ch = typedChar(key, shift); if (ch) e.text.push_back(ch); }
        } else {
            bool atBreak = vAutoSwitchRequest == 0 && !isLetterKey(key);
            int corrected = H->newCharCount;
            engineOutput(e, key, shift);
            if (vAutoSwitchRequest == 0) {
                vAutoSwitchRequest = -1;
                if (atBreak) rememberFix(corrected, key, shift);
                switchTo(0);
                e.languageChanged = true;
                enCount = 0; enValid = atBreak && isWhitespace(key); prevN = 0;
                //D35: the word just put back to English is the previous word for look-back
                if (key == KEY_SPACE && vAutoSwitchRestoredCount > 0) {
                    memcpy(prevKeys[0], vAutoSwitchRestoredKeys, vAutoSwitchRestoredCount * sizeof(Uint32));
                    prevCounts[0] = vAutoSwitchRestoredCount; prevN = 1; prevRestored = true;
                }
                enAfterDouble = !atBreak;
            }
        }
        return e;
    }
    // English mode
    if (isLetterKey(key)) {
        if (enCount < MAX_BUFF - 2) enKeys[enCount++] = key | (shift ? CAPS_MASK : 0); else enValid = false;
        e.text.push_back(typedChar(key, shift));
        return e;
    }
    if (key == KEY_DELETE) {
        if (enCount == 0) { prevN = 0; enAfterDouble = false; }
        if (enCount > 0) enCount--; else enValid = false;
        e.deleteCount = 1;
        return e;
    }
    AutoSwitchWord word;
    const bool stays = tapped && vAutoSwitchReading(enKeys, enCount, word) && keepsEnglish(word);
    if (enCount > 0) tapped = false;
    bool digit = false;
    for (Uint16 d : {KEY_0, KEY_1, KEY_2, KEY_3, KEY_4, KEY_5, KEY_6, KEY_7, KEY_8, KEY_9}) if (key == d) digit = true;
    if (digit && !shift) {   // digits after a space start a word of their own ("5trawm" -> "5trăm", D33); glued to letters, a code
        enValid = enCount == 0 && enValid; enCount = 0; prevN = 0; enAfterDouble = false;
        e.text.push_back(typedChar(key, shift));
        return e;
    }
    bool wordEnd = key == KEY_SPACE || key == KEY_COMMA || key == KEY_DOT || key == KEY_SEMICOLON || key == KEY_RETURN || key == KEY_ENTER ||
                   (shift && (key == KEY_SLASH || key == KEY_1 || key == KEY_QUOTE || key == KEY_0)) ||
                   (vAutoSwitchVerdict == 0 && (key == KEY_SLASH || key == KEY_MINUS || (shift && key == KEY_9)));   // the scorer: ăn/uống
    // Enter sends what's on screen (D62): it ends the word but never fixes it; a word to fix gets a space or . first
    bool fixAt = wordEnd && key != KEY_RETURN && key != KEY_ENTER;
    int count = enCount; bool valid = enValid && !stays;
    bool afterDouble = enAfterDouble; enAfterDouble = false;
    if (afterDouble && fixAt && vAutoSwitchFixDoubledKey(enKeys, count)) {
        enCount = 0; enValid = isWhitespace(key); prevN = 0;
        int corrected = H->newCharCount;
        engineOutput(e, key, shift);
        rememberFix(corrected, key, shift);
        return e;
    }
    enCount = 0; enValid = isWordStart(key, shift);
    const Uint32* prev[2] = {prevKeys[0], prevKeys[1]};
    vAutoSwitchPrevRestored = prevRestored && prevN >= 1;
    bool same = undoneCount > 0 && count == undoneCount && !memcmp(enKeys, undoneKeys, count * sizeof(Uint32));
    if (wordEnd) undoneCount = 0;
    bool converted = fixAt && valid && count >= 2 && !same && vAutoSwitchCheckEnglishWord(enKeys, count, prev, prevCounts, prevN);
    if (!converted && key == KEY_SPACE && valid && count >= 1) {
        prevRestored = false;
        memcpy(prevKeys[1], prevKeys[0], sizeof(prevKeys[0])); prevCounts[1] = prevCounts[0];
        memcpy(prevKeys[0], enKeys, count * sizeof(Uint32)); prevCounts[0] = count; if (prevN < 2) prevN++;
    } else prevN = 0;
    if (converted) {
        int corrected = H->newCharCount;
        engineOutput(e, key, shift);
        rememberFix(corrected, key, shift);
        switchTo(1);
        e.languageChanged = true;
        return e;
    }
    char16_t ch = typedChar(key, shift); if (ch) e.text.push_back(ch);
    return e;
}

// ---- With a scorer (AutoSwitchScorer.h) ----------------------------------------------------------------------
// Each word is scored when it ends, and once more when the next one ends. pressRules still does the typing: it gets the
// scorer's choice as vAutoSwitchVerdict. The sentence, not the last word, picks the language that the next word starts in.

static size_t wordEnd(const std::u16string& text, size_t at) { while (at < text.size() && AutoSwitchScorer::isLetter(text[at])) at++; return at; }
static std::u16string lettersOf(const AutoSwitchWord& w) {
    std::u16string s;
    for (int x = 0; x < w.count; x++) s.push_back((char16_t)keyCodeToCharacter(w.keys[x] & (CHAR_MASK | CAPS_MASK)));
    return s;
}
/** "nhéee", "đẹppp": a Vietnamese word with its last letter held down, which Telex takes for marks or gives back as keys.
 *  The marks may come before the held letters or after them: "nhesee", "nheees". */
static bool isHeld(const AutoSwitchWord& w, std::u16string& text) {
    int end = w.count; while (end > 1 && isMark(w.keys[end - 1] & CHAR_MASK)) end--;
    const Uint32 letter = w.keys[end - 1] & CHAR_MASK; const int marks = w.count - end;
    int run = end; while (run > 0 && (w.keys[run - 1] & CHAR_MASK) == letter) run--;
    const bool hat = letter == KEY_A || letter == KEY_E || letter == KEY_O;
    auto is = [&](int n, int least) {      // the first n keys are a word by themselves ("nhes", "owi"), and the letter comes `least` times more
        if (n < 1 || end - n < least) return false;
        Uint32 keys[MAX_BUFF]; AutoSwitchWord word;
        memcpy(keys, w.keys, n * sizeof(Uint32)); memcpy(keys + n, w.keys + end, marks * sizeof(Uint32));
        if (!vAutoSwitchReading(keys, n + marks, word) || word.vn == -1000 || word.end != letter) return false;
        text = word.shown;
        for (int x = n; x < end; x++) text.push_back((char16_t)keyCodeToCharacter(w.keys[x] & (CHAR_MASK | CAPS_MASK)));
        return true;
    };
    //fewer letters may still be spelling: "vis" + "ion", "cu" + "uws", "le" + "e", and "se" + "ee" is how Telex writes "see"
    return (marks == 0 && is(run, 2)) || is(run + 1, marks > 0 || letter == KEY_U ? 2 : hat ? 3 : 1);
}
static bool isPlain(const std::string& s) { for (char c : s) if (c & 0x80) return false; return true; }
static VKEdit editBetween(const std::u16string& a, const std::u16string& b) {
    size_t same = 0;
    while (same < a.size() && same < b.size() && a[same] == b[same]) same++;
    VKEdit e; e.deleteCount = (int)(a.size() - same); e.text = b.substr(same);
    return e;
}

void VikeyDriver::setScorer(const AutoSwitchScorer* s) {
    if (s == scorer) return;
    if (home >= 0) { startMode(home); home = -1; }
    scorer = s;
    line.clear(); gone.clear(); last.on = contextOk = false; chosen = -1;
}

void VikeyDriver::follow(const std::u16string& before) {
    if (line == before || (before.size() >= FOLLOWS && line.size() > before.size() && !line.compare(line.size() - before.size(), before.size(), before))) return;
    line = before; gone.clear(); last.on = contextOk = false; chosen = -1;
}

int VikeyDriver::languageAfter(const std::u16string& before) const {
    return scorer && autoSwitch && !paused ? scorer->language(scorer->read(before, before.size()), sentenceLanguage()) : sentenceLanguage();
}

VKEdit VikeyDriver::pressScored(Uint16 key, bool shift, double now) {
    updatePause(now);
    if (line.size() > 600) {
        const size_t cut = line.size() - 400;
        line.erase(0, cut);
        if (last.at < cut) last.on = false; else last.at -= cut;
        if (goneAt < cut) gone.clear(); else goneAt -= cut;
        if (chosenAt < cut) chosen = -1; else chosenAt -= cut;
    }
    const std::u16string before = line;
    int sentence = sentenceLanguage(); const int was = sentence;
    if (line.empty()) { chosen = sentence == 0 ? 0 : -1; chosenAt = 0; contextOk = false; }
    const size_t at = AutoSwitchScorer::wordStart(line);
    const bool inWord = at < line.size(), letter = isLetterKey(key), backspace = key == KEY_DELETE, undo = backspace && undoActive && undoBreakGone;
    if (backspace && inWord && (gone.empty() || goneAt != at)) { gone = line.substr(at); goneAt = at; }
    Choice word;
    if (!letter && !backspace && inWord && !paused && readWord(word, at) && word.tel != word.raw) {
        scoreWord(word, at);
        if (key != KEY_RETURN && key != KEY_ENTER) vAutoSwitchVerdict = word.score > 0 ? 0 : 1;   // Enter sends what is on screen (D62)
    } else if (vLanguage == 1 && (putBack || !inWord)) vAutoSwitchVerdict = 0;   // a second space decides nothing about the word before it
    if (held && !letter) held = enValid = false;
    const VKEdit e = pressRules(key, shift, now);
    vAutoSwitchVerdict = -1; putBack = false;
    if (undoActive && word.on) { memcpy(undoKeys, word.keys, word.count * sizeof(Uint32)); undoKeyCount = word.count; }
    const size_t known = std::min(line.size(), (size_t)e.deleteCount);
    line.resize(line.size() - known);
    line += e.text;

    if (letter) letterTyped(at);
    else if (undo) {
        last.on = contextOk = false; sentence = undoHome; putBack = true;
        if (vLanguage == 1 && (undoKeyCount == 0 || typeAgain(undoKeys, undoKeyCount) != undoText)) startNewSession();   // Telex goes on in the word
    }
    else if (backspace) {
        if (!inWord || line.size() < at) last.on = contextOk = false;
        letterDeleted(at, sentence);
    } else {
        wordEnded(word, at, key);
        undoHome = sentence;
        if (!paused) sentence = scorer->language(context, sentence);
        if (vLanguage != sentence) startMode(sentence);
    }
    home = vLanguage == sentence ? -1 : sentence;
    VKEdit out = editBetween(before, line);
    out.deleteCount += e.deleteCount - (int)known;   // Backspace in an app that doesn't tell its text
    out.languageChanged = sentence != was; out.undone = undo;
    return out;
}

void VikeyDriver::letterTyped(size_t at) {
    AutoSwitchWord w; std::u16string text;
    if (vLanguage == 0 && home == 1 && enValid) { memcpy(w.keys, enKeys, enCount * sizeof(Uint32)); w.count = enCount; w.shown = lettersOf(w); }
    else if (vLanguage == 0 || !readWord(w, at)) return;
    if (w.count < 3) return;
    if (isHeld(w, text)) {
        if (!held && text == w.shown && text == lettersOf(w)) return;
        line.replace(at, std::u16string::npos, text);
        startMode(0); held = true;       // Telex is done with this word
        memcpy(enKeys, w.keys, w.count * sizeof(Uint32)); enCount = w.count;
    } else if (held) {                   // another letter: it was spelling after all
        line.replace(at, std::u16string::npos, typeAgain(w.keys, w.count));
    } else if (w.impossible && !paused && w.shown.back() != w.shown[w.shown.size() - 2]) showLetters(w, at);   // "gôg": no syllable goes on like this, so
}                                                                                                            // the letters come back now and not at the space

void VikeyDriver::letterDeleted(size_t at, int sentence) {
    if (vLanguage == sentence) return;
    if (line.size() <= at) { startMode(sentence); return; }   // the word is gone, and with it its own language
    //letters in a Vietnamese sentence: without the last one they may be a syllable again
    if (vLanguage == 1 || !enValid || enAfterDouble || enCount == 0 || undoneCount > 0 || line.size() - at != (size_t)enCount) return;
    const std::u16string letters = line.substr(at);
    Uint32 keys[MAX_BUFF]; const int n = enCount;
    memcpy(keys, enKeys, n * sizeof(Uint32));
    line.replace(at, std::u16string::npos, typeAgain(keys, n));
    AutoSwitchWord w;
    if (readWord(w, at) && !w.impossible) return;
    line.replace(at, std::u16string::npos, letters);
    startMode(0);
    memcpy(enKeys, keys, n * sizeof(Uint32)); enCount = n;
}

/** The score of the word at `at`. */
void VikeyDriver::scoreWord(Choice& w, size_t at) {
    //letters that Telex dropped and no marks: an English word without them ("semed"), or the way to type "teen" in Telex ("teeen")
    if (isPlain(w.tel)) { w.score = vLanguage == 1 && !scorer->knows(w.raw) ? 1 : -1; return; }
    if (keepsEnglish(w)) { w.score = -1; return; }
    w.on = true;
    w.twice = last.on && last.raw == w.raw && last.at + last.text.size() + 1 == at;
    if (w.twice) { w.score = last.score + scorer->twice(w); return; }
    contextTo(at);
    w.score = scorer->score(context, w) + memory.shift(w.raw);
}

/** The word before the one at `at`, once more now that this one is known. True when it changed. */
bool VikeyDriver::reviseLast(const Choice& word, size_t& at) {
    if (!last.on || last.at + last.text.size() + 1 != at) return false;
    const std::u16string letters = lettersOf(last);
    const double score = word.twice ? word.score : scorer->scoreWithNext(contextOfLast, last, last.score, AutoSwitchScorer::lower(line, at, wordEnd(line, at)));
    if ((score > 0) == (last.text != letters)) return false;
    AutoSwitchWord form;
    const std::u16string other = score > 0 && vAutoSwitchReading(last.keys, last.count, form) ? form.shown : letters;
    line.replace(last.at, last.text.size(), other);
    at += other.size() - last.text.size();
    last.text = other;
    undoActive = false; prevN = 0; vAutoSwitchForget();
    context = contextOfLast; scorer->addWord(context, AutoSwitchScorer::lower(other, 0, other.size())); scorer->addMark(context, u' ');
    return true;
}

/** The word at `at` has ended (with a space or a mark), or a space or a mark came after another one. */
void VikeyDriver::wordEnded(Choice& word, size_t at, Uint16 key) {
    if (learnFix(at)) word.on = false;   // the writer's own choice: the next word won't change it
    contextTo(at);
    if (wordEnd(line, at) > at && key != KEY_RETURN && key != KEY_ENTER && reviseLast(word, at)) startNewSession();
    contextOfLast = context;
    const size_t end = wordEnd(line, at);
    if (end > at) scorer->addWord(context, AutoSwitchScorer::lower(line, at, end));
    for (size_t i = end; i < line.size(); i++) scorer->addMark(context, line[i]);
    last = word; last.on = word.on && key == KEY_SPACE; last.at = at; last.text = line.substr(at, end - at);
}

VKEdit VikeyDriver::pause() {
    vAutoSwitchScorer = autoSwitch ? scorer : nullptr;
    size_t at = AutoSwitchScorer::wordStart(line);
    if (!vAutoSwitchScorer || paused || at == line.size()) return VKEdit();
    const std::u16string before = line, shown = line.substr(at);
    const int sentence = sentenceLanguage(), language = vLanguage;
    Choice word;
    if (vLanguage == 0 && enAfterDouble) {   // "isue": the key that took the tone away was a letter too, "issue"
        const size_t key = line.size() - enCount - 1; std::u16string both = line; both.insert(key, 1, line[key]);
        if (key < at || scorer->knows(AutoSwitchScorer::lower(line, at, line.size())) || !scorer->knows(AutoSwitchScorer::lower(both, at, both.size()))) return VKEdit();
        line = both; enAfterDouble = enValid = false;
    } else if (!readWord(word, at)) return VKEdit();
    else if (word.tel == word.raw) {   // "caẻ" is no syllable: "care". But "đưo" may be on its way to "được"
        if (vLanguage == 1 && word.shown != lettersOf(word) && scorer->knows(word.raw)) showLetters(word, at);
    } else {
        scoreWord(word, at);
        if (vLanguage == 1 && word.score <= 0) showLetters(word, at);
        else if (vLanguage == 0 && word.score > 0) line.replace(at, std::u16string::npos, typeAgain(word.keys, word.count));
    }
    contextTo(at);
    reviseLast(word, at);
    home = vLanguage == sentence ? -1 : sentence;
    if (word.on && line.compare(at, std::u16string::npos, shown)) {   //Backspace right after it puts the word back, as after a fix at a space
        undoActive = undoBreakGone = true; undoRemove = (int)(line.size() - at) + 1; undoText = shown;
        undoLanguage = language; undoHome = sentence;
        memcpy(undoKeys, word.keys, word.count * sizeof(Uint32)); undoKeyCount = word.count;
    }
    return editBetween(before, line);
}

/** The words before the one at `at`. */
void VikeyDriver::contextTo(size_t at) { if (!contextOk) { context = scorer->read(line, at, chosen, chosenAt); contextOk = true; } }

/** The word being typed. False when there is nothing to choose, when Backspace put it back, or when the engine doesn't
 *  hold all of it (the cursor went into a word that was there before). */
bool VikeyDriver::readWord(AutoSwitchWord& w, size_t at) const {
    const size_t length = line.size() - at;
    if (vLanguage == 1) return !putBack && vAutoSwitchCurrentWord(w) && w.shown.size() == length;
    const bool same = undoneCount > 0 && enCount == undoneCount && !memcmp(enKeys, undoneKeys, enCount * sizeof(Uint32));
    return enValid && !enAfterDouble && !held && !same && (size_t)enCount == length && vAutoSwitchReading(enKeys, enCount, w);
}

/** Starts a word in this language. */
void VikeyDriver::startMode(int language) {
    vLanguage = language; startNewSession(); vAutoSwitchForget();
    enCount = 0; enValid = true; enAfterDouble = held = false;
}

/** Shows the letters typed. The rest of the word goes on in English. */
void VikeyDriver::showLetters(const AutoSwitchWord& w, size_t at) {
    line.replace(at, std::u16string::npos, lettersOf(w));
    startMode(0);
    memcpy(enKeys, w.keys, w.count * sizeof(Uint32)); enCount = w.count;
}

/** Types some keys again in Vietnamese mode, so that the engine holds the word. Returns how it looks. */
std::u16string VikeyDriver::typeAgain(const Uint32* keys, int n) {
    startMode(1);
    for (int x = 0; x < n; x++) vKeyHandleEvent(vKeyEvent::Keyboard, vKeyEventState::KeyDown, (Uint16)(keys[x] & CHAR_MASK), keys[x] & CAPS_MASK ? 1 : 0, false);
    vAutoSwitchRequest = -1;
    AutoSwitchWord w;
    vAutoSwitchCurrentWord(w);
    return w.shown;
}

/** The word at `at` was deleted and typed again, or put back by Backspace, and it is the other reading of the same letters
 *  now: that is what this writer means by them. */
bool VikeyDriver::learnFix(size_t at) {
    if (gone.empty()) return false;
    const std::string old = AutoSwitchScorer::lower(gone, 0, gone.size()), now = AutoSwitchScorer::lower(line, at, wordEnd(line, at));
    gone.clear();
    if (!scorer || goneAt != at || old == now) return false;
    for (const bool vietnamese : {false, true}) {
        const std::string &letters = vietnamese ? old : now, &form = vietnamese ? now : old;
        Uint32 keys[MAX_BUFF]; int n = 0;
        for (char c : letters) if (c >= 'a' && c <= 'z' && n < MAX_BUFF - 2) keys[n++] = letterKeys[c - 'a']; else { n = 0; break; }
        AutoSwitchWord w;
        if (n == 0 || !vAutoSwitchReading(keys, n, w) || w.tel != form) continue;
        if (learns) memory.corrected(w.raw, scorer->score(scorer->read(line, at, chosen, chosenAt), w) + memory.shift(w.raw), vietnamese);
        return true;
    }
    return false;
}

void AutoSwitchMemory::corrected(const std::string& raw, double score, bool vietnamese) {
    if ((score > 0) == vietnamese) score = 0;   // the word's own score was right, the next word spoiled it: a small step
    float& shift = words[raw];
    shift += 5 * ((vietnamese ? 1 : 0) - 1 / (1 + exp(-score)));
    shift = shift < -8 ? -8 : shift > 8 ? 8 : shift;
    if (fabs(shift) < .5) words.erase(raw);
    changed = true;
}

std::string AutoSwitchMemory::save() const {
    std::string s; char number[16];
    for (auto& w : words) { snprintf(number, sizeof number, " %.2f\n", w.second); s += w.first + number; }
    return s;
}

void AutoSwitchMemory::load(const std::string& saved) {
    words.clear();
    for (size_t i = 0; i < saved.size(); ) {
        size_t end = saved.find('\n', i); if (end == std::string::npos) end = saved.size();
        const size_t space = saved.find(' ', i);
        if (space < end) words[saved.substr(i, space - i)] = (float)atof(saved.c_str() + space);
        i = end + 1;
    }
}
