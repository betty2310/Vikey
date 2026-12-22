#!/usr/bin/env python3
"""Auto switch by the whole sentence, through the app: types Tools/autoswitch/scorer/cases.tsv (or another file like it) by touch and reads
the field and the language back. Setup as for livetest.py, which checks the engine's rules. Exit code = number of failures."""
import os, re, sys, time
from livetest import clear_field, field_text, find_field
from tap_type import ime_top, layout, sh, type_text
CASES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "Tools", "autoswitch", "scorer", "cases.tsv")

def debug(extras): sh("am broadcast -a app.vikey.DEBUG -p app.betty.vikey %s >/dev/null" % extras); time.sleep(0.4)

def report():
    """(whether the scorer decides, the language on the VI/EN key)"""
    debug("--ez report true"); lines = re.findall(r"lang=(\d) sentence=(\w+)", sh("logcat -d -s VikeyTest:I"))
    return (lines[-1][1] == "true", lines[-1][0]) if lines else (None, None)

def main():
    x, y = find_field(); sh("input tap %d %d" % (x, y)); time.sleep(1)
    debug("--ez autocap false --ez sentence true"); sh("input tap %d %d" % (x, y)); time.sleep(1.5)
    if not report()[0]: raise SystemExit("the scorer is off: is AutoSwitch.bin the one of this engine?")
    top = ime_top(); vi_en = layout()["\x01"]; fails = total = 0
    for line in open(sys.argv[1] if len(sys.argv) > 1 else CASES, encoding="utf-8"):
        if line.startswith("#") or not line.strip(): continue
        start, keys, expected, language = line.rstrip("\n").split("\t")[:4]
        clear_field(); debug("--ei lang %s --ez letters true --ez learnedreset true" % start)
        for part in re.split(r"([#~@])", keys.replace("<", "\b").replace("|", "\n")):      # Delete and Return go in one batch with the letters: a gap would be a pause
            if part == "#": sh("input tap %d %d" % (vi_en[0], top + vi_en[1])); time.sleep(5.2)      # a switch by hand pauses auto switch for 5 s (D21)
            elif part == "~": time.sleep(0.9)
            elif part == "@": debug("--ei lang " + report()[1])      # forgets what was typed, as a cursor move does
            elif part: type_text(part, top)
        got, now = (field_text() or "").replace("\n", "|"), report()[1]
        ok = got == expected and language in (now, "-"); total += 1; fails += not ok      # -: any language
        print("%-4s %s got=%r %s expected=%r %s" % ("ok" if ok else "FAIL", keys, got, now, expected, language), flush=True)
    debug("--ez autocap true --ez learnedreset true"); print("%d/%d passed" % (total - fails, total)); sys.exit(fails)

if __name__ == "__main__": main()
