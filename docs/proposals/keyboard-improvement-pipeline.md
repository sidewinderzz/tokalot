# Proposal: a data-driven improvement pipeline for the Tokalot Keyboard

Status: proposal, for discussion. This PR changes no code. It is a feature request and a pipeline plan.

## Why

The keyboard's autocorrect and suggestions (`Autocorrect.kt`, `KeyboardWords.kt`, `TypingHistory.kt`,
`LearnLog.kt`, `TapCalibration.kt`, `SpokenWords.kt`) are a hand-tuned scoring formula, not a trained model:
word frequency from a bundled list (built from the Android Open Source Project's 2014 English dictionary, see
`tools/keyboard/make_wordlist.py`), minus 3.5 per edit of an edit-distance cost that knows about key positions, a penalty
for offering a name or abbreviation for a lower-case word, plus context (the dictionary's likeliest next words and the user's own
word pairs and triples), plus the user's own typing and dictation history. The constants (`SURE_ENOUGH = 6`, `CLOSE_ENOUGH = 1.0`,
`EDIT = 3.5`, and `KeyboardLearn`'s `TIMES = 3` uses on `DAYS = 2` days) were picked by hand and are checked by unit tests:
41 in `KeyboardTest.kt` plus about 40 more in `LearnTest`, `TapCalibrationTest`, `SpokenWordsTest`, `KeysTest` and `FitTest`.

That is a reasonable start, but it means three things are missing:

1. **No measurement.** Nothing records how often a correction was right. `LearnLog` keeps what it needs to act
   (undo counts per typed word, and typo-to-fix pairs with points) and `TapCalibration` keeps per-letter averages, but the
   events themselves are not kept: what was offered, the score, the context, the taps and the timing. So "autocorrect feels
   worse than Gboard" can't be turned into something a person or a coding agent can act on.
2. **No tuning loop.** Changing a constant means guessing, shipping, and waiting for someone to say whether it felt better.
3. **No path to a learned model.** A small neural model needs data from real typing on real keys, and none is collected.

## Goals and non-goals

Goals: make the hand-tuned algorithm improvable with evidence; let a coding agent (Claude) read a person's
real typing trouble as data, not as "this wasn't working for me"; collect the data that a later learned model
would need.

Non-goals: sending anything automatically, running analytics, crash reporting, or putting typed text in a public
GitHub issue. Nothing leaves the phone unless the user exports it themselves. This must fit the existing Privacy page.

## The human element comes first

The goal is a keyboard that works for how real people type, not one that scores well on scripted taps. People differ in
ways a script does not capture, and these differences are what the diary (below) exists to record:

- **Posture:** one thumb, two thumbs, index finger, phone held high or resting on a table, walking or in a vehicle. Each
  shifts where taps land and how big the errors are. (Inferred from general typing research; the diary measures it per person.)
- **Hurry and sloppiness:** the same person types differently when rushing, tired or distracted, so errors cluster in
  bursts rather than evenly.
- **Mid-word corrections:** people backspace, retype, pick a suggestion, or fix a word later, in patterns that say
  what they meant. A script that types the right letters once never produces these.
- **Swipe habits:** how much a person swipes versus taps, and which words they swipe. The keyboard already has swipe
  typing (`Glide.kt`), so this is measurable.
- **Personal vocabulary:** names, slang, abbreviations, other languages mixed in, which a general word list misses.
- **How errors cluster:** the same few keys, the same few word shapes, the same times of day. These clusters are what tuning should go after.

**The source of truth is the human diary. The black-box harness (a later section) is a regression benchmark, not a
substitute.** The harness is useful to check that a change does not break things and to compare against other keyboards
repeatably, but a score on scripted typing only matters to the extent that the scripts behave like real people.
A change should be judged first on real diaries (fewer undos, fewer retypes, fewer corrections the person had to fix) and
only then on the harness.

### What the diary must capture about the person

On top of the per-word events listed in the pipeline below, record context that explains the person, never their text:

