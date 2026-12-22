# Keyboard neural nets

## The judge (app/src/main/java/com/tokalot/app/Judge.kt)

A small network (27 inputs, 16 tanh, 1 output, about 5 KB of weights in `app/src/main/assets/keyboard/judge.txt`)
that sits beside autocorrect. Today's engine still proposes every change; the judge vetoes the ones it is fairly
sure are wrong (`Judge.VETO_BIAS`, log-odds below -3). Behind the test switch "Neural autocorrect check (test)".

Rebuild it (from tools/keyboard/bench):

    ./bench.sh lm gen 6000 3 /tmp/gen.txt                 # sentences written by the sentence model; never bench files
    BOPTS="-Ddecoder=1 -Dharvest=/tmp/h.csv" ./bench.sh retro real /tmp/gen.txt typical 31 1   # also hurried, careful
    python3 ../net/train_judge.py --out /tmp/judge.txt --hidden 16 /tmp/h.csv
    BOPTS="-Ddecoder=1 -Djudge=/tmp/judge.txt" ./bench.sh retro real data/holdout2.txt typical 11 2

`gen` puts a word typed on purpose (abbreviation letters, a texting short form or a rarer word) into about one
sentence in three, so the judge sees changes it should stop. Each proposal is labelled by what was meant: 1 the
change, 0 the typed word, 2 neither. Ship only if keep.txt (clean) is unchanged and the typing runs are no worse.

First judge (2026-12-18, 26,520 proposals): keep.txt 8 errors (same); holdout2 typical 6.04 -> 5.71% (seed 11),
5.38 -> 5.29% (seed 14); tune typical 3.83% (same), tune hurried 18.02 -> 17.15%; holdout2 careful 1.51% (same),
holdout2 hurried 16.05 -> 16.34%.

## scrub.py

Cuts a person's own dictations down to sentences of common words only (no names, numbers, links or topic words),
for a small share of the public model's training text. Run on their own computer; its output is never committed.

## The picker (app/src/main/java/com/tokalot/app/Picker.kt)

Scores autocorrect's shortlist at each space (the word as typed, the engine's pick, its best other readings; 16
numbers each, see Autocorrect.pickerItems) and puts in the best. The engine's guards run first: put-back and kept
words, texting short forms, sound-spellings, abbreviations, apostrophe/capital fixes are never handed to it, and a
correctly spelled word the engine left alone is only swapped at softmax share >= PICK_REAL (0.9). Same test switch.

    BOPTS="-Ddecoder=1 -Dpharvest=/tmp/p.csv" ./bench.sh retro real /tmp/gen.txt typical 41 1   # also hurried
    python3 ../net/train_picker.py --out /tmp/picker.txt --wrong-weight 3 /tmp/p*.csv
    BOPTS="-Ddecoder=1 -Dpicker=/tmp/picker.txt" ./bench.sh retro real data/holdout2.txt typical 11 2

First picker (2026-12-22, 58,202 shortlists from 6,000 generated sentences): over 8 bench runs 759 -> 709 word
errors. holdout2 typical 6.04 -> 4.96% (seed 11), 5.38 -> 5.34% (seed 14); holdout2 hurried 16.05 -> 14.64%;
holdout2 careful 1.51 -> 1.61%; tune typical 3.83 -> 3.96%, hurried 18.02 -> 17.06%, careful 2.35 -> 1.83%;
keep.txt clean 9 -> 11 ("Yeami" now read as "Team" at the space).
