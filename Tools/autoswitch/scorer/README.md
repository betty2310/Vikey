# Auto switch by the whole sentence (the Android app)

`Engine/AutoSwitchScorer.h` decides the words that Telex changes: is "max" the letters typed, or "mã"? It gives each word a
score. Above zero the word is Vietnamese. `Engine/Driver.cpp` asks it when a word ends, once more when the next word ends, and
when the typing stops for half a second. Without a scorer (the other platforms, or "Read the whole sentence" off in the app's
settings) the rules in `Engine.cpp` decide, as before.

The score comes from a small formula with 24 inputs:

- how likely each reading is after the two words before it, from the suggestion bar's word files
- how often Vietnamese text means each reading, and next to which words (`AutoSwitch.bin`)
- whether the sentence so far is English or Vietnamese
- the order of the keys: "theme" is an unusual way to type "thêm"
- the capitals, the length and the engine's own word lists

A second formula with 11 inputs corrects the score once the next word is known ("last" + "week"). The words that the writer
corrected by hand add a number of their own. `LEAN` in the scorer says how much a doubtful word leans to Vietnamese.

## Decisions (Betty, 2026-12-22)

- It is on by default. The settings row "Read the whole sentence" turns it off.
- The setting is careful: `LEAN = 0.9`, because a broken Vietnamese word is worse than a missed English one.
- The last word of a message gets no space, so half a second without a key decides it. Enter still sends what is on the screen (D62).
- The keyboard learns from words corrected by hand and remembers the language of each app. Both stay on the phone, in a file that
  Android's backup leaves out. A private tab leaves nothing there.
- Web and email fields keep the engine's rules, because an address is no sentence. The engine never sees a password.

Tried and left out: deciding again after every letter (it hardly changed the result, and more marks went missing during typing), the
suggestion bar's next-word network (3% fewer changed words, for much more computing), and only the sentence's language without a score
for each word (it left most of the wrong words).

## Test

`Tools/autoswitch/check.sh` runs `cases.tsv`. To try something by hand:

```sh
cd Tools/autoswitch/scorer; E=../../../Engine
clang++ -std=c++17 -O2 -w -I$E -I$E/platforms -o type type.cpp $E/Driver.cpp $E/Engine.cpp $E/Vietnamese.cpp $E/SmartSwitchKey.cpp
echo "hôm qua last week em nghỉ" > text.txt; python3 keys.py text.txt text.keys   # the keys that people press for it
./type say text.keys                  # what the field shows; add --rules for the engine's rules
./type check text.keys --show 20      # counts and lists the words that come out wrong
```

## Results

2026-12-22. The practice messages are 67,455 Vietnamese chat messages, forum posts and prompts, and 8,056 English prompts and text
messages. The scorer was tuned on them. The new messages are 40,000 forum comments and 12,000 English prompts that no earlier run had
used. They are not in this repository, because the owners of most of them don't allow copies. Each message starts in its own language.
A broken word is a Vietnamese word that ends up as letters. A changed word is a word of plain letters (English, slang, a name) that
ends up Vietnamese.

| | Vietnamese words broken | Plain words changed | English messages: words changed |
|---|---:|---:|---:|
| practice messages, the engine's rules | 1,221 | 1,955 | 240 |
| practice messages, the scorer | 259 | 1,086 | 75 |
| new messages, the engine's rules | 921 | 1,245 | 125 |
| new messages, the scorer | 154 | 799 | 64 |

A key takes 3.5 µs on average with the scorer and 0.8 µs without it (x86_64 server, 2.2 million keys).

## Build AutoSwitch.bin again

The inputs are public and allow this use (ODC-By 1.0, credited in the app): two Vietnamese files of FineWeb-2 (`000_00000` and
`000_00001`, 5 GB each) and a few files of WildChat-1M. It needs Python with pyarrow, NumPy and PyTorch, and takes about an hour.

```sh
python3 data.py words words.tsv 000_00000.parquet 000_00001.parquet
./type choices words.tsv > choices.tsv                          # the plain words that Telex changes
python3 data.py count choices.tsv 0.pkl 000_00000.parquet
python3 data.py count choices.tsv 1.pkl 000_00001.parquet
python3 pack.py choices.tsv AutoSwitch.bin 0.pkl 1.pkl          # the word table

# the formulas: they learn from file 0's messages with a table made of file 1 alone, so that no message is in its own counts
python3 pack.py choices.tsv train.bin 1.pkl
python3 data.py lines chat.txt 000_00000.parquet
python3 data.py prompts prompts.txt chat.txt WildChat/*.parquet
for f in chat prompts; do python3 keys.py $f.txt $f.keys; ./type inputs $f.keys $f.f32 train.bin; done
python3 train.py AutoSwitch.bin chat.f32 prompts.f32
cp AutoSwitch.bin ../../../Android/app/src/main/assets/
```

After a change to the inputs of a formula, change `FIRST_INPUTS` or `NEXT_INPUTS` in the scorer and `INPUTS` in `pack.py`, then
train again. A file with other numbers of inputs doesn't open, and the app goes back to the rules.
