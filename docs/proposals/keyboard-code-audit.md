# Keyboard code audit: concrete improvements (Dec 2026)

Status: audit and suggestions, docs only. Companion to `keyboard-improvement-pipeline.md` (the data pipeline proposal).
That proposal is about collecting evidence; this one lists what the code does today and where it most likely loses
to keyboards like Gboard, so the evidence has specific things to test.

Each finding says what the code does (with the file), why it matters, a suggestion and a rough size (S, M or L).
**Verified** means read in this repository at commit `8a58c8b`. **Inferred** means the effect follows from the code but
was not measured; nothing here was run on a phone. The benchmark in finding 2 is how to turn the inferred ones into numbers.

## Summary, in suggested order

| # | Finding | Kind | Size |
|---|---|---|---|
| 1 | Tuning constants are scattered, many inline | Enabler | S |
| 2 | No corpus-scale accuracy benchmark | Enabler | S-M |
| 3 | No agent guide for the coding pipeline | Enabler | S |
| 4 | Typing history forgets new words and pairs first | Behaviour | S |
| 5 | Key calibration waits for the user to apply it | Behaviour | S |
| 6 | Context only knows 3 next words per word | Accuracy | M |
| 7 | The word list's frequencies are from 2014 | Accuracy | M |
| 8 | Real-word mistakes are almost never fixed | Accuracy | M-L |

Findings 1 to 3 change no behaviour and make everything after them measurable. 4 and 5 are small, contained behaviour
changes. 6 to 8 are where the biggest accuracy gains probably are, and should only be changed once finding 2 can score them.

## 1. Tuning constants are scattered, many inline (enabler, S)

**Verified.** `Autocorrect.kt` has about fifteen named constants (`EDIT`, `INS`, `DEL`, `TRANSPOSE`, `FAR`, `VOWEL`,
`SPLIT`, `SPLIT_SURE`, `SPLIT_ALONE`, `SPLIT_UNKNOWN`, `SURE_ENOUGH`, `CLOSE_ENOUGH`, `CLOSE_SCORE`, `NAME_EDGE`, the
`budget()` table...) and many more numbers written inline: in `choose()` a real word is replaced only when
`lead >= 4.5f` and `typedProb < 90` (or `< 140` with context support) and the candidate is within `0.65f` edits; the
slip test uses `0.6f`; completions cost `0.12f` per missing letter; `context()` uses `2.5f - 0.5f * i`, `1.5f * ln(...)`
caps of `4f`, `3.5f`, `3f`; `score()` caps personal history at `2.5f` and penalises names by `1.5f` or `3.5f`.
`KeyboardLearn` and `LearnLog` hold the learning thresholds.

**Why it matters.** A replay harness or a learned-weights step can only try different values if they live in one place.

**Suggestion.** Move them into one `AutocorrectTuning` data class with today's values as defaults, passed to
`Autocorrect` (the existing `sureEnough`/`closeEnough` vars already show the pattern). No behaviour change; the
existing tests should pass untouched.

## 2. No corpus-scale accuracy benchmark (enabler, S-M)

**Verified.** Autocorrect tests in `KeyboardTest.kt` are one assertion per case (`"teh"` to `"the"`, `"seperate"` to
`"separate"`...). The one aggregate test is swipe typing: 20 words with uniform noise, passing at 18 of 20
(`swipeFindsTheWord`). Nothing reports an accuracy rate for tapping.

**Why it matters.** A tuning change can make the cases in the tests pass and still make the keyboard worse overall.

**Suggestion.** A deterministic benchmark test, seeded random:
- take a few thousand common words and sentences, with their previous words for context;
- simulate taps with Gaussian noise around `Qwerty.centers`, plus occasional skipped, doubled and swapped letters;
- report the rate of typos fixed, of correct words wrongly changed (the worst kind of error), and of suggestions containing the
  intended word;
- keep a small baseline file in the repo and fail CI if a rate gets worse by more than a set margin; print the numbers in the job summary.

Later this is where real-diary noise profiles plug in (see the pipeline proposal). It is only a regression benchmark:
synthetic noise is not a real person.

## 3. No agent guide for the coding pipeline (enabler, S)

