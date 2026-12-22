"""What the scorer learns from: Vietnamese web pages of FineWeb-2 and English prompts of WildChat (both ODC-By 1.0), as parquet files from
https://huggingface.co/datasets/HuggingFaceFW/fineweb-2 (data/vie_Latn/train) and https://huggingface.co/datasets/allenai/WildChat-1M (data).
Pages of voz and daynhauhoc are left out: messages from there are the test.

  data.py words OUT.tsv FINEWEB...              plain-letter words between Vietnamese ones, with their counts
  data.py count CHOICES.tsv OUT.pkl FINEWEB...  how often each reading of an unclear word is meant, and next to which words
  data.py lines OUT.txt FINEWEB                 lines written the way people chat, to train the formulas on
  data.py prompts OUT.txt CHAT.txt WILDCHAT...  what people ask a chatbot in English, for the same; one in eight gets some Vietnamese of CHAT.txt
"""
import sys, re, collections, pickle, unicodedata, random
from multiprocessing import Pool
import pyarrow.parquet as pq

TEST_SITES = re.compile(r'voz|daynhauhoc', re.I)
FORUM = re.compile(r'forum|dien-?dan|showthread|/threads?/|viewtopic|/topic|/t/\d|hoi-?dap|/question|webtretho|tinhte|otofun|lamchame|f319|otosaigon|vn-zoom|5giay|hocmai|spiderum|kenhsinhvien|comment', re.I)
TOKEN = re.compile(r'[^\W\d_]+|[.!?\n]|[,;:]|[^\s\w]')
MARKED = re.compile(r'[à-ỹđ]')
CHAT = set('ace bik bro chớ clgt cmt cx dc dm dza dzui fen haha hahaha hehe hic hihi hihihi hjhj hok huhu iu iêu kkk kkkk ko mik mjk mk mợ nghen nhìu ntn '
           'oki okie roài rùi tao thik thjk thui thớt trym tui uh uk vcl vkl vl wá zui zậy ổng'.split())
CHATTY = set('ad bn hen ib inbox mn nha ờ'.split())
SMILEY = re.compile(r'[:=]\)+|:\(+|=\(+|:v\b|\^\^|:P\b|=\]\]+|@@|:-\)|\)\)\)+')
LONE_K = re.compile(r'(?<![\w])k(?![\w])', re.I)

def is_chat(line, tokens):
    n = sum(w in CHAT for w in tokens) + .5 * sum(w in CHATTY for w in tokens) + len(SMILEY.findall(line)) + len(LONE_K.findall(line))
    return n >= max(1, .025 * len(tokens))

def pages(path, first, last):
    f = pq.ParquetFile(path)
    for g in range(first, last):
        t = f.read_row_group(g, columns=['url', 'text'])
        for i, (url, text) in enumerate(zip(t['url'].to_pylist(), t['text'].to_pylist())):
            if not TEST_SITES.search(url): yield i, url, text

def lines_of(path, first, last):
    """(kind, tokens): chat lines, forum pages, and one other page in 8"""
    for i, url, text in pages(path, first, last):
        site = 'forum' if FORUM.search(url) else 'other'
        for line in unicodedata.normalize('NFC', text).split('\n'):
            tokens = TOKEN.findall(line.lower())
            if len(tokens) < 2: continue
            kind = 'chat' if is_chat(line, tokens) else site
            if kind != 'other' or i % 8 == 0: yield kind, tokens

def near_marked(marked, j): return any(marked[max(0, j - 4):j]) or any(marked[j + 1:j + 5])

def words_job(job):
    seen = collections.Counter()
    for _, tokens in lines_of(*job):
        marked = [bool(MARKED.search(w)) for w in tokens]
        for j, w in enumerate(tokens):
            if 2 <= len(w) <= 16 and w.isascii() and w.isalpha() and near_marked(marked, j): seen[w] += 1
    return seen

def neighbour(w): return w if w[0].isalpha() else '<s>' if w in '.!?\n' else '<,>' if w in ',;:' else '<o>'

def count_job(job):
    out = {k: (collections.Counter(), collections.Counter()) for k in ('chat', 'forum', 'other')}
    for kind, tokens in lines_of(*job):
        marked = [bool(MARKED.search(w)) for w in tokens]; word, pair = out[kind]
        for j, w in enumerate(tokens):
            if w not in READINGS or not (marked[j] or near_marked(marked, j)): continue      # plain letters count only inside Vietnamese text
            word[w] += 1
            pair[neighbour(tokens[j - 1] if j else '\n') + ' ' + w] += 1
            nxt = neighbour(tokens[j + 1] if j + 1 < len(tokens) else '\n')
            if nxt not in READINGS: pair[w + ' ' + nxt] += 1      # a pair of two readings counts once, from its second word
    return out

