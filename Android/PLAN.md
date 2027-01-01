# How the keyboard is built

The app is an **input method service** (`app.betty.vikey/app.vikey.ime.VikeyIME`), the way every keyboard on Android works.
Android hands it the focused text field (an `InputConnection`). It draws the keyboard, and it sends text and deletions back.

It began as Tony Dinh's Android port of his iPhone keyboard, so the layout numbers, the rules and many comments come from there.
A comment such as "Port of iOS/Keyboard/KeyboardView.swift" names a file of the original project, which is still at
[its last merged version](https://github.com/tonyminibot/Vikey/tree/2b04e35). `D61` in a comment is a decision in
[DECISIONS.md](../DECISIONS.md).

## Parts

| Part | Where |
|---|---|
| Telex, tone placement, spelling, restoring the typed keys, auto switch, Backspace undo, the 5 s pause | `Engine/Driver` through JNI (`ime/VikeyDriver.kt`, `cpp/vikey_jni.cpp`), built with the NDK into `libvikey.so` |
| Keyboard layout and touches: key popup, long-press alternates, slide from 123 to a symbol, cursor mode on the space bar, delete repeat | `ime/KeyboardView.kt`, one Canvas-drawn view (402 dp base, 43 dp keys, 54 dp pitch, 6 dp gaps, scaled by width) |
| Touch correction, auto-correct, contractions, punctuation that snaps back, smart dashes, capitals | `TouchModel` through JNI, `ime/TapModel.kt`, `ime/Contractions.kt`, `ime/VikeyIME.kt` |
| Suggestions and next words | `ime/SuggestLM.kt`, `ime/SuggestNN.kt` (its loops in `cpp/suggest_nn.cpp`), `ime/NextWords.kt`, with `Suggest*.bin` and `NextWords.tsv` in the assets. They are stored uncompressed and mapped in place. A background thread reads them after the keyboard opens |
| Text shortcuts (`omw` → `On my way!`) | the shortcuts of Android's personal dictionary |
| Emoji keyboard: categories, skin tones, search in Vietnamese, English and Telex, Frequently Used | `ime/EmojiKeyboardView.kt`, `ime/EmojiIndex.kt`, `assets/Emoji.json`. It shows only emoji that the phone's font can draw |
| Return key titles, field types (number pads, email, web) | the field's `EditorInfo`. Return runs the field's action |
| Vibration and key sound | `ime/Haptics.kt` |
| The app: first-run steps, settings, quick phrases, credits | Jetpack Compose with Material 3 in `ui/` (see "The app's screens") |
| Diagnostics (tap Version 5 times) | `ime/KBLog.kt`: timings in `filesDir/keyboard-log.txt`, never the text |

Settings are in `SharedPreferences`, and the keyboard reads them each time it opens. The app has no Internet permission.

## Tests

- `./gradlew testDebugUnitTest`: the suggestion models, Frequently Used, quick phrases, saved emails, the clipboard, settings.
- On an emulator with a debug build (its `app.vikey.DEBUG` broadcast sets the language quietly):
  - `Tests/livetest.py` types `Tests/cases.tsv` and `Tests/cases-android.tsv` through the real touch path with the older rules.
  - `Tests/sentencetest.py` types the cases of the auto switch that reads the whole sentence.
  - `Tests/paritytest.py` checks punctuation, capitals, shortcuts, suggestions and key areas. It needs the dictionary entry in its header.
  - `Tests/memtest.py` checks that memory doesn't grow over 40 openings.

## Clipboard history and the top bar (2026-12-13)

The original keyboard has none of this. It is for people who expect Gboard's tools.

| Area | Android |
|---|---|
| Top bar | always there, one row: VI/EN in the corner, then the words while typing, else the tools (a chip with the newest copy for 2 minutes, clipboard, emoji, globe). While there are words (or a math answer, a phrase, emails, Undo or logins), an arrow in the right corner switches: ‹ brings the tools out of it, › puts them away and the words come back, and so does the next letter or space. The change takes 240 ms, turns around in the middle, takes no tap for what is still less than half visible, and is instant when Android's animations are off. The clipboard and emoji panels leave the word being typed as it is, so it goes on after ‹. The tools and VI/EN are plain icons (betty2310), one size and line weight: no shape at rest, a highlight like a key while pressed, and the nearest one takes a tap between them. VI/EN never moves, whatever the bar shows. After the arrow or a panel's back button, the icons ignore touches for a double tap's time (300 ms), so the second tap switches nothing. The chips, the panels' tabs and the emoji search field have the keys' corners |
| Bottom row | 123 `,` space `.` return; email fields `@` instead of `,`, web fields `/`. Return shows its action as an icon (go, search, send, done, next). Hold `.` for `? ! …`, hold `,` for `; :`. VI/EN goes back to the bottom row only under the emoji search |
| Clipboard history | `ClipboardHistory.kt` + `ClipboardView.kt`: every text copied while Vikey is the keyboard, newest first, no time limit; over 10 MB (UTF-8) the oldest unpinned copies go first. Kept in `filesDir/clipboard-history.bin` (written through a temp file on its own thread); copies Android marks sensitive are skipped. Tap pastes, long press pins or deletes. No new permission |
| Theme | `KeyboardColors.kt` has every colour (debug hook: `--ei theme 0…3`). The input window draws edge to edge with the same colour under the navigation bar, so the bar below the keys matches |
| Saved email addresses | `EmailBook.kt`: the addresses in an email field are counted once per field (when it is sent, left, or the keyboard hides; read from our own copy of the text before the cursor), up to 30, most used first, in the `EmailBook` preference. Email fields show the matching ones in the top bar (all of them when empty); other fields once the word has an `@`. Tap inserts, hold forgets. Never from password fields |
| Space bar | 123 and return share one width, a little wider than shift and delete, so the space bar is centred; no label (the top bar's VI/EN shows the language) |
| Debug hooks | `--ei clipfill N --ei clipsize BYTES`, `--ez clipreport true`, `--ez keys true` (key and top-bar cell centres on screen), `--ez emailreport true`, `--ez emailreset true` |

## Auto switch that reads the whole sentence (2026-12-22)

`Engine/AutoSwitchScorer.h` scores each unclear word by the sentence around it, half a second without a key
decides the last word, each app keeps its own language, and corrected words are remembered. [docs/auto-switch.md](../docs/auto-switch.md)
explains the changes, the architecture, the algorithms and the results.

Tests: `Tests/sentencetest.py`. Debug hooks: `--ez sentence false` (the older rules), `--ez learnedreset true`, and `sentence=` in the
line of `--ez report true`.

## The app's screens (2026-12-24)

They began as a copy of the iPhone app. Betty chose Material's current design (Material 3 Expressive) in the colours of the
phone's wallpaper. Android before 12 has no wallpaper colours, so the app is indigo there. The keyboard follows
them too: its theme (`KeyboardColors.kt`, chosen on the Look page) is Two-tone unless Soft, Full or Charcoal, its first look, is chosen.

| Part | Where |
|---|---|
| The open screens as a saved stack, Back and the slide between them | `ui/Screens.kt` |
| Page, row, switch, choice and note that every screen is built from | `ui/Components.kt`, colours in `ui/Theme.kt` |
| First screen: keyboard status, a field to try it, one row per topic with its state | `ui/MainScreen.kt` |
| One page per topic. Look and Suggestions show the real `KeyboardView`, scaled down and without touches | `ui/SettingsPages.kt` |
| Quick phrases and the editor | `ui/PhrasesScreen.kt` |
| Welcome and setup steps, which tick themselves | `ui/Onboarding.kt` |
| Credits, licenses, and the hidden menu | `ui/About.kt` |

A new setting goes on its topic's page, and its explanation is one short line in the row. The icons (`sym_*`) are Google's
Material Symbols, rounded.