**Verified.** The repository has no `CLAUDE.md` or `AGENTS.md`, although most commits are written by Claude sessions.
The conventions they follow live in commit history and workflow comments: a release is a `versionName` bump on `main`
(`build.yml`), a beta is `[beta]` in a commit message, release notes come from `app/src/main/assets/CHANGELOG.md`, and
the privacy rules are spread across `Privacy.kt` and file comments.

**Suggestion.** A short `CLAUDE.md`: how to build and test, the release and beta rules above, the changelog format, the
privacy rules (never log typed text; respect the `personal` rule in `TokalotKeyboard.kt`), and a pointer to a keyboard
tuning guide. This is what lets a coding agent start a tuning task with the right context instead of rediscovering it.

## 4. Typing history forgets new words and pairs first (behaviour, S)

**Verified.** `TypingHistory.bump()` keeps each of its word, pair and triple tables under `MAX = 6000`; when one goes
over, it keeps the 3000 entries with the highest counts and drops the rest. Recency plays no part.

**Inferred effect.** Once a table is full, every trim removes the newest entries (they have count 1), so a word or pair
the person has just started using can vanish soon after it appears, while old pairs used a few times long ago stay.
The pair and triple tables fill fastest.

**Suggestion.** Trim on a mix of count and how recently it was used (`LearnLog` already trims by last-used day), or decay
counts over time. Measure with the benchmark plus a simulated long history.

## 5. Key calibration waits for the user to apply it (behaviour, S)

**Verified** (from `TapCalibration.kt`'s own description): after enough taps the keyboard *suggests* a calibration in
Settings › Keyboard, and it only takes effect once applied.

**Inferred effect.** Most people never open that screen, so they never get the benefit of the tap data being collected.

**Suggestion.** Apply small shifts automatically once there is enough data, capped and reversible, with the setting
kept as an off switch and a reset.

## 6. Context only knows 3 next words per word (accuracy, M)

**Verified.** The bundled list has next-word lists for 41,080 words, and every one has exactly 3 entries (counted from
`en_US.txt.gz`). `Autocorrect.context()` gives a bonus by rank in that list (2.5, 2.0, 1.5) and nothing otherwise. The
dictionary has no three-word context; only the person's own typing and dictation add pairs and triples.

**Inferred effect.** For a new user, almost every word that is not one of the top 3 after the previous word gets no
context help at all, so choosing between near misses relies mainly on raw frequency and edit cost. This is probably the
single biggest difference from Gboard, whose suggestions use a neural language model (not verified from Gboard itself).

**Suggestion.** Ship a larger pruned n-gram table (pairs and some triples, with probabilities rather than ranks) built
from an openly licensed modern text corpus, sized to stay a few MB. Score context from probabilities. Check the licence
of whatever corpus is used. Measure with the benchmark before and after.

## 7. The word list's frequencies are from 2014 (accuracy, M)

**Verified.** `tools/keyboard/make_wordlist.py` builds the list from the Android Open Source Project's English
dictionary, "the 2014 AOSP build, version 741". `en_US_chat.txt` and `en_US_extra.txt` add texting words.

**Inferred effect.** Words that became common since 2014 (apps, brands, slang) are rare or missing, so they are more
likely to be "corrected" away or not suggested until learned.

**Suggestion.** Re-weight frequencies from a recent openly licensed corpus and add missing common words, keeping the
AOSP list as the base. Pairs well with finding 6, as both come from the same corpus work.

## 8. Real-word mistakes are almost never fixed (accuracy, M-L)

**Verified.** In `choose()`, a typed word that is already a real word is only replaced when another word within 0.65 edits
scores 4.5 points better *and* the typed word is fairly rare (probability under 90 on the 0-255 scale, or under 140 when
the previous word supports the other one).

**Inferred effect.** Mistakes that produce another common word (for example `form`/`from`, `of`/`off`, `than`/`then`,
`your`/`you're`) are left alone, since both words are common. These are common thumb-typing errors, and they are
where context-aware keyboards stand out. Not measured.

**Suggestion.** First add these cases to the benchmark to measure the gap. Then try small confusion sets of common
real-word pairs, corrected only when context (finding 6) strongly prefers the other word, and offered as a suggestion
rather than replaced when the evidence is weaker. This is the riskiest change, since it can break correct words, so the
false-change rate from finding 2 must not go up.

## Not covered

Swipe typing beyond the test above, the desktop apps, voice dictation and its AI cleanup, and performance on slow phones
were not audited here.
