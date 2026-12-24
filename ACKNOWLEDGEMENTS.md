# Acknowledgements

This app is built on the code and data below. The app contains only word statistics counted from the data, never the text itself.

## Code

- [Vikey](https://github.com/tonyminibot/Vikey), the original project, Tony Dinh (GPL-3.0)
- [OpenKey](https://github.com/tuyenvm/OpenKey), Tuyen Mai (GPL-3.0)
- [AndroidX and Jetpack Compose](https://github.com/androidx/androidx), The Android Open Source Project (Apache-2.0)
- [Kotlin](https://github.com/JetBrains/kotlin), JetBrains (Apache-2.0)
- [Material Symbols](https://github.com/google/material-design-icons), Google (Apache-2.0): the icons in the app's screens

## Word data (counted into the app)

[NOTICES.txt](NOTICES.txt) has the full notices of the English Speller Database, Emojibase and Unicode CLDR.

Only frequency counts, word-pair and word-triple counts, a list of English word forms, a small next-word network trained on the FineWeb and Reddit text below, and the two auto-switch formulas of the Android app (trained on FineWeb-2 and WildChat) are built in.

- [FrequencyWords (OpenSubtitles 2018)](https://github.com/hermitdave/FrequencyWords), Hermit Dave (CC BY-SA 4.0)
- [SCOWL / English Speller Database](https://github.com/en-wl/wordlist), en_US Hunspell dictionary, English word forms (plurals, verb forms). Copyright 2000-2026 by Kevin Atkinson. Permission to use, copy, modify, distribute, and sell any part of the English Speller Database (ESDB, previously known as SCOWLv2), or word lists created from it, is hereby granted without fee, provided that the above copyright notice appears in all copies and that both the above copyright notice and this notice appear in supporting documentation. Kevin Atkinson makes no representations about the suitability of this database for any purpose. It is provided "as is" without express or implied warranty.
- [FineWeb-2 and FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb-2), Hugging Face (ODC-By 1.0)
- [WildChat](https://huggingface.co/datasets/allenai/WildChat-1M), Allen Institute for AI (ODC-By 1.0)
- [HPLT v2](https://hplt-project.org), High Performance Language Technologies (CC0)
- [MADLAD-400](https://huggingface.co/datasets/allenai/MADLAD-400), Google (ODC-By 1.0)
- [Reddit comments](https://huggingface.co/datasets/tensorshield/reddit_dataset_157), tensorshield/reddit_dataset_157 (MIT)
- [Vietnamese forums and reader comments](https://github.com/tonyminibot/Vikey/blob/main/ACKNOWLEDGEMENTS.md), VnExpress, Tuổi Trẻ, Tinhte, Otofun, Dạy Nhau Học (word statistics)
- [Emoji names and keywords (CLDR)](https://cldr.unicode.org), Unicode, Inc. (Unicode License v3)
- [Emojibase](https://emojibase.dev), Miles Johnson (MIT)

## Test data (not in the app)

Used only to measure and tune accuracy.

- [ViLexNorm](https://github.com/ngxtnhi/ViLexNorm), Nguyen et al., EACL 2024 (CC BY-NC-SA 4.0)
- [UIT-ViCTSD](https://huggingface.co/datasets/tarudesu/ViCTSD), UIT NLP Group (research use)
- [VietMix](https://huggingface.co/datasets/razent/vietmix), EACL 2026 (research use)
- [Tap typing with touch sensing images](https://github.com/google-research-datasets/tap-typing-with-touch-sensing-images), Google Research (CC BY 4.0)
- [How We Type: Mobile](https://userinterfaces.aalto.fi/how-we-type-mobile), Aalto University (research use)
- [GitHub Typo Corpus](https://github.com/mhagiwara/github-typo-corpus), Hagiwara & Mita, LREC 2020 (research use)
- [Birkbeck spelling error corpus](https://www.dcs.bbk.ac.uk/~roger/corpora.html), Roger Mitton (free to use)
- [Lists of common misspellings](https://en.wikipedia.org/wiki/Wikipedia:Lists_of_common_misspellings), Wikipedia (CC BY-SA 4.0)
- [Hacker News](https://news.ycombinator.com) comments (the original project's test of the suggestion bar)

