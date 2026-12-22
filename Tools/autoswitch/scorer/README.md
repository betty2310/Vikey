# Tools for the auto switch that reads the whole sentence

[docs/auto-switch.md](../../../docs/auto-switch.md) explains how the Android app's auto switch works, why it is built this way and
what the tests showed. The programs here test it and build its data file, `AutoSwitch.bin`.

## Test

`Tools/autoswitch/check.sh` runs `cases.tsv`. To try something by hand:

```sh
cd Tools/autoswitch/scorer; E=../../../Engine
clang++ -std=c++17 -O2 -w -I$E -I$E/platforms -o type type.cpp $E/Driver.cpp $E/Engine.cpp $E/Vietnamese.cpp $E/SmartSwitchKey.cpp
echo "hôm qua last week em nghỉ" > text.txt; python3 keys.py text.txt text.keys   # the keys that people press for it
./type say text.keys                  # what the field shows; add --rules for the engine's rules
./type check text.keys --show 20      # counts and lists the words that come out wrong
```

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
