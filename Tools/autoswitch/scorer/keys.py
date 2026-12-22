"""The keys people press to type a text in Telex, for type.cpp.

  keys.py TEXT.txt OUT.keys      one message per line

The habits were counted in comments that people typed in Telex without a Vietnamese keyboard: 4 in 10 put the tone key at the end of the word,
3 in 10 right after the vowel, the others anywhere. Almost all type "ee" together, and a few people add the second e at the end ("viete").
OUT.keys has a line per word (W, keys, the word in lowercase), per character between words (S, character) and per one that Telex has no key for (X)."""
import sys, re, random, unicodedata

TONES = {'́': 's', '̀': 'f', '̉': 'r', '̃': 'x', '̣': 'j'}
HAT, BREVE, HORN = '̂', '̆', '̛'
MARKS = set(" ,.;:?!'\"()-/0123456789")
OPEN = dict(zip('òa óa ỏa õa ọa òe óe ỏe õe ọe ùy úy ủy ũy ụy'.split(), 'oà oá oả oã oạ oè oé oẻ oẽ oẹ uỳ uý uỷ uỹ uỵ'.split()))      # hòa -> hoà, as the engine writes it

class Writer:
    def __init__(self, rnd):
        self.rnd = rnd
        x = rnd.random(); self.tone = 'end' if x < .4 else 'vowel' if x < .7 else 'any'
        x = rnd.random(); self.uo = 'uow' if x < .45 else 'late' if x < .72 else 'uwo' if x < .88 else 'uwow'      # ươ
        self.late = .55 if rnd.random() < .06 else .017      # how often the second a, e, o or d comes after the rest of the word

    def keys(self, word):
        """None when Telex can't type the word."""
        rnd, letters, tone = self.rnd, [], ''
        for ch in word:
            base, *marks = unicodedata.normalize('NFD', ch); low = base.lower(); mark = ''
            if low == 'đ': letters.append(('dD'[base == 'Đ'], 'd')); continue
            if not 'a' <= low <= 'z': return None
            for m in marks:
                if m in TONES and not tone: tone = TONES[m]
                elif m == HAT and low in 'aeo': mark = low
                elif (m == BREVE and low == 'a') or (m == HORN and low in 'ou'): mark = 'w'
                else: return None
            letters.append((base, mark))
        vowels = [i for i, (b, _) in enumerate(letters) if b.lower() in 'aeiouy']
        if len(vowels) > 1 and vowels[0] == 1 and (word[0].lower() == 'q' or word[:2].lower() == 'gi'): del vowels[0]      # qu, gi: a consonant
        if not vowels: return None if tone else ''.join(b + m for b, m in letters)
        out, end, i, last = [], [], 0, len(letters) - 1      # end: the marks typed after the rest
        while i <= last:
            b, mark = letters[i]
            if mark == 'w' and b.lower() == 'u' and i < last and letters[i + 1][1] == 'w':
                o = letters[i + 1][0]; how = self.uo if rnd.random() < .85 else rnd.choice(['uow', 'late', 'uwo', 'uwow'])
                out += [b + 'w' * (how in ('uwo', 'uwow')), o + 'w' * (how in ('uow', 'uwow'))]
                if how == 'late': end.append('w')
                i += 2; continue
            late = {'': 0, 'w': .12 if b.lower() == 'u' else .06, 'd': self.late / 4 if i == 0 and last > 1 and not any(m for _, m in letters[1:]) else 0}.get(mark, self.late)
            if i < last and rnd.random() < late: out.append(b); end.append(mark)
            else: out.append(b + mark)
            i += 1
        v = vowels[-1]
        if tone and end and end != ['w'] and rnd.random() < .12: out[v] += tone; out += end      # "viejte": rare
        elif not tone or (end and end != ['w']): out += end + [tone]
        else:
            out += end; x = rnd.random()
            if v < last:      # a consonant ends the word: at the end, before it ("vieets"), or on the first vowel
                a, b = {'end': (.97, 1), 'vowel': (.05, 1), 'any': (.56, .97)}[self.tone]; at = None if x < a else v if x < b else vowels[0]
            elif len(vowels) > 1: at = None if x < {'end': .97, 'vowel': .15, 'any': .75}[self.tone] else v - 1
            else: at = None
            if at is None: out.append(tone)
            else: out[at] += tone
        out = ''.join(out); return out.upper() if len(word) > 1 and word.isupper() else out

def main(source, target):
    with open(target, 'w', encoding='utf-8') as f:
        for n, line in enumerate(open(source, encoding='utf-8')):
            writer = Writer(random.Random(n)); f.write('M\n')
            for t in re.findall(r'[^\W\d_]+|.', unicodedata.normalize('NFC', line.strip())):
                if not t.isalpha(): f.write(f'S\t{t}\n' if t in MARKS else 'X\n'); continue
                keys = t if t.isascii() else writer.keys(t); t = t.lower()
                f.write(f'W\t{keys}\t{t[:-2] + OPEN.get(t[-2:], t[-2:])}\n' if keys else 'X\n')

if __name__ == '__main__': main(*sys.argv[1:])
