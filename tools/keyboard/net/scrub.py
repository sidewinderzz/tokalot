#!/usr/bin/env python3
"""
Scrubs a person's own Tokalot dictations and notes down to sentences safe to mix into the PUBLIC keyboard model.

Runs on the person's own computer. Reads Tokalot's history.json and notes.json (and a tokalot-sync.json if given),
and writes only sentences that:
  - use only common, lower-case English words from the keyboard's word list (top COMMON_RANK by frequency), plus "I";
  - contain no digits, links, emails, @ or # tags, and no capitalised word except at the start and "I";
  - contain no "topic word": a word this person says far more often than English in general does (their trade,
    their places, their people), found from the text itself, so no list of such words is needed or published;
  - are 4 to 30 words long, and appear once.
Nothing else leaves the computer. Writes, next to --out:
  scrubbed.txt   the kept sentences, one per line (the only file meant for training)
  sample50.txt   50 random kept lines, for the person to read before anything is used
  stats.txt      counts only (how many sentences, why each was dropped); no text

Standard library only. Example (Windows):
  py tools\\keyboard\\net\\scrub.py --words app\\src\\main\\assets\\keyboard\\en_US.txt.gz --out D:\\dev\\scrub
     (finds %APPDATA%\\Tokalot\\history.json and notes.json by itself)
"""
import argparse, collections, gzip, json, math, os, random, re, sys

COMMON_RANK = 15000      # only the most common words of the list count as common
TOPIC_RATIO = 8.0        # said this many times more often than English expects ...
TOPIC_MIN = 4            # ... and at least this many times: a topic word
MIN_WORDS, MAX_WORDS = 4, 30

def load_words(path):
    """The keyboard list: word<TAB>probability(0-255). Returns {lower-case word: rank} for lower-case entries."""
    rows = []
    with gzip.open(path, 'rt', encoding='utf-8') as f:
        for line in f:
            if line.startswith('#') or '\t' not in line:
                continue
            p = line.rstrip('\n').split('\t')
            w = p[0]
            if len(p) > 2 and p[2] == 'x':      # never offered: rude or not really a word
                continue
            try:
                prob = int(p[1])
            except ValueError:
                continue
            if w and w == w.lower() and re.fullmatch(r"[a-z]+(?:'[a-z]+)?", w):
                rows.append((prob, w))
    rows.sort(key=lambda r: -r[0])
    return {w: i for i, (_, w) in enumerate(rows)}

def texts_from(node, out):
    """Every Text / text / Raw-free string in a Tokalot JSON file (history entries, notes, sync file)."""
    if isinstance(node, dict):
        for k, v in node.items():
            if k in ('Text', 'text') and isinstance(v, str):
                out.append(v)
            else:
                texts_from(v, out)
    elif isinstance(node, list):
        for v in node:
            texts_from(v, out)

SPLIT = re.compile(r'(?<=[.!?])\s+|\n+')
TOKEN = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)?|[^\sA-Za-z]")

def sentences(text):
    for s in SPLIT.split(text):
        s = s.strip()
        if s:
            yield s

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--words', required=True, help='app/src/main/assets/keyboard/en_US.txt.gz')
    ap.add_argument('--out', required=True, help='folder for scrubbed.txt, sample50.txt, stats.txt')
    ap.add_argument('--in', dest='inputs', nargs='*', default=None, help='Tokalot JSON files (default: %%APPDATA%%\\Tokalot history.json + notes.json)')
    ap.add_argument('--exclude', nargs='*', default=[], help='text files whose sentences must never be kept (the bench sets)')
    a = ap.parse_args()

    inputs = a.inputs
    if not inputs:
        base = os.path.join(os.environ.get('APPDATA', ''), 'Tokalot')
        inputs = [p for p in (os.path.join(base, 'history.json'), os.path.join(base, 'notes.json')) if os.path.exists(p)]
    if not inputs:
        sys.exit('No Tokalot files found; pass them with --in')

    rank = load_words(a.words)
    common = {w for w, r in rank.items() if r < COMMON_RANK}

    raw = []
    for p in inputs:
        with open(p, encoding='utf-8') as f:
            texts_from(json.load(f), raw)

    exclude = set()
    for p in a.exclude:
        with open(p, encoding='utf-8') as f:
            exclude |= {l.strip().lower() for l in f if l.strip()}

    sents = [s for t in raw for s in sentences(t)]
    words = [[w for w in TOKEN.findall(s) if w[0].isalpha()] for s in sents]

    # Topic words: how often this person says each word, against how often English would put it in that many words.
    said = collections.Counter(w.lower().replace('’', "'") for ws in words for w in ws)
    total = sum(said.values()) or 1
    # Zipf: the word at rank r has a share of about 1 / (r * ln N).
    norm = math.log(max(len(rank), 2))
    topic = {w for w, n in said.items() if n >= TOPIC_MIN and w in rank and
             n / total > TOPIC_RATIO / ((rank[w] + 1) * norm)}
    # The commonest words are never topic words, however often they come up.
    topic = {w for w in topic if rank[w] >= 300}

    why = collections.Counter()
    kept, seen = [], set()
    for s, ws in zip(sents, words):
        if not MIN_WORDS <= len(ws) <= MAX_WORDS: why['too short or long'] += 1; continue
        if re.search(r'\d|@|#|https?:|www\.|\.com|[/\\_=<>{}\[\]|~^*$%&+]', s): why['number, link or symbol'] += 1; continue
        if any(w[0].isupper() and w != 'I' and not (i == 0) and not w.startswith("I'") and not w.startswith('I’') for i, w in enumerate(ws)):
            why['capitalised word (name, place, brand)'] += 1; continue
        low = [w.lower().replace('’', "'") for w in ws]
        if any(w not in common and w not in ('i', "i'm", "i'll", "i'd", "i've") for w in low): why['uncommon word'] += 1; continue
        if any(w in topic for w in low): why['topic word'] += 1; continue
        key = ' '.join(low)
        if key in seen: why['repeat'] += 1; continue
        if key in exclude or s.strip().lower() in exclude: why['in a bench set'] += 1; continue
        seen.add(key); kept.append(s)

    os.makedirs(a.out, exist_ok=True)
    with open(os.path.join(a.out, 'scrubbed.txt'), 'w', encoding='utf-8') as f:
        f.write('\n'.join(kept) + '\n')
    rnd = random.Random(7)
    with open(os.path.join(a.out, 'sample50.txt'), 'w', encoding='utf-8') as f:
        f.write('\n'.join(rnd.sample(kept, min(50, len(kept)))) + '\n')
    with open(os.path.join(a.out, 'stats.txt'), 'w', encoding='utf-8') as f:
        f.write(f'files: {len(inputs)}\ntexts: {len(raw)}\nsentences: {len(sents)}\nwords: {total}\nkept: {len(kept)} sentences, {sum(len(TOKEN.findall(k)) for k in kept)} tokens\n'
                f'topic words found: {len(topic)}\ndropped:\n' + ''.join(f'  {k}: {v}\n' for k, v in why.most_common()))
    print(open(os.path.join(a.out, 'stats.txt'), encoding='utf-8').read())

if __name__ == '__main__':
    main()
