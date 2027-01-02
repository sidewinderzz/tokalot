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
| `eos "<words>\|<words>"` | Nothing | The sentence model's log-probability that the sentence ends after each |
| `p <w1,w2>` | Nothing | Each word's forms in the word list and how common each is |
| `t "<sentence so far and letters>"` | One case | What space would do and the bar (one word with a capital: as at the start of a sentence) |
| `real <file> <careful\|typical\|hurried> <seed> <reps>` | Each sentence as thumbs really type it: every letter a tap with a finger offset from real touches, the space bar reaching over c v b n, and the slips people make (letters left out, doubled, swapped, an extra tap, a space missed or hit as a letter, common misspellings from `misspell.txt`, contractions without their apostrophe). Through everything the keyboard does: autocorrect, putting words back together, the tap decoder and the look back (`retro` with `-Ddecoder=1`) | Word errors in the finished text, sentences fully right, how often each kind of slip came out right, and how long the look back takes (median, 90th and 99th percentile, longest). `-Dshow=N` lists misses; `-Dreach=old` types as 1.86 and earlier did right after a space |

## Data

All of `data/` was written for this bench (nothing is copied from anyone's messages, and nothing comes from a
corpus), so it is under the repository's licence.

- `chat.txt`: 128 short chat messages. `clean2.txt`: sentences with easily confused words used correctly.
- `texting.txt`: texting short forms. `jargon.txt`: 174 technical words. `extra_abbr.txt`: more short forms.
- `twins.txt`: its/it's, were/we're, well/we'll sentences.
- `swipe_holdout.txt`: 89 everyday sentences written after the swipe constants were tuned and never used to tune them.
- `tune.txt`: about 150 everyday messages the `real` bench was tuned on. `holdout2.txt`: about 150 more, written at the
  same time and only ever used for a final number (never searched for misses).
- `keep.txt`: texting short forms (u, r, k, ur, idk, ppl...) in everyday messages. Run with
  `BOPTS="-Ddecoder=1 -Dshow=40" ./bench.sh retro real data/keep.txt clean 1 2`: `clean` types every word as meant
  with taps near the middle of its keys, so any word changed is the keyboard's doing. Every short form should come
  out as typed (in 1.89 "u" came out "I" in most of them). Add a line here whenever a word typed on purpose gets swapped.
  1.92 added abbreviations typed in lower case (ai, ttf, pdf, usb): in 1.91 the look back turned "ai" into "air" (4 of
  the 12 misses on this list); in 1.92 none of them change.
- `misspell.txt`: common misspellings (spelling mistakes, not slips). `twins2.txt`: ill/I'll, id/I'd, lets/let's,
  shed/she'd, hell/he'll, shell/she'll, wed/we'd, cant/can't and wont/won't sentences for `twins`.

Realistic typing (2026-12-15, `retro` with `-Ddecoder=1`), 1.85 against 1.87, words wrong in the finished text and
sentences fully right:

| Set | Typing | 1.85 | 1.87 |
|---|---|---|---|
| `tune.txt` (tuned on) | `typical 2 2` | 7.09%, 63.1% | 3.52%, 78.5% |
| | `hurried 3 1` | 22.63%, 30.2% | 17.67%, 38.9% |
| | `careful 4 1` | 3.83%, 81.9% | 2.26%, 89.3% |
| `holdout2.txt` (held out) | `typical 11 2` | 8.55%, 61.6% | 6.09%, 71.2% |
| | `hurried 12 1` | 20.02%, 26.7% | 15.68%, 37.7% |
| | `careful 13 1` | 3.12%, 84.2% | 1.51%, 91.1% |

The look back on `tune.txt typical 2 1`, one run at a time on this machine: 1.85 median 57 ms, 99th percentile 148 ms,
slowest 182 ms; 1.87 median 28 ms, 99th percentile 137 to 139 ms, slowest 260 to 300 ms (a long garbled word is cut
in many places). The longest it holds the lock in one step: 56 ms in 1.85, 16 to 26 ms in 1.87 (it varies from run
to run).

Swipe numbers (2026-12-08, `lm`, 2 reps): `swipe data/swipe_holdout.txt 0.25 0.2 1 2` 95.0% right, 98.8% on the bar,
96.7% after the second look; `0.4 0.25` (sloppy) 87.8%, 95.2%, 91.2%. The swipe engine before (FlorisBoard-style shape
matching and word frequency only): 82.7% and 58.6% right, 92.1% and 70.8% on the bar.

## Tuning and testing

The constants in the engine were tuned while looking at `chat.txt`, `clean2.txt` and `tune.txt`, so results on
those files flatter the engine. Treat a number from them as "did this change make things worse", not as an error
rate. `holdout2.txt` is the honest number for `real`; keep it that way by never reading its misses. `nexth` trains
its history on one file and tests on the other. Text typed by people on a phone is still the missing piece: the
`real` bench's slips are a model of how thumbs go wrong, not a recording of them.

When an app merge adds a drawable or view id the bench doesn't know ("Unresolved reference: ic_…"), add it to gen/com/tokalot/app/R.java.

Slang: `BOPTS="-Ddecoder=1 -Dshow=40" ./bench.sh retro real data/slang.txt clean 1 1`: slang, chat words, stretched
words and app names typed cleanly should all stay. `data/slang_holdout.txt` is its never-searched twin (report only,
no `-Dshow`). First numbers (2027-01-02): 2.03 changed 5.62% / 12.70% of them; the casual-English layer 0.73% / 2.65%.
`-Dnocasual` leaves out `en_US_casual.txt` (the generated slang list, tools/keyboard/make_casual.py).
