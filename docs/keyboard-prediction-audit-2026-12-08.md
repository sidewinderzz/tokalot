# Keyboard prediction audit — 8 December 2026

## Scope and conclusion

This audit and patch are based on `50b8859cfa0c583a994bcf91ff9abd4d582dc7d9`, the head of PR #86 (`claude/project-thread-8zarnx`) and the published 1.78-beta.318 build at audit time. The earlier About screenshot showed 1.77-beta.315; the newer WhatsApp screenshot does not identify its build. This PR is stacked on #86 so it preserves Claude's newer changes without duplicating them against an older main branch.

Tokalot already has a real, local neural sentence model. The immediate problems are the unfinished-word decoder and the connection between asynchronous results, the suggestion bar, and Space. This patch fixes those concrete problems. It does not establish Gboard-level accuracy or instantaneous inference on a phone.

The user's example is reproducible with the shipped model and dictionary:

| Input | Before | After this patch |
|---|---|---|
| `this is the best thing that cuo` | `cuo / could / cooks`, no Space choice | `cuo / **could** / counts`; Space accepts `could` once bold |
| `what do you thi` | `think` is a valid completion | Still completes to `think` |
| `please let me know if you have any qu` | `questions` is a valid completion | Still completes to `questions` |

## Interaction contract

- Before the next word starts, show contextual next-word suggestions. They are tap choices, with no bold Space choice.
- As letters arrive, immediately filter prepared predictions and show the literal input. A provisional choice is never bold.
- Refine the current input in the background. Bold identifies the fully scored word that Space will accept.
- Space uses that displayed result for the current input. If no matching result has been displayed, retain the typed word; do not block to infer a new, unseen correction.
- Space with no current letters does not insert a predicted word. Existing spacing, double-space punctuation settings, and low-tap space repair remain in place.
- Old results cannot repopulate the bar after typing advances, composition resets, an editor changes, or the keyboard closes.

There is an intentional tradeoff: a Space arriving before the current search is displayed can leave a typo unchanged. This avoids accepting an unseen or obsolete prediction. Its frequency must be measured on-device, especially during rapid typing.

## Findings and implemented changes

### 1. Transposed unfinished prefixes were scored incorrectly

In [Autocorrect.kt](../app/src/main/java/com/tokalot/app/Autocorrect.kt), whole-word matching already understood swapped letters. Neural prefix matching only added position-by-position substitution costs. Thus `cuo` versus the start of `could` paid for two vowel errors, which could put the completion below its confidence threshold even though it appeared on the bar.

Prefix matching now considers adjacent transpositions with the existing whole-word cost (0.6). Confidence thresholds, real-word protection, and the model weights remain unchanged. This is a bounded prefix improvement, not a general insertion/deletion decoder rewrite.

### 2. Display and Space could use different results

[TokalotKeyboard.kt](../app/src/main/java/com/tokalot/app/TokalotKeyboard.kt) previously let `searched()` consume a worker result before the UI displayed it or synchronously run a new search. A suggestion-bar refresh also invalidated the old result even when the underlying input had not changed. Together these made Space behavior depend on callback timing.

[SuggestionUpdates.kt](../app/src/main/java/com/tokalot/app/SuggestionUpdates.kt) now tracks the exact input and the result actually displayed. Duplicate redraws reuse it. Space validates the current word and visible bold slot. The normal commit path no longer starts a fresh suggestion search. Unknown input committed before scoring is not automatically treated as a deliberately accepted new dictionary word.

### 3. The bar could go blank or leave stale bold choices visible

Previously the next-word path explicitly emptied the bar while inference ran; the typing path could leave the previous prefix's words and bold slot visible until its replacement arrived.

The new path keeps at most six editor-scoped prediction snapshots, each containing up to 12 words. It uses a matching snapshot immediately at a boundary and filters it immediately as typing starts. A fully scored replacement follows asynchronously. Only immutable word lists cross from the worker to the UI; mutable neural state remains protected.

After a scored known word or completion has been visible for a 60 ms pause, the worker may prepare the context after that word. New typing cancels pending preparation. This is speculative work with a bounded cache, not a promise that every boundary will already be warm. Cold contexts can still require a search.

### 4. Work and callbacks needed explicit lifetime management

The suggestion worker now has at most one running and one waiting job. A newer input replaces work that has not started. Generation checks happen before inference, after acquiring the engine lock, and before display. Closing or changing the editor, resetting composition, changing layout, and dictionary/preference updates invalidate affected state. Duplicate selection notifications do not continually cancel useful work.

### 5. Live autocorrect missed session-level word protection

Sentence rereading and phrase decoding honored words the user had kept during the session, but live autocorrect's `keep` callback only consulted the persistent learning log. The live callback now checks the same session set, so an intentional spelling is protected consistently within the field.

## What is actually running

[NextWordModel.kt](../app/src/main/java/com/tokalot/app/NextWordModel.kt) implements an approximately 4.7 MB int8 projected LSTM: 1,024 hidden units, 128-dimensional projection, and 23,775 lexical entries. [SentenceModel.kt](../app/src/main/java/com/tokalot/app/SentenceModel.kt) caches recurrent states and scores and accepts a rolling 24-word context, with carryover for long sentences. Context is extracted from up to 240 characters before the cursor. The model is English, runs locally, and is credited to OpenSwipe/Destin Moss in the bundled notice. No model retraining or network service is added here.

Claude's preceding patch already jointly ranked learned habits and neural next words, added context-aware short-prefix candidates, improved long-sentence reuse, and reduced sentence-review lock hold times. Those fixes are preserved.