| Field | Why | How |
|---|---|---|
| Typing speed and rhythm (time between taps, bursts) | Hurried versus careful typing | Timestamps, kept as intervals |
| Tap geometry (offset, and how it changes through a session) | Posture and fatigue effects | Per-letter offsets, already tracked for calibration |
| Swipe versus tap, and swipe outcomes | Swipe habits | Gesture type per word |
| Hand and posture | One thumb versus two changes the error pattern | Optional self-report ("one hand / two hands / other"), asked rarely, plus inferred from tap geometry. Inference is unverified. |
| Edit behaviour | What the person meant | Backspace runs, retypes, suggestion picks, later fixes of the same word |
| Vocabulary | Words the dictionary lacks | Counts of words the person keeps that the list marked unknown, in masked form unless they opt in |

Real typists to start with are Logan and their cousin, who have used both Gboard and Samsung Keyboard. Their own keyboards
can also supply a human baseline: what the person actually types and fixes there, if they are comfortable logging it.
That is a consent and privacy question for each person, not an assumption.

## Proposed pipeline

### 1. Typing diary (on device, opt-in, off by default)

A new Privacy switch, "Keyboard: keep a typing diary for tuning". One event per finished word:

| Field | Example |
|---|---|
| typed word (as keys were tapped) | `wrold` |
| what autocorrect did | corrected to `world` / left alone / suggested `world`, `would` |
| the score breakdown | frequency, edit cost, context, personal, spoken |
| what the user did next | accepted / undid / retyped as `X` / picked suggestion #n / ignored |
| context | previous word(s) as tokens, field type (text, email, password, URL), time |
| taps | per-letter touch offset (the data `TapCalibration` already reads) |

Rules: recorded only where the keyboard already allows learning (the existing `personal` rule in `TokalotKeyboard.kt`:
not a password field, not a field that asks for no personalized learning, and "learn from my typing" on), and also not in
email, URL or number fields; capped size and age; stored in the app's private files like `LearnLog` (the app already
disables Android backup); excluded from sync; a one-tap "Delete diary".

**A tension to decide, not hide.** Replaying a diary (step 3) and learning weights (step 6) need the real words and taps.
A "shape only" mode is still possible for people who want to share less, but it must drop the key identities too, since the
key sequence of a word *is* the word. In that mode only aggregate statistics survive (rates, tap offsets per letter, timing),
and replay is not possible. So the diary has two levels: **full** (replayable, stays on the phone, exported only by the person)
and **aggregate** (shareable, not replayable).

### 2. Export a digest, not a raw dump

An "Export for tuning" button builds a **digest** on the phone and shares it as a file the user chooses where to send,
for example into a private Claude conversation. The digest is what a model can use as context:

- summary counts: corrections made, undone, retyped, per-month trend;
- the top confusions: `typed -> intended` pairs with counts, ranked by cost to the user (for example: an undone
  correction or a retype counts more than a picked suggestion, which counts more than an accepted autocorrect);
- the worst false corrections (right word changed to wrong) and misses (typo left alone);
- per-letter tap offset table and the keys with the most near-misses;
- the current constants and keyboard version, so a suggestion refers to the real build;
- optionally a sample of raw events, only if the user ticks a box, with a preview before export.

The user can read the file before sending it. Nothing here goes to a public issue.

### 3. A replay harness in the repo

A small tool and unit-test style harness that feeds an exported diary through `Autocorrect` and reports, for a given set
of constants: corrections that would now be made or dropped, how many of the user's undos they would have avoided, and
how many real fixes they would lose. This turns a tuning idea ("raise `SURE_ENOUGH` to 7") into a number before it ships.
It runs in CI on a small synthetic fixture so it can't rot, and locally on a real diary.

Limits of replay: the label is what the person finally kept, which is only known where they accepted, undid, retyped or
picked. Where a changed constant would have made a *different* correction than the one the person saw, we don't know how they
would have reacted, so those cases are counted separately as "unknown", not as wins or losses.

### 4. Agent-readable context

Add `docs/keyboard/TUNING.md` (what each constant does, what moved it before, how to run the replay) and a short
`CLAUDE.md` section so a coding agent starts a tuning session knowing the formula, the knobs, the harness and the rules.
The prompt a user pastes next to their digest: "here is my digest and what I've noticed; what would you change?".

### 5. Ship through the beta channel

