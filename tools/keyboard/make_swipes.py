"""
Turns real swipes from FUTO's swipe.futo.org data (MIT, Copyright (c) 2025 FUTO) into the lines SwipeAccuracyTest reads.
Get test.jsonl from https://huggingface.co/datasets/futo-org/swipe.futo.org, then:

    python3 tools/keyboard/make_swipes.py test.jsonl swipes.tsv          # all of them
    python3 tools/keyboard/make_swipes.py test.jsonl swipes.tsv 300      # a fixed random sample

and to score the whole set:

    SWIPES=$PWD/swipes.tsv gradle testReleaseUnitTest --tests com.tokalot.app.SwipeAccuracyTest --rerun -i

Output, one swipe per line, tab separated:
    word    the word before (or empty)    canvas width    canvas height    x,y x,y ... (0-1 of the canvas)

The bundled sample is app/src/test/resources/swipes.tsv.gz (the third form above, gzipped).
"""
import json, random, re, sys


def swipeable(word):
    return len(re.sub("[^a-z]", "", word.lower())) >= 2 and not any(c.isdigit() for c in word)


def line(r):
    tokens = r["sentence"].split()
    i = r["word_idx"]
    prev = ""
    # The word before, only when no punctuation parts them (as the keyboard sees it).
    if 0 < i < len(tokens):
        m = re.search(r"[\w'’]+$", tokens[i - 1])
        if m and (tokens[i - 1][-1].isalnum() or tokens[i - 1][-1] == "'"):
            prev = m.group()
    points = " ".join(f"{p['x']:.4f},{p['y']:.4f}" for p in r["data"])
    return "\t".join([r["word"], prev, f"{r['canvas_width']:.0f}", f"{r['canvas_height']:.0f}", points])


def main(source, target, sample=None):
    with open(source, encoding="utf-8") as f:
        rows = [r for r in map(json.loads, f) if swipeable(r["word"])]
    if sample:
        rows = random.Random(1).sample(rows, int(sample))
    with open(target, "w", encoding="utf-8", newline="\n") as out:
        for r in rows:
            out.write(line(r) + "\n")
    print(f"{len(rows)} swipes written to {target}")


if __name__ == "__main__":
    main(*sys.argv[1:])
