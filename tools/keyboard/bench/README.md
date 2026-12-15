# Keyboard bench

Runs the Android keyboard's word engine (the app's own Kotlin sources, not a copy) on a plain JVM, types
text into it and counts what comes out. No phone, no emulator. It measures the engine, not the phone:
speed figures are for the machine it runs on, and nothing here says how Tokalot compares with another keyboard.

Needs JDK 21 and Gradle. `gen/` holds a stub `R.java` (add an id when the app gains a drawable or string the
keyboard code names) and `stubs/` a few empty classes for libraries the keyboard doesn't use.

    tools/keyboard/bench/bench.sh retro <command> <args> [<command> <args> ...]
    cd tools/keyboard/bench && gradle test        # the app's unit tests

The first word picks the engine: `base` (word list only), `lm` (with the sentence model), `retro` (with the
model and the second look at earlier words). `BOPTS="-Ddecoder=1"` adds the tap decoder to `sent`/`msent`;
`-Dstrength=gentle|normal|bold` sets autocorrect strength; `-Dshow=N` lists misses. `-Dnet=1` turns on "Sharper swipe typing" for `swipe` and `realswipe`.

## Commands

| Command | What it types | What it reports |
|---|---|---|
| `sent <file> <sigma> <seed> <reps>` | Each sentence, every tap moved by gaussian noise (sigma in key widths; 0 = clean) | Typos fixed, changed to a wrong word, left; clean words broken; end result |
| `msent <file> <sigma> <low> <seed> <reps>` | The same with taps landing low: bottom-row letters hit space and space hits letters | Word error rate after everything has run |
| `live <file> <sigma> <seed>` | Each word of 4+ letters one letter at a time | How soon the word is on the bar, how soon space would finish it, how often the bold word is a different one |
| `next <file>` | Nothing: asks for the bar before each word | Next word on the bar (any of 3, and first) |
| `nexth <train> <test>` | The same, with a typing history learned from `<train>` | With and without the history |
| `expand <words> <sentences> <n>` | Words the list doesn't know, whole, at random places in real sentences | How often space turned one into a longer word |
| `twins <file>` | Sentences with its/it's, were/we're, well/we'll written right, then swapped | Right ones left alone, wrong ones put back |
| `swap <file>` | Each sound-alike swapped for its partner | Fixed, offered, missed, other words touched |
| `list <file>` | Each word alone | Words changed |
| `swipe <file> <sigma> <cut> <seed> <reps>` | Each word of 2+ letters swiped on a phone-sized keyboard: the path goes through every letter's key, each point moved by noise (sigma in key widths), the whole swipe shifted a little, corners cut (`cut`, 0 to 0.25) | Right first time, on the bar (top 3), and with `lm`/`retro` right after the second look once the next words are in. `-Dwhy=1` explains each miss |
| `lp "<words>" <w1,w2>` | Nothing | The sentence model's log-probability for each word after those words, and its top 8 |
| `t "<sentence so far and letters>"` | One case | What space would do and the bar |

## Data

All of `data/` was written for this bench (nothing is copied from anyone's messages, and nothing comes from a
corpus), so it is under the repository's licence.

- `chat.txt`: 128 short chat messages. `clean2.txt`: sentences with easily confused words used correctly.
- `texting.txt`: texting short forms. `jargon.txt`: 174 technical words. `extra_abbr.txt`: more short forms.
- `twins.txt`: its/it's, were/we're, well/we'll sentences.
- `swipe_holdout.txt`: 89 everyday sentences written after the swipe constants were tuned and never used to tune them.

Swipe numbers (2026-12-08, `lm`, 2 reps): `swipe data/swipe_holdout.txt 0.25 0.2 1 2` 95.0% right, 98.8% on the bar,
96.7% after the second look; `0.4 0.25` (sloppy) 87.8%, 95.2%, 91.2%. The swipe engine before (FlorisBoard-style shape
matching and word frequency only): 82.7% and 58.6% right, 92.1% and 70.8% on the bar.

## Tuning and testing are not yet separate

The constants in the engine were tuned while looking at `chat.txt` and `clean2.txt`, so results on those two
files flatter the engine. Treat a number from them as "did this change make things worse", not as an error
rate. `nexth` trains its history on one file and tests on the other. A held-out set, typed by people on a
phone, is the missing piece.