Google's published [Neural Search Space in Gboard Decoder](https://aclanthology.org/2024.emnlp-industry.93/) describes incorporating neural context into candidate search together with touch decoding. That supports pursuing a jointly scored decoder, rather than merely displaying a language model's top words. It does not document every current Gboard UI rule or establish that bare Space should accept an untyped prediction. The interaction contract above is an explicit Tokalot choice.

## Validation and measured limits

The baseline passes 312 JVM tests; the patched sources pass 320, including the reported `cuo` example, deliberately kept spellings, duplicate redraws, late results, changed editor/context/settings, closing composition, provisional casing, and bounded pending work. All app Kotlin sources compile in the existing bench configuration. Local validation used Kotlin 1.9.24/JVM target 17, JUnit 4.13.2, android-all and the repository's bench stubs; the local Gradle dependency resolver could not reach its plugin repository. This is not an Android device or IME integration test. The repository's GitHub workflow separately runs Android unit tests and builds the APK for the PR commit.

Paired engine runs use the committed corpora, seed 7, one repetition, with synthetic touch noise sigma 0.30. These corpora were used in earlier tuning, so they are regression checks, **not held-out accuracy estimates**.

| Check | Baseline | Patched |
|---|---:|---:|
| Chat, 218 simulated typo words: corrected to target | 90.8% | 90.8% |
| Clean2, 265 simulated typo words: corrected to target | 88.7% | 88.7% |
| Chat, 686 clean words: changed from expected text | 4 | 4 |
| Clean2, 854 clean words: changed from expected text | 1 | 1 |
| Jargon list, 174 words: changed | 12 | 12 |
| Chat, next target in top 3 before typing | 40.7% | 40.7% |
| Clean2, next target in top 3 before typing | 39.7% | 39.7% |
| Chat, target on bar during noisy partial typing | 75.2% | 75.0% |

The clean-text changes in these two runs were weekday capitalization. The jargon failures include `apk → api`, `gcode → code`, `mig → mug`, `tig → tag`, and `cfm → cm`. The small partial-typing coverage drop is a tradeoff of adding transposed-prefix candidates; it is recorded rather than retuning on this same corpus. In the partial-typing bench, a wrong bold choice still appears on 15.36% of examined partial inputs; that is not a final committed-word error rate, but it shows that confidence calibration still needs work.

Desktop engine runs were in the single-digit milliseconds per completed word, with substantial run-to-run variation. They do not measure Android input-to-frame delay, queue/lock waits, battery, cold startup, or p95/p99 latency. There is no measured Tokalot-versus-Gboard comparison in this audit.

Reproduce engine checks with the existing bench:

```sh
cd tools/keyboard/bench
gradle test
cd ../../..
tools/keyboard/bench/bench.sh lm t 'this is the best thing that cuo'
tools/keyboard/bench/bench.sh lm sent data/chat.txt 0 7 1 sent data/chat.txt 0.3 7 1
tools/keyboard/bench/bench.sh lm sent data/clean2.txt 0 7 1 sent data/clean2.txt 0.3 7 1
tools/keyboard/bench/bench.sh lm next data/chat.txt next data/clean2.txt
tools/keyboard/bench/bench.sh lm live data/chat.txt 0.3 7 list data/jargon.txt
```

## Next improvements, in priority order

1. **Measure the actual IME on the test phone.** Instrument tap arrival, composing-text submission, first matching preview, scored display, Space commit, queue delay, and engine lock wait. Report p50/p95/p99, cold versus warm, and fast typing with sentence rereading enabled. Proposed targets: text feedback within one 60 Hz frame, warm suggestion p95 below 20 ms, cold suggestion p95 below 50 ms. These are targets, not measured results.
2. **Remove the remaining engine waits from input callbacks.** `letterFits`, space-repair paths, history updates, and other shared `LOCK` users can still wait behind inference. Give inference a worker-owned scratch state and publish immutable results; keep personalization updates short. Merely deleting synchronization would race the model's shared scratch arrays.
3. **Create a genuinely held-out evaluation set.** Include real conversational prefixes, contractions, deliberate abbreviations, names, HVAC/farm terms, cursor edits, repeated spaces, and realistic tap traces. Track false autocorrections, undo rate, next-word top-3 recall/MRR, keystrokes saved, and latency. Keep training, calibration, and evaluation separate. Compare Gboard using the same prompts and phone; do not infer superiority from synthetic desktop tests.
4. **Improve vocabulary and tokenization.** The fixed whole-word vocabulary leaves unfamiliar terms without a neural opinion. Apostrophe normalization merges `its/it's`, `were/we're`, etc.; later heuristics cannot recover distinctions the model never represents. Evaluate a compact subword/character-aware model and contraction-preserving training data before increasing model size.
5. **Unify candidate and confidence scoring.** From three typed letters onward, frequency and capped context lift still heavily influence the bar. Extend contextual search with bounded insertion/deletion paths, protect legitimate short words and technical terms, and calibrate the automatic acceptance threshold against the held-out set. Treat an attractive suggestion and a safe automatic replacement as different decisions.

## Phone acceptance pass before merging

- In WhatsApp, enter the reported sentence through `cuo`, wait for bold `could`, press Space, then Backspace: verify correction, following predictions, and undo.
- Repeat at speed with no pause before Space. Confirm no stale replacement; record how often the literal typo survives.
- After `please let me know if you have any `, check suggestions before typing; type `q`, then `qu` and watch the bar update.
- Press repeated spaces with no letters. Verify no predicted words are inserted; test with double-space punctuation both enabled and disabled.
- Tap/undo a word, type it again, and verify session protection. Test names and the jargon failures above.
- Test cursor movement, selection replacement, punctuation, capitalization/caps lock, rotation, keyboard hiding, switching apps, passwords, email/URL fields, and autocorrect disabled.
- Profile with sentence rereading and phrase decoding on. No phone performance or UI pass is claimed by the JVM tests.
