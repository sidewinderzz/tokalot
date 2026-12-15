"""
Builds the keyboard's word-pair table (app/src/main/assets/keyboard/en_US_pairs.txt.gz): which word tends to follow
which, from the English sentences of Tatoeba (https://tatoeba.org, CC BY 2.0 FR; some CC0).

    python3 tools/keyboard/make_pairs.py eng_sentences.tsv,common_voice_en.txt app/src/main/assets/keyboard typing-sentences.txt

common_voice_en.txt is Mozilla Common Voice's English sentences (CC0), as in FUTO's swipe-5 data; the last argument leaves out
the sentences the typing benchmark types, so the benchmark never scores words it was trained on.

eng_sentences.tsv is https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2 (unpacked).

Only words of the keyboard's own list (en_US.txt.gz) are counted, and only pairs inside one clause: a comma, full
stop, quote or other punctuation between two words breaks the pair, as the keyboard sees "the word before" the same way.

Output, one line per word (and, after those, per two-word context) that has followers, gzipped:
    word<TAB>next=lp,lift next=lp,lift ...
  lp    -ln P(next | word) in quarter nats, rounded: 0 is certain, 8 is about one time in 7, 20 about one in 150.
  lift  ln( P(next | word) / P(next) ) in quarter nats, never below 0: how much more likely the word makes it.
Best followers first (by lp), at most KEEP of them, each seen at least MIN_PAIR times, for words seen at least MIN_WORD times.
"""
import collections, gzip, math, os, re, sys

KEEP, MIN_PAIR, MIN_WORD = 10, 3, 30
KEEP3, MIN_TRIPLE, MIN_CONTEXT = 4, 3, 20  # two-word contexts: "thank you" -> very, so, for
BREAKS = re.compile(r"[.,;:!?()\"“”‘’«»—–\-\[\]/]+|\s+['’]|['’]\s+")
TOKEN = re.compile(r"^[a-z]+(?:'[a-z]+)?$")


def vocabulary(assets):
    words = set()
    with gzip.open(os.path.join(assets, "en_US.txt.gz"), "rt", encoding="utf-8") as f:
        for line in f:
            if line.startswith("="):
                break
            parts = line.rstrip("\n").split("\t")
            if len(parts) >= 2 and not (len(parts) > 2 and parts[2] == "x") and int(parts[1] or 0) > 0:
                words.add(parts[0].lower())
    return words


def main(sentences, assets, skip=None):
    """sentences: one or more files joined by commas, each a sentence per line (a tab-separated file uses its last column).
    skip: a file of sentences to leave out, so a benchmark's own sentences are never counted."""
    vocab = vocabulary(assets)
    leave = set()
    if skip:
        with open(skip, encoding="utf-8") as f:
            leave = {l.rstrip("\n").split("\t")[-1].strip().lower() for l in f}
    uni, pair, trip = collections.Counter(), collections.Counter(), collections.Counter()
    total = 0
    for path in sentences.split(","):
      with open(path, encoding="utf-8") as f:
        for line in f:
            text = line.rstrip("\n").split("\t")[-1].lower().replace("’", "'")
            if text.strip() in leave:
                continue
            for chunk in BREAKS.split(text):
                before = before2 = None
                for tok in chunk.split():
                    tok = tok.strip("'")
                    word = tok if TOKEN.match(tok) and tok in vocab else None
                    if word:
                        uni[word] += 1
                        total += 1
                        if before:
                            pair[(before, word)] += 1
                            if before2:
                                trip[(before2, before, word)] += 1
                    before2, before = before, word
    followers = collections.defaultdict(list)
    for (a, b), n in pair.items():
        if n >= MIN_PAIR and uni[a] >= MIN_WORD:
            followers[a].append((n, b))
    lines = []
    seen = collections.Counter()
    for (a, b), n in pair.items():
        seen[a] += n
    for a in sorted(followers):
        items = []
        for n, b in sorted(followers[a], reverse=True)[:KEEP]:
            p = n / seen[a]
            lp = round(-math.log(p) * 4)
            lift = max(0, round(math.log(p / (uni[b] / total)) * 4))
            items.append(f"{b}={lp},{lift}")
        lines.append(a + "\t" + " ".join(items))
    # After two words: lines `first second<TAB>next=lp,lift ...`, in the same file and format (the key has a space).
    ctx, by_ctx = collections.Counter(), collections.defaultdict(list)
    for (a, b, c), n in trip.items():
        ctx[(a, b)] += n
        if n >= MIN_TRIPLE:
            by_ctx[(a, b)].append((n, c))
    for (a, b) in sorted(by_ctx):
        if ctx[(a, b)] < MIN_CONTEXT:
            continue
        items = []
        for n, c in sorted(by_ctx[(a, b)], reverse=True)[:KEEP3]:
            lp = round(-math.log(n / ctx[(a, b)]) * 4)
            lift = max(0, round(math.log(n / ctx[(a, b)] / (uni[c] / total)) * 4))
            items.append(f"{c}={lp},{lift}")
        lines.append(f"{a} {b}\t" + " ".join(items))
    with gzip.GzipFile(os.path.join(assets, "en_US_pairs.txt.gz"), "wb", mtime=0) as g:
        g.write(("\n".join(lines) + "\n").encode("utf-8"))
    size = os.path.getsize(os.path.join(assets, "en_US_pairs.txt.gz"))
    print(f"{total} words counted, {len(pair)} pairs seen, {len(lines)} words with followers, "
          f"{sum(len(l.split()) - 1 for l in lines)} pairs kept, {size / 1e6:.2f} MB")


if __name__ == "__main__":
    main(*sys.argv[1:])