URL = re.compile(r'https?://|www\.|\b[\w-]+\.(com|vn|net|org|io|me|co|info|html)\b|\S+@\S+', re.I); WORD = re.compile(r'[^\W\d_]+')

def lines_job(job):
    out = []
    for _, url, text in pages(*job):
        kept = 0
        for line in text.split('\n'):
            line = re.sub(r'\s+', ' ', unicodedata.normalize('NFC', line.replace('’', "'").replace('“', '"').replace('”', '"'))).strip()
            if len(line) > 1200 or URL.search(line): continue
            for s in [line] if len(line) <= 300 else re.split(r'(?<=[.!?])\s+', line):      # long posts: sentence by sentence
                w = WORD.findall(s)
                if kept >= 40 or not 3 <= len(w) <= 60 or len(s) > 400 or not is_chat(s, TOKEN.findall(s.lower())): continue
                if sum(bool(MARKED.search(x.lower())) for x in w) < .35 * len(w) or sum(c.isdigit() for c in s) > .15 * len(s): continue
                if sum(c.isupper() for c in s) > .4 * len(s) or re.search(r'[|{}<>=©®]', s): continue
                out.append(s); kept += 1
    return out

CODE = re.compile(r'[{};=<>\\|$/\[\]*_#]')

def once(lines):
    seen = set()
    for line in lines:
        key = re.sub(r'[\W\d_]+', '', line.lower())
        if key not in seen: seen.add(key); yield line

def with_vietnamese(prompt, chat, rnd):
    """One to three words of a chat line in place of a word: "we had phở for lunch". Without such sentences the formulas learn that
    whatever stands between English words is English."""
    words = WORD.findall(rnd.choice(chat)); i = rnd.choice([i for i, w in enumerate(words) if MARKED.search(w.lower())])
    there = rnd.choice(list(WORD.finditer(prompt)))
    return prompt[:there.start()] + ' '.join(words[i:i + rnd.choice((1, 1, 1, 2, 2, 3))]) + prompt[there.end():]

def write(path, lines):
    with open(path, 'w', encoding='utf-8') as f: f.writelines(line + '\n' for line in lines)

def set_readings(r): global READINGS; READINGS = r

def jobs(shards, step=20):
    for p in shards:
        n = pq.ParquetFile(p).num_row_groups
        yield from ((p, i, min(n, i + step)) for i in range(0, n, step))

if __name__ == '__main__':
    what, a = sys.argv[1], sys.argv[2:]
    if what == 'words':
        total = collections.Counter()
        with Pool() as pool:
            for c in pool.imap_unordered(words_job, jobs(a[1:])): total.update(c)
        with open(a[0], 'w') as f: f.writelines(f'{w}\t{n}\n' for w, n in total.most_common() if n >= 2)
    elif what == 'count':
        readings = {w for l in open(a[0], encoding='utf-8') for w in l.split()}
        words = {k: collections.Counter() for k in ('chat', 'forum', 'other')}; pairs = {k: collections.Counter() for k in words}
        with Pool(initializer=set_readings, initargs=(readings,)) as pool:
            for r in pool.imap_unordered(count_job, jobs(a[2:])):
                for k, (word, pair) in r.items():
                    words[k].update(word); pairs[k].update(pair)
                    if len(pairs[k]) > 5_000_000: pairs[k] = collections.Counter({p: n for p, n in pairs[k].items() if n > 1})      # memory
        pickle.dump({k: (dict(words[k]), {p: n for p, n in pairs[k].items() if n > 1}) for k in words}, open(a[1], 'wb'))
    elif what == 'lines':
        with Pool() as pool: found = [x for r in pool.imap(lines_job, jobs([a[1]])) for x in r]
        random.Random(8).shuffle(found); write(a[0], once(found))
    elif what == 'prompts':
        found, chat, rnd = [], open(a[1], encoding='utf-8').read().splitlines(), random.Random(8)
        for path in a[2:]:
            for batch in pq.ParquetFile(path).iter_batches(columns=['conversation', 'language'], batch_size=1000):
                for talk, language in zip(batch['conversation'].to_pylist(), batch['language'].to_pylist()):
                    s = re.sub(r'\s+', ' ', talk[0]['content'] or '').strip()
                    if language == 'English' and 8 <= len(s) <= 300 and s.isascii() and len(WORD.findall(s)) in range(3, 61) and not URL.search(s) and not CODE.search(s): found.append(s)
        rnd.shuffle(found); write(a[0], (s if i % 8 else with_vietnamese(s, chat, rnd) for i, s in enumerate(once(found))))
