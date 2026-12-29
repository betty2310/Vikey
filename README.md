# Vikey for Android

A Vietnamese and English keyboard for Android that reads the whole sentence and switches between the two languages while you
type. betty2310 builds it for her own phone.

This is a changed version of [Vikey](https://github.com/tonyminibot/Vikey) by [Tony Dinh](https://tonydinh.com). It isn't the original,
and Tony Dinh doesn't support it. For Vikey on macOS, Windows, Linux, iPhone or Android, go to
[the original project](https://github.com/tonyminibot/Vikey).

## What it does

- **Telex** with modern or classic tone marks (hoà or hòa) and spell checking. A word that isn't Vietnamese keeps the keys you typed.
- **Auto switch** decides unclear words by the sentence around them:

  | You type | Rules of the original | This keyboard |
  | --- | --- | --- |
  | `set max volume nhes` | set **mã** volume nhé | set max volume nhé |
  | `car wifi cungx looix` | **car** wifi cũng lỗi | cả wifi cũng lỗi |
  | `test rooif`, and you stop typing | test **rooif** | test rồi |

  In 40,000 forum comments that had no part in building it, broken Vietnamese words fell from 921 to 154. English words, names and
  slang that wrongly became Vietnamese fell from 1,245 to 799. [docs/auto-switch.md](docs/auto-switch.md) explains how it works.
- **Suggestions, auto-correct and next words** in both languages, and an emoji keyboard with search.
- **A top bar** with clipboard history for text and images, quick phrases, saved email addresses and password manager logins.
- **Hold Delete** for letters, then whole words. Slide left while holding to highlight words, and lift to delete them. Slide back right to
  keep them. Undo in the top bar brings back what the hold took.
- **Quick math** offers answers for `1+1`, `350k*3`, `1tr5` and `350k-10%`. Tap the answer to replace the calculation.
  Type `=` before tapping to keep both, or to ask for a calculation that looks like a date or range (`12/5=`, `10-12=`).
  Press Backspace immediately to undo.

What you type stays on the phone. The app has no Internet permission. For `1$` and `1 euro`, the keyboard estimates the price in
đồng using [Frankfurter](https://frankfurter.dev/) rates included with each release. It hides estimates after seven days.
To refresh both rates, go to **Text correction → Quick math**, download the file in your browser and import the CSV there.

## Install

[Obtainium](https://github.com/ImranR98/Obtainium) can follow this repository's [releases](https://github.com/betty2310/vikey/releases). The
app needs Android 8 or later.

## Build and test

```sh
cd Android && ./gradlew assembleDebug testDebugUnitTest   # the app and its unit tests: JDK 21, Android SDK, NDK
Tools/autoswitch/check.sh                                 # the typing engine's tests: zsh, clang++, Python 3
```

| Folder | What it holds |
| --- | --- |
| [`Android/`](Android/README.md) | The app, the keyboard and their tests. The suggestion models and the emoji list are in `app/src/main/assets` |
| `Engine/` | The typing engine in C++: Telex, spelling, auto switch and touch correction |
| `Tools/` | The engine's tests, and the scripts that build the word data |
| [`docs/`](docs/auto-switch.md) | How the auto switch works |
| [`DECISIONS.md`](DECISIONS.md) | Why the typing rules are as they are |

## Credits and license

- [Vikey](https://github.com/tonyminibot/Vikey) by [Tony Dinh](https://tonydinh.com) (Đinh Quang Trung, [@trungdq88](https://github.com/trungdq88))
  and its contributors, © 2026. The auto switch rules, the keyboard, the suggestions, the emoji search, the name and the icon come from there.
- [OpenKey](https://github.com/tuyenvm/OpenKey) by Tuyen Mai, © 2019. Vikey's typing engine is based on it.
- betty2310 has changed this version since 13 December 2026. The [commit history](https://github.com/betty2310/vikey/commits/main) shows each
  change with its author and date. On 24 December 2026 the repository became an Android-only project, and the original's other apps
  and its website were removed.

[ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md) credits the word data, and [NOTICES.txt](NOTICES.txt) has the notices that go with it.

Like the original, this is free software under the GNU General Public License v3.0, without any warranty. See [LICENSE](LICENSE).
