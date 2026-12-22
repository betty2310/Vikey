"""Writes AutoSwitch.bin the way Engine/AutoSwitchScorer.h reads it: the word table, then the two formulas.

  pack.py CHOICES.tsv OUT.bin COUNTS.pkl...      the table from data.py's counts; OUT.bin keeps the formulas it has
"""
import sys, os, math, pickle, struct, collections
import numpy as np

INPUTS, UNITS = (24, 11), 16      # of the two formulas: FIRST_INPUTS and NEXT_INPUTS in AutoSwitchScorer.h
WEIGHT = {'chat': 10, 'forum': 1, 'other': .05}      # lines written the way people chat count most
MIN_PAIR, MIN_GAIN = 7.5, 1      # a pair is kept when it was seen this often per file of counts and moves the choice by this much (log odds)

def formula_size(n): return 2 * n + n * UNITS + 2 * UNITS + 1

def write(path, seen, pairs, formulas):
    """seen: word -> count. pairs: 'word next' -> count, 1 or more. formulas: two float arrays (mean, spread, in, bias, out, last)."""
    names = sorted(set(seen) | {w for p in pairs for w in p.split(' ')}, key=lambda w: w.encode()); at = {w: i for i, w in enumerate(names)}
    assert len(names) < 65536
    keys = sorted((at[a], at[b], n) for (a, b), n in ((p.split(' '), n) for p, n in pairs.items()))
    blob = [w.encode() for w in names]; pad = lambda b: b + b'\0' * (-len(b) % 4); u32 = lambda a: np.asarray(a, '<u4').tobytes()
    start = np.zeros(len(names) + 1, int); np.add.at(start, [k[0] + 1 for k in keys], 1)
    out = b'VKAS0001' + struct.pack('<6I', len(names), len(keys), sum(map(len, blob)), *INPUTS, UNITS)
    out += u32(np.cumsum([0] + [len(b) for b in blob])) + pad(b''.join(blob)) + u32([seen.get(w, 0) for w in names]) + u32(np.cumsum(start))
    out += pad(np.array([k[1] for k in keys], '<u2').tobytes() + np.array([min(255, round(17 * math.log(k[2]))) for k in keys], 'u1').tobytes())
    for n, f in zip(INPUTS, formulas): f = np.asarray(f, '<f4'); assert f.size == formula_size(n); out += f.tobytes()
    open(path, 'wb').write(out)
    print(f'{path}: {len(names)} words, {len(keys)} pairs, {len(out) / 1e6:.2f} MB')

def formulas_of(path):
    """The two formulas at the end of a file (zeros without one)."""
    sizes = [formula_size(n) for n in INPUTS]
    if not os.path.exists(path): return [np.zeros(s, '<f4') for s in sizes]
    f = np.frombuffer(open(path, 'rb').read()[-4 * sum(sizes):], '<f4'); return [f[:sizes[0]], f[sizes[0]:]]

def set_formulas(path, formulas):
    data = open(path, 'rb').read(); size = 4 * sum(map(formula_size, INPUTS))
    open(path, 'wb').write(data[:-size] + b''.join(np.asarray(f, '<f4').tobytes() for f in formulas))

def table(choices, counts):
    """What to keep of the counts: every choice, and the neighbours that change what the two readings say alone."""
    seen, pairs = collections.Counter(), collections.Counter()
    for path in counts:
        for kind, (words, two) in pickle.load(open(path, 'rb')).items():
            for w, n in words.items(): seen[w] += WEIGHT[kind] * n
            for p, n in two.items(): pairs[p] += WEIGHT[kind] * n
    seen = {w: round(n) for w, n in seen.items()}; pairs = {p: round(n) for p, n in pairs.items() if n >= 3}
    letters = collections.defaultdict(list); keep = {}
    for raw, form in choices.items(): letters[form].append(raw)
    alone = {raw: math.log((seen.get(raw, 0) + .5) / (seen.get(form, 0) + .5)) for raw, form in choices.items()}
    def look(raw, p, q):
        a, b = pairs.get(p, 0), pairs.get(q, 0)
        if a + b >= MIN_PAIR * len(counts) and abs(math.log((a + .5) / (b + .5)) - alone[raw]) >= MIN_GAIN: keep.update({x: n for x, n in ((p, a), (q, b)) if n})
    for p in list(pairs):
        a, b = p.split(' ')
        for raw in [b] * (b in choices) + letters.get(b, []): look(raw, f'{a} {raw}', f'{a} {choices[raw]}')
        for raw in [a] * (a in choices) + letters.get(a, []): look(raw, f'{raw} {b}', f'{choices[raw]} {b}')
    return {w: n for w, n in seen.items() if w in choices or w in letters}, keep

if __name__ == '__main__':
    choices = dict(l.rstrip('\n').split('\t') for l in open(sys.argv[1], encoding='utf-8'))
    write(sys.argv[2], *table(choices, sys.argv[3:]), formulas_of(sys.argv[2]))
