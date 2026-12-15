"""
Builds the two files TypingBenchmarkTest reads, from FUTO's swipe.futo.org data (MIT, Copyright (c) 2025 FUTO):

  typing-sentences.txt.gz   sentences to type (the data's English sentences, from Mozilla Common Voice, CC0)
  typing-offsets.tsv.gz     where real fingers land on a key: dx<TAB>dy, in key widths across and rows down from the
                            centre of the key meant, taken from the first touch of each real swipe

    python3 tools/keyboard/make_typing_data.py test.jsonl swipe-5/layouts/qwerty.json swipe-5/sentences/en.txt app/src/test/resources

All three input files are in https://huggingface.co/datasets/futo-org/swipe.futo.org . Fixed random seed: the same inputs
give the same files.
"""
import gzip, json, os, random, sys


def main(swipes, layout, sentences, out):
    keys = {k["letter"]: k for k in json.load(open(layout))["keys"]}
    offsets = []
    with open(swipes, encoding="utf-8") as f:
        for i, line in enumerate(f):
            if i % 12:
                continue
            r = json.loads(line)
            letters = [c for c in r["word"].lower() if c in keys]
            if not letters or not r["data"]:
                continue
            p, k = r["data"][0], keys[letters[0]]
            dx, dy = (p["x"] - k["cx"]) / (2 * k["rx"]), (p["y"] - k["cy"]) / (2 * k["ry"])
            if abs(dx) < 1.5 and abs(dy) < 1.5:  # a touch way off its key is a different mistake
                offsets.append(f"{dx:.3f}\t{dy:.3f}")
    with open(sentences, encoding="utf-8") as f:
        lines = [s.strip() for s in f if 5 <= len(s.split()) <= 25 and all(ord(c) < 128 for c in s)]
    chosen = random.Random(1).sample(lines, 700)
    for name, rows in (("typing-offsets.tsv.gz", offsets), ("typing-sentences.txt.gz", chosen)):
        with gzip.GzipFile(os.path.join(out, name), "wb", mtime=0) as g:
            g.write(("\n".join(rows) + "\n").encode("utf-8"))
    print(f"{len(offsets)} finger offsets, {len(chosen)} sentences written to {out}")


if __name__ == "__main__":
    main(*sys.argv[1:])