A tuning change goes out as a `[beta]` build, which the existing workflow already publishes. After a few days the user
exports a new digest and the harness compares the undo and retype rates before and after. Promote to a release only if
they improve.

### 6. Later: a learned model

Once diaries from several people exist (with each person's consent), there is a training set of real mobile typing:
taps, intended words, outcomes. Candidates, from cheapest to most work:

1. keep the formula and **learn its weights** (logistic regression on the score features), which is small and explainable;
2. a small learned **error model** for taps (touch position to letter probabilities) feeding the existing formula;
3. a small on-device **language model** for next-word and context scoring, replacing the bigram/trigram tables.

Each step is evaluated by the same replay harness, so a learned model has to beat the hand-tuned one on held-out data
before it replaces it. The formula stays as the fallback.

## Black-box parity harness: measuring against other keyboards

**Role of this section: a regression benchmark.** The harness checks that tuning changes do not break things and
compares against other keyboards repeatably. It does **not** replace the human diary above, which is the source of truth
for what people struggle with. The harness only measures what real people struggle with if it is built from their data
(see "Seeding the harness from human data" below).

The idea: run the Tokalot Keyboard and popular keyboards (mainly Gboard, and Samsung Keyboard) inside a controlled
Android environment, drive them with the same simulated typing, and record what each one does. The script knows the
text it meant to type, so every run is automatically labelled and gives a score per keyboard. This section records
two ways to host that environment. **Neither is recommended over the other here**: they trade fidelity for convenience,
and the choice depends on who has which hardware. "Verified" means I read the source during this research (Dec 2026);
"inferred" means it follows from how things work but was not checked.

### Option A: a real phone attached to a computer over adb

| | |
|---|---|
| How | Phone on USB (or wireless adb) to any PC. A script injects taps with `adb shell input`, switches keyboards with `ime set`, and reads the text field back. |
| Pros | Real keyboards exactly as users get them, including the Samsung Keyboard on a Samsung phone. Fast. No virtualization needed. The host only runs adb and a script. |
| Cons | Needs a physical phone per keyboard variant and someone to keep it plugged in. Hard to run in CI. Phone updates can change a reference keyboard mid-study. |
| Cost | A phone the testers already own, or a cheap used one. No cloud cost. |
| Verified | adb's `input` command exists and injects input ([Android docs](https://developer.android.com/tools/agents/android-cli/commands/input)). |
| Inferred | That injected taps reach whichever keyboard is active, that `ime set` switches it, and that a Samsung phone's own keyboard can be driven this way. These are from general adb knowledge and were not tested. |

### Option B: an emulator, locally or in the cloud

| | |
|---|---|
| How | Android emulator with a Google Play system image, hardware-accelerated by KVM, driven the same way over adb. Waydroid is a variant that runs Android in a container on Linux. |
| Pros | Scriptable, repeatable and runnable in CI. Easy to reset to a clean state for each run. No phone to babysit. |
| Cons | Samsung Keyboard probably is not available (inferred: no Samsung emulator image was found). Whether Gboard installs in Waydroid is unconfirmed. Waydroid was reported slow by the project owner. Android's docs say a VM-accelerated emulator cannot run inside another VM. Emulated touch and timing are not a real touchscreen. |
| Cost | Free on a local machine with virtualization. GitHub Actions supports hardware-accelerated Android emulation, including 2-vCPU Linux runners ([GitHub changelog](https://blog.github.com/changelog/2024-04-02-github-actions-hardware-accelerated-android-virtualization-now-available/)); its pricing for this was not on that page. |
| Verified | A third-party keyboard (tt9) runs inside Waydroid ([KDE forum](https://discuss.kde.org/t/android-keyboard-not-showing-up-in-waydroid/50660)). KVM requirements and the no-VM-in-a-VM limit ([Android docs](https://developer.android.com/studio/run/emulator-acceleration)). |
| Inferred | Gboard works on a Google Play emulator image. Cloud VMs differ in whether they expose KVM. |

### Hosted device clouds (a variant of both)

- **Firebase Test Lab** has physical devices at $5/hour and virtual at $1/hour, with small daily free quotas, but the
  page says it is **deprecated and shuts down on 30 Sep 2027** ([pricing](https://firebase.google.com/docs/test-lab/usage-quotas-pricing)).
  Not recommended to build on. Verified.
- **Samsung Remote Test Lab** offers real Galaxy devices with a free signup ([Samsung](https://developer.samsung.com/remote-test-lab)).
  The page does not say whether you can install your own APK, change the active keyboard or script input, so it is
  unproven for this purpose. AWS Device Farm and BrowserStack were not evaluated.

### What to capture (either option)

One JSON line per tap or word: the intended text and tap coordinates sent; the text field after each tap (read with
UI Automator or an accessibility service); what the keyboard did (kept, autocorrected, split); and the suggestion-bar
contents. Whether the suggestion bar can be read is **unverified**; a screenshot plus OCR is the fallback.

Realistic taps need a noise model. Start with per-key Gaussian offsets fitted to a real person's taps (the keyboard
already tracks tap offsets for calibration). Aalto's touchscreen-typing model simulates finger movement while
typing and says its code and data are open to use, with no licence stated, so check each source before use
([Aalto](https://userinterfaces.aalto.fi/touchscreen-typing)).

### Seeding the harness from human data

A scripted typist is only as realistic as its parameters, so fit them from diaries:

1. **Tap noise:** per-key offset and spread from each person's real taps, separately for each posture or session type
   where the diary can tell them apart. Not one global Gaussian.
2. **Speed and burstiness:** replay real inter-tap timings so hurried typing produces the clustered, uneven errors real
   people make.
3. **Error mix:** reuse the person's own typed-to-intended confusions as the script's slips, in the same proportions,
   instead of random letter swaps.
4. **Corrections and swipes:** include realistic backspace, retype and swipe sequences taken from the diary, so
   the harness exercises the undo and suggestion paths that matter most.
5. **Vocabulary:** draw the text to type from the person's own word list and phrases, not only generic sentences.
6. **Check realism:** after fitting, compare the harness's error rate and confusion table to the real diary. If they
   disagree materially, the harness is not trustworthy yet and its scores should not drive decisions.

Each person gets their own profile (Logan, cousin, and so on), so the harness can answer "does this change help someone
who types like Logan" rather than "does it help an average typist".

### From capture to tuning

1. Aggregate on the host into a **digest**: a typed-to-intended confusion table per keyboard, false corrections,
   missed typos, per-key accuracy, one headline score per keyboard.
2. Give an AI the digest, the current constants and version, and the worst ~50 cases. Raw logs stay in files.
3. Change one constant or dictionary entry, re-run the replay (see the pipeline above), keep it only if the score improves.
4. Ship as a `[beta]` and compare again with a real diary.

### Benchmark versus training

Observing other keyboards to score the Tokalot Keyboard against the known intended text is the use this section is for.
Using another keyboard's corrections as *labels* for training is a different thing and also a weaker method: it teaches
the model to copy that keyboard, mistakes included, instead of what the person meant. Train on what people meant
(their own diaries) and on open corpora. (Google's terms also have clauses on reverse engineering and on using its AI output to
build models, [Google Terms](https://policies.google.com/terms); noted for completeness.)

### What it cannot tell us

Simulated typists are only as realistic as the noise model, so scores can look better or worse than real life. A
clean-slate run misses personalization, which is a large part of why a keyboard feels good to one person. The
diary data above remains what decides what to tune.

## Collecting human typing: four routes compared

The diary is the source of truth, so the question is how to get real typing data. These are the routes considered so far.
**No route is chosen here.** They differ in what they can see, how fragile they are, and what risk they carry.
"Verified" = read in a source during this research; "inferred" = follows from how Android works but was not checked.

| Route | Captures | Can't capture | Fragility | Main risk |
|---|---|---|---|---|
| 1. Tokalot's own on-device diary | Everything the Tokalot Keyboard does: taps, scores, corrections, undos, swipes | Behaviour of other keyboards | Low: Tokalot owns the code | Typing data stored on the phone (opt-in, masked, never synced) |
| 2. An accessibility service | Text in fields as it changes, from any keyboard | Raw taps, the keyboard's suggestions or internal scores | Medium: depends on apps exposing text | Sees everything on screen, so privacy-heavy; store policies on accessibility use were not checked |
| 3. adb harness (scripted) | Whatever a script types, on any keyboard | Real human behaviour | Low | Not human data; see the harness section above |
| 4. A patched Gboard (Morphe) | Potentially taps and internal events inside Gboard | Anything the patch can't reach in obfuscated code | High: breaks across Gboard updates | Security and privacy, below |

### Route 4 in detail: a Morphe patch of Gboard

**What Morphe is (verified).** An Android app modification tool that says it is based on prior work from ReVanced. Its
GitHub org has a manager app, a patcher, a patches repo and a desktop tool, mostly under GPL-3.0
([Morphe on GitHub](https://github.com/morpheapp)). Patches find methods in an app's compiled code by matching
instruction sequences ("fingerprints") and then change that code
([migration guide](https://github.com/MorpheApp/morphe-patcher/issues/22)). The user patches an APK they supply and installs the result.
**Correction (found later):** an earlier draft said no Gboard patch exists. That was wrong. Morphe's patch index page for
Gboard (`morphe-patches.software/?app=com.google.android.inputmethod.latin`) displayed "0 apps, 0 bundles, 0 patches" when I fetched it,
which may mean the page loads its list with scripts my fetch did not run, or that it was empty; I could not tell which. A GitHub search,
however, finds several community repositories of Morphe patches for Gboard, including
[jasonwu1994/Gboard-patches](https://github.com/jasonwu1994/Gboard-patches),
[jkennethcarino/adobo](https://github.com/jkennethcarino/adobo) and [JZ6/Flexboard](https://github.com/JZ6/Flexboard)
(verified: I read their README pages). They are third-party and Morphe says it is not responsible for community bundles.

What those patches do (verified from the READMEs, not tested):
- Features and settings: clipboard changes, custom toolbar and top row, swipe-to-delete and swipe-to-undo-autocorrect, haptics, an incognito toggle
  that turns off typing history and personalization, hidden Gboard features unlocked, a flag editor, and a settings backup/restore.
- **None of the listed patches is described as logging typed text, taps or suggestions.** The only logging mentioned is a debug crash
  reporter in Flexboard (off by default) that saves keyboard crash errors. A "Simple Calculator" patch reads arithmetic typed in a field, and a "Swipe up to undo autocorrect"
  patch hooks the autocorrect revert. These show that patches can reach input and autocorrection code, but I did not look at their source.
- **Version fragility is visible:** Flexboard lists one supported build (`18.0.3.954559732`, arm64-v8a); another repo lists its patches as
  working with "Any" version; a third does not say.
- Patches exist for **"Bypass Gboard Signature"** (skips the failure branch of Gboard's startup signature self-check) and **"Install as Gboard Clone"**
  (renames the package so it installs beside the official Gboard). This confirms that a patched Gboard has to deal with signing and with
  coexisting with the Play version, as inferred below.

So a typing-capture patch would still have to be **written**, but existing patches show third parties already patching Gboard's input behaviour.

**Is it realistic?**
- *Patching a keyboard APK is possible in principle (verified by example).* A write-up of patching a SwiftKey APK describes decompiling,
  editing the compiled code, rebuilding, re-signing with the patcher's own key and installing with adb, and says obfuscated code
  could still be patched at the bytecode level, with native-library problems being the harder part
  ([guide](https://dev.to/brutalstrike2/swiftkey-apk-patching-guide-privacy-first-reverse-engineering-1fk3)). That page is
  about a different keyboard and an individual's account. It says nothing about Play updates.
- *Signing (partly verified).* A patched APK has a different signature than Google's, so Play will not update it in place and Android won't
  install it over the original (inferred). Existing Gboard patches include a signature-check bypass and a rename-to-install-alongside option
  (verified from their READMEs), which fits that picture.
- *Gboard may be a system app (inferred).* It is preinstalled on many phones, notably Pixels, where replacing it is harder than for a normal app.
  On a Samsung phone Gboard is usually a separate download, but Samsung Keyboard is the default and cannot be patched this way
  by anyone but Samsung.
- *Obfuscation (inferred).* Gboard's code is likely obfuscated, so patches would match fingerprints rather than readable names, and
  they would break whenever an update changes the code. Expect to repair the patch with most releases.
- *Sign-in and Google services (inferred).* Patched Google apps often need a replacement for Google Play Services (Morphe has a MicroG fork in its org
  list, which is verified, though its use for Gboard is inferred). A keyboard may not need it, but nothing here confirms that.

**What a patch might capture (inferred; no existing patch was found that does it):** the keys tapped and their positions, the composing text, the suggestion list,
and which suggestion or correction was accepted. **Likely out of reach:** the neural model's internal scores (those run in native code or
server-side), and anything Gboard sends to Google.

**Downsides**
- **Terms.** Modifying an app you run on your own phone is a common, established practice. Google's terms do contain a reverse-engineering clause
  ([Google Terms](https://policies.google.com/terms)); I note it for completeness and treat it as a minor point for personal use, not a blocker.
- **Privacy.** A patched keyboard that logs everything typed sees passwords, messages and one-time codes. It would need the same
  rules as the Tokalot diary: skip sensitive fields, mask by default, keep data on the phone.
- **Security.** Patched APKs come from unofficial tools and are re-signed. Install only a build made from source you can read.
- **Fragility.** Likely to need repair after most Gboard updates, and updates can't come through Play.
- **Scope.** Only the people who patch their own phone, collecting their own typing. It cannot be handed to other people or redistributed.

**What it adds that the others don't:** a view of what Gboard itself does with a real person's taps, which the diary
(Tokalot-only), accessibility (final text only) and adb harness (scripted) cannot give. If that insight isn't worth the
maintenance, routes 1 and 2 may be enough.

### Route 4 as a plan: a Gboard capture mod, used for a week

This is the expanded version of route 4, to be done by the people it is meant for (Logan, and optionally their cousin), on their own
phones. Nothing here has been built or tested. Items marked *inferred* need to be confirmed on a real Gboard build.

**Goal.** Use a modded Gboard as the daily keyboard for about a week, and end up with a log of how that person really types and
what Gboard did about it. That is the human baseline the Tokalot Keyboard is then tuned to match or beat, and the data the later
steps in this proposal need.

**1. Setup**
- A spare or daily Android phone, Morphe Manager, and one **pinned** Gboard APK version (the patches are version-specific; see the version notes above).
- Install the patched build **alongside** the Play Gboard, using the package-rename approach existing patches use, so the Play one is untouched.
  Turn off Play auto-update for the pinned copy so the patch doesn't silently break mid-week. *Inferred: the exact setting depends on how it is installed.*
- Patch source: a new patch repo started from Morphe's template (the org's repos are GPL-3.0, so a patch repo built from them would be GPL-3.0; verified licence list, my reading of the consequence).

**2. What the mod logs.** Local only, one record per word or gesture, as JSON lines in the app's private storage.

| Field | Detail |
|---|---|
| Tap | key, touch x/y, timestamp (keeps the real offset and rhythm) |
| Gesture | tap, swipe/glide, long-press, and swipe-to-delete or undo gestures |
| Composing text | the word as typed, and what Gboard showed as its suggestions |
| Decision | what Gboard did on space or punctuation: kept, autocorrected, split, or left; which suggestion was picked |
| Edits | backspace runs, undo of an autocorrection, retypes and later fixes of the same word |
| Context | field type (text, email, password, URL, number), app package, locale, a coarse session id |

Hook points are *inferred*: Gboard's input and autocorrect paths. Existing patches that react to autocorrect undo, to swipes and to typed text in the field show those places can be reached, but each patch fingerprint must be found in the pinned build's code, probably by decompiling it with the Morphe/ReVanced tooling.

**3. Privacy guard (built into the mod, not optional)**
- **Skip** password, email, URL and number fields and any field Android marks as sensitive; log nothing there.
- Mask by default: store the word's shape (length, key sequence, outcome) and keep the actual text only for words in a known list or after an opt-in switch.
- Auto-delete after a set number of days and a one-tap wipe. Data never leaves the phone except by the export below.

**4. Export.** A "Share digest" action in the mod, or a script that pulls the file over adb, produces the same digest format as the Tokalot diary so both feed one pipeline. Raw logs stay on the phone unless the person chooses to share a sample.

**5. The week**
- Days 1-2: normal use, to check the log is capturing and nothing leaks into sensitive fields.
- Days 3-7: normal use plus a short daily note from the person ("rushed on the bus", "typing one-handed", "annoyed by X"). Free text, tied to the day.
- End of week: export the digest, then use the Tokalot Keyboard with its own diary (route 1, which has to be built first) for a comparable period.

Comparing two different weeks mixes up the keyboard with whatever else changed (what you typed, how busy you were). Alternating
keyboards by day (A, B, A, B...) after the first week makes the comparison fairer. Also align the metrics before comparing: an
"undo" is a different gesture on each keyboard, so define each outcome (correction undone, word retyped, suggestion picked) the
same way in both logs.

**6. Analysis (what an AI does with it)**
- Build the person's profile: tap offsets per key and per posture, typing speed bands, error clusters, swipe share, edit behaviour, vocabulary.
- Find where Gboard's choices differ from what the person wanted, using undos and retypes as the signal.
- Feed the profile into the harness seeding steps above, and compare the Tokalot week against the Gboard week on undo rate, retype rate and accepted suggestions.

**7. Success looks like** a digest that lets us name the top few concrete things Gboard does better for this person (for example a particular
class of fix, or a suggestion pattern), and a tuning change to try in the Tokalot Keyboard for each.

**8. Risks to manage**
- **Version drift:** a pinned build avoids it; a new Gboard means redoing the patch fingerprints.
- **Typed-data privacy:** the mod sees everything typed, hence the guard above and keeping the phone's data local.
- **Skewed baseline:** knowing the keyboard is logging can change how someone types; the first day or two can be discarded.
- **Samsung Keyboard:** not covered by this route. It needs a different approach (the adb harness on a Samsung phone, or the accessibility route).
- **Maintenance:** a patch is a small code project that must be kept in step with Gboard. Estimate it as ongoing work, not one-off.

## Public data, and its limits

Public data helps with the language side but not with how this keyboard's users tap:

- GitHub Typo Corpus: a large multilingual set of misspellings and grammar fixes mined from commits
  (<https://arxiv.org/abs/1911.12893>). Good for what people misspell, but it is edited code and docs, not thumb typing.
- Context-aware typo-correction work that augments training data (<https://arxiv.org/abs/2005.01158>) shows synthetic
  typos can stand in where real ones are scarce.
- Large academic mobile-typing datasets and spelling-error corpora also exist (for example from HCI research groups).
  These need to be checked for licence and fitness before use. I have not verified them for this proposal.
- The bundled word list itself comes from the AOSP LatinIME English dictionary (2014 build, Apache 2.0), per
  `tools/keyboard/make_wordlist.py`. Its frequencies and next-word lists are over ten years old, which is relevant to
  slang, brand names and chat words; `en_US_chat.txt` and `en_US_extra.txt` add some of those.

None of it has this keyboard's key layout, touch noise or the user's own vocabulary, so real diaries are still what
makes a model good for these users. Public data is best used to pre-train, and diaries to fit.

## Suggested order of work

1. This doc agreed, and the privacy rules signed off.
2. Typing diary and digest export (Android only), behind the new switch. Decide the full versus aggregate levels.
3. Replay harness (first on real diaries, then the black-box benchmark seeded from them) and `TUNING.md`.
4. First tuning round with the author's own diary, shipped as a beta.
5. In parallel, if wanted: the Gboard capture mod (route 4) for a reference week, and choose a harness host.
6. Decide on a learned model once there is enough data.

## Open questions

- Who else would contribute diaries, and how is consent recorded?
- Where does an exported digest go (a private chat, a private repo, a form)? It should never be a public issue.
- Should the desktop apps get the same diary, or is this Android-only?
- How big does the dataset need to be before step 6 is worth starting?
- Will the cousin keep a diary too, and is each person comfortable with the posture self-report and a Gboard or Samsung baseline log?
- Route 4: who writes and maintains the Gboard patch, which Gboard build to pin, and does the cousin also run it for a week?
- Which host runs the parity harness: a real phone on someone's computer, a local emulator, or a CI emulator?
- Is a Samsung phone available for Samsung Keyboard runs?
