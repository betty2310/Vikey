#!/usr/bin/env python3
"""Delete held and slid (HeldDelete.kt), through the app's real touch path. Setup as for livetest.py. Exit code = number of failures."""
import re, sys, time
from livetest import clear_field, field_text, find_field
from sentencetest import debug
from tap_type import DENS, W, ime_top, layout, sh, type_text
KEYS, TEXT = "xin chaof banj nhes toois nay ddi chowi", "xin chào bạn nhé tối nay đi chơi"
STOPS = {TEXT[:i] for i in range(len(TEXT)) if i == 0 or TEXT[i - 1] == " "}      # where a word step can end
STEP = 24 * W / DENS / 402

def words(n): return -(16 + STEP * (n - 1) + STEP / 2)      # dp from Delete, in the middle of the nth word's step

def finger(*moves):
    """Presses Delete, then: a number waits so many seconds, a tuple slides to so many dp from the key. Lifts at the end."""
    x, y = layout()["\b"]; y += ime_top(); at = x; cmds = ["input motionevent DOWN %d %d" % (x, y)]
    for m in moves:
        if isinstance(m, tuple):
            to = x + m[0] * DENS
            cmds += ["input motionevent MOVE %d %d" % (at + (to - at) * i / 4, y) for i in range(1, 5)]; at = to
        else: cmds.append("sleep %.2f" % m)
    sh("; ".join(cmds + ["input motionevent UP %d %d" % (at, y)])); time.sleep(0.6)

def strip():
    debug("--ez report true"); return re.findall(r"strip=(.*?) ready=", sh("logcat -d -s VikeyTest:I"))[-1]

def tap_cell(i, taps=1):
    debug("--ez keys true"); x, y = re.findall(r"cell%d=(\d+),(\d+)" % i, sh("logcat -d -s VikeyTest:I"))[-1]
    sh("; sleep 0.1; ".join(["input tap %s %s" % (x, y)] * taps)); time.sleep(0.8)      # a double tap as fast as a person's
def tap_first_cell(): tap_cell(0)

def main():
    fx, fy = find_field(); sh("input tap %d %d" % (fx, fy)); time.sleep(1)
    debug("--ez autocap false --ez sentence true"); sh("input tap %d %d" % (fx, fy)); time.sleep(1.5)
    top = ime_top(); fails = total = 0

    def check(name, wanted, got=None):
        nonlocal fails, total
        got = field_text() if got is None else got
        ok = wanted(got) if callable(wanted) else got == wanted
        total += 1; fails += not ok; print("%-4s %-44s got=%r%s" % ("ok" if ok else "FAIL", name, got, "" if ok or callable(wanted) else " expected=%r" % wanted), flush=True)
    def start(keys=KEYS, text=TEXT):
        clear_field(); debug("--ei lang 1 --ez letters true"); type_text(keys, top); time.sleep(0.8)
        if text: check("typed", text)

    start(); finger(0.9); check("held under 1.2 s: letters", lambda t: TEXT.startswith(t) and 3 <= len(TEXT) - len(t) <= 13)
    check("  no Undo for letters", lambda s: "×" not in s, strip())
    start(); finger(1.9); check("held longer: whole words", lambda t: t in STOPS and len(TEXT) - len(t) > 13)
    tap_first_cell(); check("  Undo", TEXT)
    start(); finger((words(3),)); check("slide: 3 words", "xin chào bạn nhé tối ")
    check("  the bar offers what went, and an x", "nay đi chơi|×", strip())
    type_text("hocj baif", top); time.sleep(0.8); check("  Telex goes on after it", "xin chào bạn nhé tối học bài")
    check("  and Undo is gone", lambda s: "nay đi chơi" not in s, strip())
    start(); finger((words(3),)); check("slide again: Undo is there", "nay đi chơi|×", strip())
    sh("input keyevent 21"); time.sleep(0.8); check("  the cursor moves: Undo is gone", lambda s: "nay đi chơi" not in s, strip())
    start(); finger((words(3),)); tap_cell(1); check("the x: the words stay deleted", "xin chào bạn nhé tối ")
    check("  next words in the bar", lambda s: s != "" and "×" not in s, strip())
    type_text("hocj baif", top); time.sleep(0.8); check("  type on", "xin chào bạn nhé tối học bài")
    start(); finger((words(3),)); tap_cell(1, taps=2); check("the x tapped twice: no word is typed", "xin chào bạn nhé tối ")
    start(); finger((-340,), 2.5); tap_cell(1); check("the x with nothing left: an empty bar", "", strip()); check("  and an empty field", "")
    start(); finger((words(3),)); tap_first_cell(); type_text(" nhes", top); time.sleep(0.8); check("slide, Undo, type on", TEXT + " nhé")
    start(); finger((words(4),), (words(1),)); check("slide, back to 1 word", "xin chào bạn nhé tối nay đi ")
    start(); finger((words(3),), (0,)); check("slide, all the way back: nothing goes", TEXT)
    type_text(" nhes", top); time.sleep(0.8); check("  type on", TEXT + " nhé")
    start(); finger((-340,), 2.5); check("slide, rest at the left edge: all goes", "")
    start(); finger(4.0); check("held 4 s: all goes", "")
    start(); finger(4.0, (14,)); check("held, then right: words come back", lambda t: t != "" and t in STOPS)
    start(); finger(4.0, (20,), 3.5); check("held, then rest at the right edge", TEXT)
    start("mootj hai\nba boons", "một hai\nba bốn"); finger((words(3),)); check("slide over a line break", "một hai")
    start("mootj hai\nba boons", "một hai\nba bốn"); finger(0.85); check("held: waits at the start of the line", "một hai\n")
    start(); sh("; ".join(["input keyevent 21; sleep 0.2"] * 4)); time.sleep(0.5)      # arrows sent back to back get lost
    finger((words(1),)); check("in the middle of a text", "xin chào bạn nhé tối nay chơi"); tap_first_cell(); check("  Undo", TEXT)
    start(); sh("; ".join(["input keycombination 59 21; sleep 0.2"] * 4)); time.sleep(0.5)
    finger((words(1),)); check("with 'chơi' selected", "xin chào bạn nhé tối nay "); tap_first_cell(); check("  Undo", TEXT)
    start("ok em test ", "ok em test "); finger(0.6); check("held right after auto switch: no 'tét'", lambda t: "ok em test".startswith(t) and len(t) > 3)
    start("2+3", "2+3"); tap_first_cell(); check("quick math", "5"); finger(0.1); check("  Delete undoes it", "2+3")
    debug("--ez autocap true"); print("%d/%d passed" % (total - fails, total)); sys.exit(fails)

if __name__ == "__main__": main()
