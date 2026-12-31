# Auto switch that reads the whole sentence

The keyboard reads the whole sentence before it decides whether a word is Vietnamese or English. The older rules, which come
from [the original Vikey](https://github.com/tonyminibot/Vikey), judge one word at a time. In 40,000 forum comments that had no part in
building the new version, wrong words fell from 2,166 to 953. The app has it since version 1.0.34.18.

## What changed

| You type | Older rules | Now |
| --- | --- | --- |
| `set max volume nhes` | set **mã** volume nhé | set max volume nhé |
| `car wifi cungx looix` | **car** wifi cũng lỗi | cả wifi cũng lỗi |
| `been marketing guiwr file` | **been** marketing gửi file | bên marketing gửi file |
| `test rooif`, and you stop typing | test **rooif** | test rồi |
| `khoong cos wifi`, and you stop typing | không có **ừii** | không có wifi |

- The last word of a message is decided when you stop typing for half a second. No space follows that word, so the older
  rules never decided it.
- Plain letters come back while you type, as soon as they can't become a Vietnamese syllable. "Workflow" shows as "work"
  at the fourth letter. With the older rules it showed as "ưỏkflow" until the space.
- The whole sentence picks the language of the next word, so one English word such as "test" no longer moves the
  keyboard to English.
- The keyboard remembers the last language of each app, and it learns from the words that you correct by hand.

"Read the whole sentence" in the app's settings is on by default. The older rules decide again when you turn it off.

The work also fixed a Telex bug in the engine. "Ồ" and another "o" gave an invalid character, and they give "òo"
now.

## Results

A program typed each message into both versions, key by key, and compared the text field with what the writer had
written. A broken word is a Vietnamese word that ended up as plain letters. A changed word is an English word, a name or
slang that ended up Vietnamese. The numbers are from 2026-12-22.

| Messages | Older rules | Now |
| --- | ---: | ---: |
| 40,000 new forum comments, broken words | 921 | 154 |
| The same comments, changed words | 1,245 | 799 |
| 12,000 new English prompts, changed words | 125 | 64 |
| 67,455 practice messages, broken words | 1,221 | 259 |
| The same messages, changed words | 1,955 | 1,086 |
| 8,056 English practice messages, changed words | 240 | 75 |

The practice messages are Vietnamese chats, forum posts and prompts, and English prompts and text messages. Every choice
during the work was made with them. The new messages were typed once, and no earlier run had used them. A later change
needs other messages for a fair test. The messages aren't in this repository, because the owners of most of them don't
allow copies.

A key takes 3.5 µs on average with the new version and 0.8 µs with the older rules, measured on an x86_64 server.

## Architecture

A key still goes from the Android code to the engine, and the engine still answers with the characters to delete and the
text to insert. The new part is the scorer. The driver asks it for a score when a word ends, and the engine then uses
the reading that won.

![The Android code sends each key, the text before the cursor and a pause to Driver.cpp, and gets new text back. Driver.cpp gets both readings of a word from Engine.cpp, asks AutoSwitchScorer.h for a score and tells Engine.cpp which reading to use. The scorer reads SuggestVI.bin, SuggestEN.bin and AutoSwitch.bin. The Android code keeps learned words and the language of each app in private.xml.](auto-switch-parts.svg)

The blue parts are new.

| Part | What it does |
| --- | --- |
| [`VikeyIME.kt`](../Android/app/src/main/kotlin/app/vikey/ime/VikeyIME.kt) | Sends the keys and the text before the cursor, runs the half-second timer, and saves what the keyboard learned |
| [`VikeyDriver.kt`](../Android/app/src/main/kotlin/app/vikey/ime/VikeyDriver.kt), [`vikey_jni.cpp`](../Android/app/src/main/cpp/vikey_jni.cpp) | Pass the calls from Kotlin to C++ and give the scorer its files |
| [`Driver.cpp`](../Engine/Driver.cpp) | Follows the words, asks for a score at the right moment, makes the change, and handles Backspace and corrections |
| [`Engine.cpp`](../Engine/Engine.cpp) | Types Telex as before, gives both readings of a word, and holds the older rules |
| [`AutoSwitchScorer.h`](../Engine/AutoSwitchScorer.h) | Works out the score of a word and the language of the sentence |
| [`AutoSwitch.bin`](../Android/app/src/main/assets) | Holds the word table and the two formulas, 1.1 MB |
| [`SuggestVI.bin`, `SuggestEN.bin`](../Android/app/src/main/assets) | Tell how likely a word is after the two words before it. The suggestion bar had them already |

One key takes these steps:

1. `VikeyIME` gives the driver the last 200 characters before the cursor. The scorer therefore knows the sentence after a
   paste, a picked suggestion or a cursor move.
2. `VikeyIME` sends the key. If the key ends a word, the driver gets both readings from the engine and their score from the
   scorer.
3. The driver puts the choice in `vAutoSwitchVerdict` and passes the key to the engine, which uses that reading.
4. `VikeyIME` edits the text field. After a letter it also starts the half-second timer. If no other key comes, it calls
   `pause`, and the driver decides the last word.

The scorer reads its three files where they lie in memory and copies nothing. They load in the background after the
keyboard opens, and the older rules decide until they are ready. The older rules also decide in web and email fields,
because an address is not a sentence. A password never reaches the engine.

`private.xml` holds one number for each corrected word and the last language of each app. Android's backup leaves the
file out, and the app has no Internet permission. A field that asks keyboards not to learn, such as one in a private
browser tab, saves nothing there.

## Algorithms

The parts follow from the mistakes of the older rules. In the practice messages, more than a third of their wrong words
were the last word of a message. About as many were words that exist in both languages, such as "max" and "mã".

### A word can have two readings

Telex turns some plain words into Vietnamese ones, so the keys `max` can mean "max" or "mã". For each word that Telex
changes, the scorer compares the letters as typed with the Telex result. A word that Telex leaves alone, such as
"volume", needs no decision, but it is evidence for the language of the sentence.

### The first formula scores the word

```text
score = formula1 + 0.9 + learned
```

Above zero, the word becomes Vietnamese. Below zero, the letters stay. The 0.9 is the careful setting, and `learned` is
a number for each word that you corrected by hand. The 24 inputs of the formula come from these clues:

| Clue | Inputs | Example |
| --- | ---: | --- |
| The two words before | 3 | Vietnamese text has "cả" 900 times as often as "car", and 6,000 times as often after "em nghỉ" |
| How common each reading is | 6 | The letters "nhes" are in no word list, so they almost always mean "nhé" |
| The new word table | 3 | Vietnamese web text has "mã" 10 times as often as "max" |
| The language of the sentence | 5 | After "please check", an English word is likely |
| The order of the keys | 4 | People type "thêm" as `theem` and only rarely as `theme` |
| Capitals and length | 3 | "Max" in the middle of a sentence may be a name |

The formula is a small neural network with one layer of 16 units. Each unit multiplies the scaled inputs by its own
numbers and adds them up, and a negative sum counts as zero. The score is a weighted sum of the 16 results. Both
formulas together have 626 learned numbers.

### The second formula uses the next word

```text
new = score + 5 * tanh(formula2 / 5)
```

The second formula runs when the next word ends. Its 11 inputs say how well that word fits after each reading, how often
the two words stand side by side, and which language the sentence is in. It can move a score by at most 5.

| Shown in the end | At the space | After the next word |
| --- | ---: | ---: |
| cho **thêm** chút | 1.1 | 5.3 |
| đổi **theme** chưa | -1.9 | -1.8 |
| mở **max** volume | 3.9 | -1.1 |
| giá **mã** là (wrong, the writer meant "max") | 2.8 | 1.8 |

For example, "mở max" has a score of 3.9 at the space, because the word before is Vietnamese and web text mostly has
"mã". The word "volume" moves the score to -1.1, so "mã" becomes "max".

### The sentence picks the language of the next word

Each finished word gives evidence for one of the languages. `evidence` is the logarithm of the word's chance in English
text divided by its chance in Vietnamese text, from -6 to 6. The scorer adds it to the total of the sentence, which
stays between -12 and 12.

```text
english = 1 / (1 + exp(-total))
q = .96 * english + .04 * (1 - english)
carried = log(q / (1 - q))
total = carried + evidence
```

`english` is how likely the sentence is to be English. The scorer expects 96 of 100 words to be in the language of the
word before them, so older evidence counts less and less. The method is the forward step of a hidden Markov model with
two states.

The next word starts in English when the sentence is at least 99% likely to be English. It goes back to Vietnamese below
9%. For example, the estimate is 64% after "test" and 99.8% after "please". In the practice messages, the keyboard moved
to English 4,583 times, compared with 13,076 times with the older rules.

The VI/EN key counts as evidence of 3 for the language it shows, and auto switch still pauses for 5 seconds after it.
When you move the key to English, the next word stays as typed if it is an English word, also after the 5 seconds. The
keyboard checks any other word once the pause is over, so `mowr` becomes "mở". It also checks an English word whose
Vietnamese form is about 30 times as common, so `cos` becomes "có" and `max` stays "max".

### A word is decided at up to four moments

1. While you type, the plain letters come back as soon as no Vietnamese syllable is possible.
2. At a space or a mark, the first formula scores the word, and the better reading goes on screen.
3. When the next word ends, the second formula corrects the score. If the score crosses zero, the earlier word changes.
4. After half a second without a key, the last word is decided as if a space had come.

Enter sends what is on screen and never changes a word (decision 62 in [DECISIONS.md](../DECISIONS.md)). Backspace right
after a change brings the other reading back, and the word then stays that way.

### Corrections teach it

```text
p = 1 / (1 + exp(-score))
to Vietnamese: learned += 5 * (1 - p)
to letters:    learned -= 5 * p
```

`p` is how sure the score was of the Vietnamese form, so a surer mistake moves the number more. `learned` stays between
-8 and 8 and is added to every later score of the word. One correction can be enough to change the same word in other
sentences too.

### A few words get special care

- When you hold a letter down, as in "nhéee", the marks stay.
- When you type the same letters twice in a row, both words get the same reading, so "hí hí" stays Vietnamese.
- "Sẽ" gets 4 more, because "sex" in its place would be embarrassing.

### Training needs no labels

Written text already shows what the writer meant. If a page says "mã", the keys were `max`. A program turned 281,312
lines of Vietnamese web text and 39,671 English prompts back into Telex keys, which gave 5.4 million unclear words with
a known answer. The training then adjusted the 626 numbers until the formulas picked the written word as often as
possible.

The text comes from FineWeb-2 and WildChat, which allow this use. The pages of the two forums that gave test messages
were left out.

## Decisions

Betty approved the change on 2026-12-22. She chose the careful setting (`LEAN` below), because a broken Vietnamese word
is worse than a missed English one.

Ideas that were tried and left out:

- Deciding again after every letter hardly changed the result, and more marks went missing during typing.
- The next-word network of the suggestion bar lowered the number of changed words by 3%, and it needs much more computing.
- The language of the sentence alone, without a score for each word, left most of the wrong words.

## Numbers you can change

They are at the top of `AutoSwitchScorer` in [`AutoSwitchScorer.h`](../Engine/AutoSwitchScorer.h). The half second is
the delay of `typingStopped` in `VikeyIME.kt`.

| Name | Value | What it does |
| --- | ---: | --- |
| `LEAN` | 0.9 | Moves doubtful words to Vietnamese. At -0.15 the fewest English words change, and about twice as many Vietnamese words break |
| `CAUTION` | 4 | The extra evidence that "sex" needs |
| `TO_ENGLISH` | 3 | The `carried` number that moves the next word to English |
| `TO_VIETNAMESE` | -2 | The `carried` number that moves it back to Vietnamese |
| `CHOICE` | 3 | How much the VI/EN key counts as evidence |
| `STAY` | 0.96 | How often a word is in the language of the word before it |
| `NEXT_MOST` | 5 | How far the next word can move a score |

After a change to `STAY` or `NEXT_MOST`, train the formulas again. `train.py` has its own copy of `NEXT_MOST`.

## What still goes wrong

Of 87 chat phrases, 5 come out wrong, compared with 31 with the older rules. Correcting the word by hand once or twice
fixes it on your phone.

| You want | You get |
| --- | --- |
| giá max bao nhiêu | giá **mã** bao nhiêu |
| em bị mất list rồi | em bị mất **lít** rồi |
| cho xin list món | cho xin **lít** món |
| như this nè | như **thí** nè |
| teen quá | **tên** quá |

The test messages have no typing slips, so everyday typing can give other numbers. The speed on a phone isn't measured.

## Tests and training

- [`Tools/autoswitch/check.sh`](../Tools/autoswitch/check.sh) runs the older rules' tests and the sentences in
  [`cases.tsv`](../Tools/autoswitch/scorer/cases.tsv). `Android/Tests/sentencetest.py` types the same sentences in the app.
- [`Tools/autoswitch/scorer`](../Tools/autoswitch/scorer/README.md) has the programs that type messages, count wrong words
  and build `AutoSwitch.bin` again.
- The scorer is a new file, and it needs 376 added lines in `Driver.cpp` and `Driver.h` and 104 in `Engine.cpp` and `Engine.h`.
  The original project decided against learned switching (decision 4), so an engine change copied from there can touch the same
  lines. Run `check.sh` after each one.
