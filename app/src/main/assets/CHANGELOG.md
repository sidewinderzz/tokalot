# Tokalot for Android: what's new

<!--
Shown in the app (the update banner's "What's new" and Settings › About › Changelog), and used as
the text of each GitHub release. Add a "## <versionName>" section, newest first, every time
versionName in app/build.gradle.kts goes up. Plain sentences, one "- " line per change.
-->

## 2.06 · 2027-01-02
- Keyboard: about 230 more slang and casual words it now knows ("chillax", "ginormous", "whaddya", "skedaddle"), from Wiktionary with how often people say them, refreshed every month. Words that look like a typo of a common word are left out, so typos still get fixed.

## 2.05 · 2027-01-02
- Keyboard: slang and chat words stay as you typed them instead of being "fixed": "outta", "coulda", "imma", "okie dokie", "tbh", "bruh" and about 200 more. Every common -ing word with the g dropped ("goin", "nothin", "somethin") stays too.
- Keyboard: a word stretched for emphasis stays ("yesss", "nooo", "heyyy"), and so does laughing ("hahah", "lolol"). An extra tap on a doubled letter ("boook") is still fixed.
- Keyboard: a word the list only hides from suggestions ("dang") is no longer swapped for another word when you type it.

## 2.04 · 2027-01-02
- Long dictations (30 seconds or more), dictations on a slow connection and retries are brought up to a normal speaking level before they go to the speech service, like short ones always were. Quiet speech in those was often missed since 2.01 switched to the quieter speech-recognition microphone input.

## 2.03 · 2027-01-02
- New way to use Tokalot: "Just transcribe what I share". For people who only want the text of voice messages, recordings and WhatsApp chats. It asks for nothing: no microphone, keyboard or accessibility switch, and Home never nags about unfinished setup.
- If the very first thing someone does with a new Tokalot is share a voice message to it, the welcome is skipped: Tokalot opens straight on that voice message turning into text, with a short card explaining how to share next time and where the other ways to use Tokalot are.
- With no key yet, a shared voice message shows the on-device model downloading (with a percentage, only needed once) instead of sitting on "Transcribing…".
- In "Just transcribe what I share", a Groq or OpenAI key is used for shares straight away. (Normally shares leave the service you dictate with alone, but with no dictation there's nothing to save it for.)
- Home's empty list and Settings › Setup say how to share: long-press a voice message in WhatsApp, tap Share, pick Tokalot.

## 2.02 · 2027-01-01
- Big WhatsApp chats and long recordings are safer. If the transcription service turns down 3 voice messages in a row, the chat stops with the reason instead of marking every message "unreadable" and calling it done. Try again picks up where it stopped.
- OpenAI imports keep working after OpenAI shuts down whisper-1 on 26 February 2027: Tokalot moves on to gpt-transcribe by itself (those notes have no per-word times, so tapping a word jumps close to it rather than exactly).
- Recordings over 25 MB (about half an hour of normal phone audio) used to fail in the cloud. They're now sent in 10-minute pieces, cut at a quiet moment.
- On this phone, long recordings are transcribed 10 minutes at a time, so an hour-long recording no longer runs out of memory.
- Cost estimates on the big-chat card use today's prices: Groq's turbo model costs $0.04 an hour (the card said $0.111, which is the bigger model's price).
- Before a WhatsApp chat or a recording with more than 10 minutes of audio is transcribed, a new pop-up lists every way to do it (your Groq key, your OpenAI key, or this phone) with what each would cost and how long it should take. It starts on the one you picked last time. Automatic now tries Groq first and OpenAI second.
- A paid way above $1 for one import asks once more before it starts. Change the limit in Settings › Imports, which also shows what imports cost this month. Each import shows what it cost too. These are estimates from the audio sent, not your bill.
- Time estimates for this phone learn from the jobs it has done, so they get closer after the first long one.
- A big import keeps going when you leave the app, with a progress notification you can pause from. When it's running on this phone, it waits while the battery is under 30% and not charging.
- New switches for the 2.01 features: "Offer it again after . or ," (keyboard clipboard after a stop), "Keep my words if the AI rewrites them" and "Speech mic input".

## 2.01 · 2027-01-01
- Dictation no longer uses up Groq's daily allowance as fast: long dictations stop being sent in pieces when few requests are left for the day, and a warning says so in plain words when a key is out.
- If the AI cleanup drops or rewords too many of the words you said, your own words are typed instead. Fillers, numbers and "scratch that" don't count.
- New switch in Settings › Speech & AI: "Use the on-device model". Off, a dictation the cloud can't do fails and its recording stays in History to try again, instead of using the less accurate phone model. Each downloaded model can now be deleted, the one in use too.
- Dictation records from Android's speech-recognition input, without the volume boosting and effects meant for calls (the plain mic where a phone won't open it).
- Keyboard: words you dictated are left as dictated; the keyboard no longer learns words it hasn't checked.
- Keyboard: something you copied comes back on the bar right after a full stop or comma, for 5 minutes after the copy.
- Keyboard: opens faster while Tokalot's keyboard is in use, because the floating mic no longer looks through the other app's screen.
- Keyboard: short forms (tf, alr) and held letters ("wayyyy") stay as typed, and the neural test switch no longer turns names into other words.
- A voice note whose key ran out of credit no longer gets stuck. OpenAI's newer "You have no credits remaining" reply was read as a short rate limit, so Tokalot waited instead of moving on; now it counts as out of credit and the recording is transcribed on this phone (the on-device model downloads first if needed).
- Failed voice notes and chats have an "On this phone" button, so you can always transcribe them with the on-device model yourself.
- Card errors are in plain words ("the OpenAI key is out of credit") instead of the raw HTTP reply.
- Automatic for voice notes and chats now leaves alone whichever service you dictate with, not just Groq: it uses another key if you have one, otherwise this phone. Pick your dictation service for them yourself if you want it used.
- Thanks to tester flyboy-byte for most of these.

## 2.00 · 2026-12-22
- Keyboard: words spelled the way they sound, texting style, stay as you typed them: "cud", "wud", "shud", "luv", "wat", "nite", "neva", "thanx" and about a hundred more. They were being swapped for a different word ("cud" became "did"), often a moment later. Where the word they stand for makes no sense ("on my wat") it's still fixed.
- Keyboard: a dot typed after a space for a file type or web address stays put: "save it as .tap" no longer turns into "as. Tap". The dot still moves onto the word before when a space or nothing follows it, as at the end of a sentence.
- Keyboard: < and > are on the second symbols page (tap =\<), next to %. Long-press ( or ) on the ?123 page for < > [ ] { } too. © and ® moved into a long press on ™.
- Keyboard: a new test switch, "Neural autocorrect (test)" in Settings › Keyboard, off by default. On, two small neural networks on the phone help autocorrect: one picks the word at each space from the ones that fit your taps and the sentence (in our typing tests about 7% fewer wrong words, and up to a fifth fewer on messages it never saw), the other stops changes it is fairly sure are wrong. Words you put back, texting short forms and words typed on purpose stay protected. Trained on simulated typing; nothing leaves the phone.
- Keyboard: letters of an abbreviation typed in lower case stay as you typed them: "ai" isn't turned into "air" and "ttf" isn't swapped for another word, either as you type or by the keyboard's second look a few words later. Only a slip the sentence plainly wants fixed ("the ai is cold") still becomes the word.
- Keyboard: a word you put back stays put back. Undoing a fix (backspace straight after it, Undo on the bar, or deleting the fix and typing your word again) now holds in that app for 3 hours. Before, many chat apps reset their text box now and then, and the keyboard forgot, so the same fix came back a few words later.

## 1.99 · 2026-12-22
- Float a note (beta): a small panel that floats over any app, so you can read a note or a shared voice message while you record your reply in WhatsApp. Pick from "Shared & imported" (voice messages and chats shared into Tokalot) or "My notes", then switch between the Full text, its Summary and its Points. Making a summary or the points saves them with the note.
- The panel never takes the keyboard or the touches beside it. It sizes itself to what it shows, drags by its top bar, resizes from its corner, shrinks to a small button with –, and A− / A+ change the text size. ▶ scrolls it by itself like a teleprompter (hold ▶ to change the speed; touching the text stops it).
- Open it from the keyboard (its menu, or add "Float a note" to the top bar), the floating mic's hold menu (the new Float choice), a "Float a note" Quick Settings tile, a long-press on the Tokalot icon, or Float on screen in a note's ⋮ menu. With the accessibility switch on it needs nothing else; without it, Android asks once for "Display over other apps".

## 1.98 · 2026-12-21
- Imports page (Settings › Imports, or the Imports button on a chat's card): every WhatsApp chat and recording you brought in, how many voice messages are done, and what's left.
- Pause and Resume a chat. A chat you stopped earlier has "Finish the rest", which transcribes only the voice messages it hadn't got to.
- "Transcribe with" for each import: Groq, OpenAI or This phone. Changing it while a chat runs takes effect at the next voice message. Waiting at Groq's limit? "Use this phone now" carries on with the on-device model straight away.
- Voice notes and chats never use Groq unless you pick it: by default they use OpenAI if you have a key, otherwise this phone, so a big chat can't use up the Groq allowance you dictate with.

## 1.97 · 2026-12-21
- WhatsApp chats and shared voice notes can be transcribed on the phone with the on-device model: free, private, no daily limit. A big chat's card has an "On this phone" button, and it downloads the model first if it isn't on the phone yet.
- Settings › Speech & AI › Voice notes and WhatsApp chats: pick the service for them. Pick OpenAI or On-device to keep your free Groq allowance for dictation; Groq is then never used for them.
- If a key is refused or out of credit, or there's no internet, the next key and then the on-device model take over, and the card says which key failed. An OpenAI account with no credit no longer looks like a limit to wait out.
- The buttons on the WhatsApp card wrap onto a second line instead of running off the screen.
- The screen no longer flashes each time a voice message comes back while you're scrolled down.

## 1.96 · 2026-12-19
- Big WhatsApp chats: the chat shows on Home right away, and its voice messages fill in as they're transcribed, with a card that shows how many are done.
- A chat with more than 2 hours of voice messages asks first. It says how much audio there is, about how long a free Groq key would take, and what a paid Groq plan or an OpenAI API key would cost for that chat. Pick "Use my free key", add a paid key, or leave the voice messages out.
- At Groq's limit, transcribing pauses and carries on by itself at the time Groq gives, even after Tokalot is restarted. Without internet it tries again each minute. Stop is always there.

## 1.95 · 2026-12-19
- WhatsApp chats: in a chat, tap ⋮ › More › Export chat and pick Tokalot. The chat becomes one note on Home, a line per message with a heading for each day, and every voice message is transcribed where it was sent. A long chat shows how many voice messages are done, and Try again picks up where it stopped. It syncs to your computers like any note.
- Messages copied from WhatsApp on a computer and shared to Tokalot are tidied into "Sam, 3:45 PM: hi" lines.

## 1.91 · 2026-12-17
- Keyboard: a new "Allow strong language" switch in Settings › Keyboard. On, typos of everyday swear words get fixed and those words can be swiped and show on the bar. Off (the default), they stay as you type them but are never suggested. Slurs are never suggested either way, a word you hid stays hidden, and a real word is never swapped for a swear word ("duck" stays "duck"). The switch follows you to your other phones through sync.
- Thanks to tester flyboy-byte for the strong language switch.

## 1.90 · 2026-12-16
- Keyboard: "u" for "you" stays "u". It was being changed to "I" (the key next to it) a moment after you typed the next word.
- Keyboard: other texting short forms stay as you typed them too: r, k, ur, ppl, abt, ik, ye, cya, idk, tbh, btw and more. The keyboard's second look at earlier words never swaps one of them for a regular word.

## 1.89 · 2026-12-15
- AI models now keep themselves current. Once a day Tokalot asks each service you have a key for which models it has, and uses the newest of the right kind: OpenAI's newest transcribe model (gpt-transcribe now) and newest Luna for cleanup, Claude's newest Haiku, Google's newest Flash-Lite. If a service ever says a model is gone, Tokalot checks right away and tries again with the new one, so dictation doesn't stop working when a model is retired.
- New built-in models: OpenAI speech is gpt-transcribe (gpt-4o-transcribe is being retired), OpenAI cleanup is GPT-6 Luna (GPT-4.1 nano was retired), Gemini cleanup is Gemini 3.5 Flash-Lite (the 3.1 preview was retired), Claude cleanup is Haiku 5.5.
- OpenAI Luna cleanup is quick: Tokalot asks it to skip its long thinking step, which it otherwise does before every answer.
- The model box in Settings shows the model in use as "Automatic: …". Leave it blank to keep getting the newest one, or type a model name to keep that one.
- Hold the floating mic button still for a moment and three choices fan out around it: Note, Reminder and List. Slide toward one, let go and talk, then tap the button to finish. Reminder sets up a reminder from what you say ("lock the shop at 7:30"), List makes a checklist. Let go without sliding to close it.
- Near the edge of the screen the choices fan out away from it, so they're always reachable.
- The first time the button shows after this update, the choices pulse around it once so you know they're there.
- Screen readers get the same three as actions on the button. Turn it off in Settings › Recording › Hold for Note, Reminder or List. Tap mode only, with voice notes on.

## 1.88 · 2026-12-15
- Keyboard: "Sharper swipe typing (beta)" in Settings › Keyboard. A small model on the phone, taught on real people's swipes, takes a second look at each swipe. On 300 real swipes it picks the right word first 88 times in 100 (85 without it) and has it on the bar 93 times in 100 (91 without). Each word may take a moment longer. Off unless you turn it on; nothing leaves the phone.
- Keyboard: the first swipe after the keyboard opens is quicker.
- Settings › Keyboard: the switches are grouped by what they're for, so they're easier to find.
- Thanks to tester flyboy-byte for sharper swipe typing, the quicker first swipe and the grouped settings.

## 1.87 · 2026-12-15
- Keyboard: autocorrect gets far fewer words wrong in everyday messages typed the way thumbs really go wrong (slips, letters left out, spaces and apostrophes missed). On the test messages it was tuned on, typical typing ends with 3.5 words in 100 wrong (7 before) and 78 messages in 100 fully right (63 before). On messages it was never tuned on: 6 words in 100 wrong (8.5 before), 71 messages in 100 fully right (62 before).
- Keyboard: a word typed without its apostrophe gets it back more often ("Im", "cant", "Ill", "Id", and "Lets" at the start of a sentence; "so lets go", but not "she lets me"), and a word typed with its apostrophe and a wrong letter keeps it ("she'a" is "she's").
- Keyboard: "ill", "id", "shed", "hell" and "shell" become "I'll", "I'd", "she'd", "he'll" and "she'll" where the rest of the sentence says so ("ill be there in ten minutes"), and stay as they are where it doesn't ("he felt ill").
- Keyboard: when you finish a sentence, its last word is checked too, and how sentences end counts ("let me check with my wide." becomes "wife").
- Keyboard: two words run together are split wherever the space was missed, not only where b, n, v, c or m took its place ("attje" is "at the", "ifthe" is "if the"), and a letter left by itself is read as the short word it was meant to be ("what are you up t this afternoon").
- Keyboard: "goin", "comin" and "lenth" become "going", "coming" and "length", and "cn" becomes "can".
- Keyboard: right after a space, a low tap on c, v, b or n always types the letter. It could be taken as a second space and make a full stop ("you. ould").
- Keyboard: the second look at earlier words is quicker and holds up your typing less.

## 1.86 · 2026-12-15
- Keyboard: one-handed mode. The keys move to the left or right side at a little over three quarters of the width, with buttons to swap sides or go back to full width. Turn it on from the keyboard menu, a top bar button you can add, or Settings. Off unless you turn it on.
- Keyboard: the bar suggests an emoji for about 400 words that have one ("pizza" offers 🍕 in the last spot). Tap it to swap the word for the emoji, or after a space to add it. Turn it off in Settings or the keyboard menu, or hold the emoji.
- Keyboard: swiping a word, tapping a full stop and then typing no longer puts a stray space inside the next word ("hello. t hen").
- Keyboard: GIFs keep only the small previews on the phone. The full GIF you send is downloaded fresh each time and not kept, as KLIPY's terms ask. When GIFs come with a key built into the app and it hits its limit, the GIF page now says so.
- Thanks to tester flyboy-byte for one-handed mode, emoji suggestions, the stray-space fix and the GIF key work.

## 1.85 · 2026-12-15
- Keyboard: GIFs and stickers. Turn them on in Settings › Keyboard › GIFs and stickers, and a GIF button on the emoji page (or on the top bar, if you add it) opens trending GIFs and stickers, with search on the letter keys and your recently sent ones. Picking one sends it straight into apps that take pictures, or copies it when an app doesn't. They come from KLIPY, an outside service: your searches go there with a random ID for this phone, never your name or what you type elsewhere. Off unless you turn it on.
- Keyboard: hiding the keyboard while you dictate (Back, or swiping it down to read the chat) no longer stops the recording. It keeps going, the words still go into the same text box, and the mic on the bar or Stop on the notification finishes it.
- Keyboard: holding down a key with lots of extra characters (the period) no longer crashes the keyboard on narrower phones. The popup now shrinks to fit.
- Thanks to tester flyboy-byte for the GIF page and the hidden-keyboard dictation.

## 1.84 · 2026-12-11
- Keyboard: a long word with two slips in it ("dofferemt") is now fixed when only one word comes anywhere near it, even when that word isn't a common one. On our test sentences, 77 typos in 100 get fixed (72 before), and no more good words get changed by mistake.
- Keyboard: b, n or v typed instead of the space ("needbmore") is now split into two words ("need more") as readily as a space you missed. Those keys sit right above the space bar.
- Keyboard: when you swipe, resting for a moment on a letter tells the keyboard that letter is in the word, so "pot", "pit" and "put" (the same straight line) come out as the one you paused on. A swipe without a pause works as before.
- Keyboard: with "Read the whole sentence" off, swipe also uses the everyday word pairs for the word before.
- Thanks to tester flyboy-byte, whose work all of these are.

## 1.83 · 2026-12-10
- Voice notes: Skip silence now evens out the pauses between words, not just the long silences. The word times from speech recognition are loose (a word often runs on into the pause after it), so Tokalot listens to each recording, finds where every word's voice really starts and stops, and cuts each pause down to a natural length, a little longer after commas and sentence ends.
- How much it trims depends on how clean the recording is: firm on a clear recording, gentle on a noisy one, and not at all when the voice can't be told from the background. Only parts with no sound at all are cut, so a laugh or a word the transcript missed always plays.
- Auto speed no longer counts a pause hidden inside a word as slow talking, so it speeds up the talking itself.
- Older voice notes get the same: each is listened to again on the phone the first time you open it (no new transcription).

## 1.82 · 2026-12-09
- Keyboard: swipe typing is checked against real people's swipes now, not just drawn ones, and gets the right word first more often (81 in 100 before, 85 now; the right word is among the three on the bar 91 times in 100). Each word's letters must be passed in order and the sharp turns of your finger must land on its letters, and a swipe that lifts short of or past the last letter still finds the word. Thanks to tester flyboy-byte, whose work this is.
- Keyboard: when the keyboard's memory of what you type fills up, it forgets old words you rarely used, not the ones you started using lately.
- Keyboard: with "Read the whole sentence" off, the bar's next-word guesses come from a table of everyday English word pairs, so "thank" offers "you" (right about 22 times in 100, was 15).

## 1.81 · 2026-12-08
- Keyboard: swipe typing reads the whole sentence, not just the shape. "To" and "too", or "the" and "there", draw the same line, so the words before now decide which one goes in. On our test sentences swipes come out right 95 times in 100 for a careful swipe (83 before) and 88 for a sloppy one (59 before).
- Keyboard: a swiped word is looked at again once you swipe or type the next word or two. If what followed shows it was another of the swipe's words ("the is a problem"), it is changed with a quick flash and Undo on the bar. A word you picked from the bar is left alone.
- Keyboard: a swipe that starts or ends a little off its first or last letter still finds the word, and each swipe is matched point by point, so slowing down at some letters and hurrying past others no longer throws it.

## 1.80 · 2026-12-08
- Keyboard: you can now donate typing data to help make autocorrect better. Turn on Settings › Keyboard › Donate typing data, type as usual or take a 3-minute typing round, then Review and export makes a .zip you share yourself by text, email or Drive. It keeps where your taps land and what came of each word. Names, numbers, emails and links are masked first, nothing from password boxes is kept, and the app never sends it anywhere. It's off unless you turn it on.

## 1.79 · 2026-12-08
- Keyboard: if the keyboard closes while you're dictating (scrolling the screen, the back button), the words now go into the same text box when they're ready. Before, they were copied to the clipboard and the rough draft stayed in the box, so you had to delete it and paste.
- Keyboard: when you move to another text box mid-dictation, the rough draft is taken out of the first box even in apps that keep underlined text, and the clean words are copied for you to paste.
- Keyboard: a number typed by mistake inside a word is read as the letter under it, or as one tap too many. "th3n" becomes "then" and "g0ing" becomes "going". A number at the start or end of a word ("web3", "4u"), or one the dictionary knows ("MP3"), is only offered on the bar, never changed.

## 1.78 · 2026-12-08
- New keyboard look: Material gradient. Like Sunset and Aurora, with a gradient background and coloured letters, but in one colour: your phone's theme colour (Material You), or the keyboard colour you pick. Find it in the Keyboard tab or the keyboard's own menu.
- Keyboard: the bar predicts the word you are in the middle of from the whole sentence, not just from the letters. After "this is the best thing that could ever happ" it offers "happen", where it used to offer "help". Letters count as where your finger landed, so a slip early in a word no longer hides it. Space puts the predicted word in when the sentence clearly expects it.
- Keyboard: the next-word bar weighs your own habits and the sentence together. Before, three word pairs you had typed could fill the whole bar whatever the sentence said.
- Keyboard: one or two letters in, the bar shows the words the sentence expects ("reset my pa" offers "password", "look forward to he" offers "hearing").
- Keyboard: "its" and "it's", "were" and "we're", "well" and "we'll" are put right from the words that follow.
- Keyboard: a key press no longer waits behind the background reading of the sentence, and long sentences (over 24 words) no longer slow each word down.

## 1.77 · 2026-12-08
- New layout: one tab per job. The tabs are Home, Notes, Keyboard and Words. Dictionary, Snippets and Style live together under Words, with chips at the top to switch between them.
- Notes and Keyboard show when you use them. The welcome and Settings › Setup › What you use pick the way you talk into other apps (floating mic, Tokalot Keyboard or just the app) and whether you use Notes. Nothing is switched off or deleted by it.
- Settings is the gear at the top right, one tap from every tab. Its pages are grouped under Dictation, Keyboard, Notes and App. The ☰ menu is gone: Word stats is the card on Home, and Send feedback is under Settings › About.
- New: Record, Note and Reminder at the top of Home. Each records right in the app, so it works before the floating mic or the keyboard is set up. Note and Reminder save to Notes.
- New: the Keyboard tab shows whether the keyboard is on, a box to try it, its main switches, and every look drawn as a real keyboard so you can see it before you pick it. The same pictures are in Settings › Keyboard.
- Notes are out of beta. New installs start with Notes on; if you had them off, turn them on in Settings › Setup.

## 1.76 · 2026-12-08
- New: anonymous problem reports. When Tokalot crashes, Android stops it, or a dictation fails at a step (not just a lost connection), a short report goes to the developer: what broke and where in the app, the app and Android version and the phone model, and the last few app steps before it. Never your words, audio, notes, dictionary or keys. It's on unless your privacy level is Most private; switch it off with Send problem reports under Settings › Privacy.
- New: Settings › Privacy › Sent reports shows every report sent from this phone, line by line.
- New: Send to developer on the mic button log (Settings › Setup), so a log reaches the developer without sharing it by hand.

## 1.75 · 2026-12-08
- Keyboard: space finishes a word you've started. When the sentence is plainly waiting for one word that begins with what you typed ("it was absol", "see you tomor"), that word is highlighted on the bar and space puts it in. Backspace right after gives you back what you typed. Needs Read the whole sentence; off at Gentle.
- Keyboard: Read my taps is much bolder with garbled words. A word that is no word at all ("heatcup", "wormong", "meavecnpw") is now worked out from its taps and the sentence ("heat up", "working", "leave now"), also when it is the last word before a full stop, comma or question mark. Real words and names are as safe as before.
- Fixed: a dictated list ("option one... option two...") could come out as one line with \n in it, like "options:\n1. Go to town". Each item now goes on its own line again.

## 1.74 · 2026-12-07
- New: smart autocorrect. A small language model on the phone now reads the whole sentence, so the keyboard picks the word that fits, not just the nearest one, and guesses the next word much better. Nothing you type leaves the phone for it. Switch it off with Read the whole sentence under Settings › Keyboard › Smart autocorrect.
- New: Fix earlier words. A word that turns out wrong once you type on ("I need to by a new phone") is changed to the one you meant, with a flash where the app shows one and Undo on the bar. Undo leaves that word alone for the rest of the text box, and a fix you undo twice is no longer made.
- New: when you pause, the sentence is read again. Words that look wrong get an underline in apps that draw them (tap the word for the suggestion), and the likeliest fix is offered on the bar, one tap away.
- New: Autocorrect strength, Gentle, Normal or Bold, with Adjust for each app: an app where you keep undoing corrections goes one step gentler by itself.
- New: Fit each app. Where the writing style for a kind of app is Formal (Settings › Style), texting short forms like "u" and "thx" are written out. Put one back twice in an app and it stays as typed there.
- New: the autocorrect diary (Settings › Keyboard › Smart autocorrect) lists the last 300 words the keyboard changed, with why, where and whether you put it back. Never again stops a fix for good. Hold the highlighted word on the bar to see why autocorrect wants it.
- New: Learn from my notes. Words and phrases in your voice notes count like the ones you dictate.
- New: Read the conversation (off unless your privacy level is Everything on). When the keyboard opens, it reads the words on screen around the text box, so a reply picks up the names and subject of the message above. Held in memory only: never saved, never sent, never in a password box. Needs Tokalot's accessibility service.
- New: Sync my typing habits. How often you type your most used words goes in your sync file, so another phone knows them too. Single words and counts only, never sentences.
- A low tap on c, v, b or n no longer breaks a word in two ("ha e" for "have", "ha I g" for "having"). The sentence now helps decide between the letter and the space bar, pieces split by a stray space are put back together when the next letters show it was one word, and a space typed right after such a stray space puts the letter back instead of typing a period.
- A short typo the keys can't explain ("mj" for "my") is fixed when the sentence is plainly waiting for a word one letter off.
- New: Read my taps, not just the letters. After every space the last few words are read again as one run of taps, the way swipe typing reads a stroke. A space that was meant as a letter ("a solutely", "ha I g"), a letter that was meant as the space, and a short word wrong at every key ("wanting to do with mj life") are worked out together with the sentence, and the text is changed with the usual flash and Undo. Every change has to be clearly better by itself, names and words you put back are never touched, and Gentle leaves it off. Switch: Settings › Keyboard › Smart autocorrect.
- A tap meant for c, v, b, n or m that lands on the space bar itself is put back too ("a solutely" becomes "absolutely", "I k" becomes "ink"): when the piece after a space is no word and one of those letters makes the two a common word, they are joined.
- Fix earlier words now also reads short words where every tap was one key off ("walking to hi to church" becomes "go to church"), and "a" typed for "and" ("turn around a go back").
- Holding backspace now speeds up the longer you hold it.
- New: slide up from backspace to clear the whole text box. Everything is picked first and the bar says so; let go to delete it, or slide back down to keep it. Deleted all · tap to undo brings it back.
- While backspace is held, the bar stays quiet instead of searching for suggestions at every letter. They come back when you let go.
- Key calibration now keeps a second map for one-handed typing. The keyboard tells one hand from two by the rhythm of your taps and switches between the maps by itself; Calibrate applies both.
- Every new switch that keeps or shares anything is also on Settings › Privacy, and follows the privacy level you already picked.
- Credits: the language model comes from OpenSwipe by Destin Moss (see Settings › About › Open-source licenses).

## 1.73 · 2026-12-07
- Typing "sounds" no longer comes out as "Sou D's". A tap that lands low on c, v, b or n counted as the space bar even in the middle of a word; now the letter wins when it carries the word on into a common one.
- Autocorrect never turns plain letters into a single letter with 's (like "ds" into "D's").
- New: Check new words with AI (Settings › Keyboard, and Settings › Privacy). Before a word you keep typing goes into your dictionary, your AI cleanup is asked whether it's a typo. A typo isn't saved, and the bar says so with a way to save it anyway. Only that one word is sent, never what you were writing, and a word you save yourself is never checked. It follows Learn from my typing and needs AI cleanup set up.
- Dictionary has a Check learned words button: your AI cleanup looks over the words Tokalot learned on its own and lists the ones that look like typos, for you to remove in one tap. Words you added by hand are never checked.
- The keyboard's menu (the four-squares button) starts with two big buttons: Tokalot settings and Open Tokalot.

## 1.72 · 2026-12-07
- Key calibration is on by default and watches in the background as you type. The keyboard's menu (the four-squares button) now shows how many taps it has seen, a Learn where I tap switch, and a way to the touch map and Calibrate.
- Tokalot Keyboard is laid out like Gboard: rows a little further apart than the keys, a taller number row, bigger letters, round ?123 and action keys, the top bar's buttons spread evenly, and the mic in a round button.
- New keyboard looks: Material (the new default: a soft wash of the keyboard colour, stronger on shift, backspace and ?123, as on Pixel phones) and three gradients, Sunset, Ocean and Aurora, with the colours running across the keyboard and its letters. Keys have no shadow, as on Gboard; the softly raised look is still there as Classic. Pick one in the keyboard's menu or Settings › Keyboard.
- The keyboard now takes its colour from your wallpaper on Android 12 and newer (Phone colours, the new default under Settings › Keyboard › Keyboard colour), the way Material You apps do.
- A one-time card on Home shows off the keyboard: its new looks and key calibration, with a way into Settings › Keyboard.

## 1.71 · 2026-12-07
- Switches in Settings draw in full again. On some newer phones the right half of each switch, knob included, was cut off.
## 1.70 · 2026-12-07
- Auto speed can be changed right from a voice note. Tap the speed button: under Auto there's now the pace it aims for (like "230 wpm"), and tapping it picks a new one while the note plays.
- A voice note's ⋮ menu has Auto speed on/off and, when it's on, the pace it aims for. Both are the same setting as Settings › Notes, so they apply to every note.

## 1.69 · 2026-12-07
- New switch: Settings › Recording › Caption above the floating mic. Turn it off and the floating mic shows no words while you talk; it still types the clean text when you stop. The keyboard and Record keep showing them.
- Settings › Recording › Show words as I talk now says where the words come from on your phone: its own speech engine (word by word) or the speech service at each pause.
- The live words use Tokalot's language setting (English unless Detect language is on), and the Mic button log now says why the phone's own engine wasn't used and how long the first words took.

## 1.68 · 2026-12-07
- Tokalot Keyboard can calibrate its keys to how you type. It watches where your finger lands on each letter in words you meant, and once it has seen enough the bar offers to calibrate. Each letter then reacts where you actually tap it.
- Settings › Keyboard › Key calibration shows a touch map (a dot where you tap each letter on average), with Calibrate, Undo and Start over, and a typing test to get started faster.
- Show the moved keys draws each letter where its touch spot moved to. Turn it off to keep the keys looking as always.
- Only the average spot for each letter is kept, on this phone only. Turn it off with Privacy › Keyboard: learn where I tap.

## 1.67 · 2026-12-07
- Tokalot Keyboard is a little shorter by default: each row of keys is about 7% lower, so more of the app shows above it. If you liked it taller, use the keyboard menu's Keyboard height + button.
- A new screenshot's button on the keyboard bar is now just a square cut from the picture, in the middle of the bar.
- New, rounder shift, caps lock, backspace and enter icons on Tokalot Keyboard.
- The mic on the keyboard's bar is bigger, to match the bar's other buttons.

## 1.66 · 2026-12-07
- Words now show up while you talk. On Android 13 and newer, the phone's own speech engine writes a rough draft as you speak, on the phone, with no signal needed. When you stop, the clean text replaces it.
- With Tokalot Keyboard the draft goes right into the text box, underlined. The floating mic shows it in a small caption above the button, and Record shows it on Home.
- On older phones, long dictations show what's come back from the speech service each time you pause.
- If a dictation can't finish (no signal, timed out, cancelled while it works), the rough draft isn't lost: the keyboard leaves it in the box, and the floating mic and Record copy it.
- Turn it off in Settings › Recording › Show words as I talk.

## 1.65 · 2026-12-06
- A new install shows a Record button on Home right away, so you can try a dictation before setup is done. The month's stats card appears after your first dictation instead of showing zeros.
- The welcome's privacy step keeps its switches folded under "Show the switches", and its Skip and Next buttons stay pinned at the bottom of the screen.
- Long switch descriptions show one line, with a small arrow that opens the rest.
- The ☰ button opens a short menu (Settings, Word stats, Sync & backup, Notes, Send feedback, About) instead of jumping straight to Settings.
- On Style, the terminal command switches moved into a folded Advanced section at the bottom.
- Settings › Speech & AI has a "Speed and bad signal" section with Quick mode (still beta), Transcribe while I talk and Prefer on-device in weak signal together.
- The "New: privacy levels" card is retired.

## 1.64 · 2026-12-06
- Backspace no longer brings a deleted letter back or swallows the space before a word. Outside a word it now deletes the letter directly, instead of sending a key press and reading the text back before the app had dealt with it.
- Backspacing to the end of a word underlines it where it stands instead of deleting and retyping it, so an @mention, a link or bold text is left as it was.
- Typing inside a word just puts the letters in. The bar no longer suggests words for the few new letters, and they aren't counted as a word of their own.
- Backspace right after an autocorrect still puts back what you typed, and the fixed word now waits at the left of the bar: one tap brings it back.
- An undo never teaches the keyboard a word any more, and neither does holding backspace to rewrite a sentence. Undo the same fix twice and the keyboard stops making that fix; nothing is added to your dictionary.
- New words are learned more slowly: after 3 uses on at least 2 different days, and only if the word was still there when you finished the next word or sent the message. A word you delete or go back into doesn't count, and a half-counted word is dropped after 30 days.
- A typo that autocorrect wasn't sure about is no longer counted as a word you meant. Anything one slip away from a real word, and any word shorter than 4 letters, is only learned when you save it yourself.
- Tapping your own word on the bar keeps it this time. To keep it for good, tap Save, which shows on the bar for a few seconds.
- A new word first typed at the start of a sentence is learned without the capital the keyboard added.
- "Learned · undo" stays on the bar for a few seconds while you keep typing, and Dictionary lists what the keyboard learned in the last two weeks at the top, with a tap to remove each.
- Words the keyboard learned from typing no longer push the words you added yourself out of the hint given to speech recognition: yours go first.
- New: the keyboard learns from your own fixes. Go back and change a typo into a real word twice, or pick the same suggestion for it three times, and it makes that fix for you from then on. Kept on this phone only.

## 1.63 · 2026-11-21
- Tapping the speed button under a voice note opens the speed wheel and leaves it open, instead of a row of buttons underneath. Drag anywhere on it, or tap a speed to pick it. Auto and 1× sit on top of the wheel, and a tap anywhere else closes it.
- Dragging sideways changes speed too: right is faster, left is slower. That helps when the button is near the bottom of the screen and there's no room to drag down.
- The pace Auto speed aims for is in Settings › Notes.

## 1.62 · 2026-11-10
- The welcome on a new install starts by asking how you want to use Tokalot: a floating mic button over your own keyboard, Tokalot Keyboard, or just the app. Only the floating button needs Android's accessibility switch, and setup now asks only for what your pick needs.
- Change it any time in Settings › Setup › How you use Tokalot. Picking one doesn't switch anything off, so you can still use more than one; it just changes what setup and Home's Finish setup ask for.
- Just the app: a Record button at the top of Home. Talk, tap Stop, and the text is copied and saved on Home with your other dictations. Sharing a voice message or audio file to Tokalot works as before.
- Share in a dictation's ⋮ menu on Home, to send the text to another app.

## 1.61 · 2026-11-10
- Fewer letters typed by mistake when you aim for the space bar. While you're typing a word, the space bar's touch area now reaches a little way up into the bottom of c, v, b and n, since a thumb going for space tends to land a bit high. Right after a space it barely reaches, so starting the next word on those letters works as before.
- The space bar row is a little taller, and a tap in the thin strip under it now types a space instead of nothing.
- The clipboard button stays on the bar while word suggestions are showing, next to the menu button, so you no longer have to finish or clear a word to reach it. Take Clipboard off the toolbar (the keyboard's grid menu) and it goes from both.

## 1.60 · 2026-11-10
- New, in beta: the keyboard learns from your dictations. The names and terms you say count as words, a typo near one is fixed to it, the bar offers what you usually say next ("on my" then "way") and how you usually start a sentence, and something you dictated in the last few hours ranks higher while you type the follow-up. It's worked out on the phone from your dictation history each time the keyboard opens; nothing new is saved or sent, and deleting a dictation takes its words back out. Saying a word a lot never makes autocorrect swap a real word for it. Settings › Keyboard › Learn from my dictations, also on the Privacy page; it starts out matching "Learn from my typing".
- Real words are no longer swapped for commoner ones: "mow", "cam", "bot", "hum" and about 30 more stay as typed.
- New words and jargon are left alone unless a likely slip onto a common word explains them: "numpy", "yaml", "postgres" and "airtag" stay, and a lowercase word never becomes an abbreviation ("jk" is no longer "HK").
- About 90 everyday texting words are in (jk, tmrw, gtg, ofc, ngl, tryna, bruh, sus and more). Rude ones are accepted as typed but never suggested.
- Words are ranked by how often people say them in conversation, not in formal writing, so "Kust" at the start of a sentence becomes "Just", not "Must". The ranks come from film and TV subtitle counts (FrequencyWords, CC BY-SA 4.0, credited in Open-source licenses); that one word file carries that licence.
- The capital the keyboard adds at the start of a sentence no longer makes a typo look like a name: "Mich" becomes "Much", "Nad" becomes "And", and "Friend's" keeps its apostrophe.
- A letter from across the keyboard counts as less likely than the key next door: "Qhat" becomes "What", "lovk" becomes "lock".
- Two words typed without the space are split when they go together, including with "I": "ican", "idont", "andi", "infact", "thankyou", "doyou". A slip onto the next key stays one word ("doon" is "soon").
- A hyphen or apostrophe you typed stays: "re-enter", "set-up", "time's", "minute's".
- The keyboard looks two words back, in what you've typed and what you've said, and knows more of what commonly follows a word: "on my wat" becomes "on my way".
- Undoing a correction with backspace no longer puts the word in your dictionary on the spot, since a backspace can be a slip. It's learned the second time, or when you tap it on the bar. Learned words rank as ordinary words, an undone correction leaves your typing history, and "tap to undo" on the Learned notice removes the word everywhere at once.
- Tap back on a word that was corrected and the bar offers what you typed first. One tap puts it back.
- Hold a word on the bar, then tap the notice, to stop it being suggested. Your own words leave the dictionary; any other word stays a word when you type it but is never offered again. Settings › Keyboard lists them, with a button to bring them back.
- Put the cursor at the end of a word and add letters, and the whole word is checked as one ("walk" + "ing" is "walking"). A word you only touched is left exactly as it was.
- After a swiped word, a comma or full stop no longer glues the next word on: "good, thanks", "done. See".
- A space you typed after a word moves behind a full stop, comma, ! or ?: "ok ." becomes "ok. ".
- With caps lock on, words of four letters or more are fixed and stay in capitals ("THANKD" becomes "THANKS"). Short ones are left alone.
- Suggestions are worked out in the background, so each letter shows the moment you tap it, however long the word search takes.
- "sus" was missing from the word list because of a broken line in the file. Example words in the app's tests and notes are no longer farm-specific.

## 1.59 · 2026-11-09
- The keyboard's Send, Search, Go and Done keys send the word as you typed it, so a fix can no longer slip into a message you couldn't check first. A new line still fixes the word like a space does.
- Autocorrect guesses less: a word the keyboard doesn't know stays as you typed it unless a correction is close and clearly likely. App names, tech words and new slang ("venmo", "kotlin", "rizz") no longer turn into other words, and a close everyday word now beats a rare name ("chaim" becomes "chain", not "Chaim").
- About 170 everyday words the old list lacked are in: apps, tech words and slang (login, dropdown, wifi, airpods, selfie, tiktok, venmo, lowkey and more).
- Two words run together are only split when they're a very common pair ("ofthe", "haveto"), not a compound or a name ("squarespace", "redis").
- A word is learned the moment you undo its correction or tap it on the bar, instead of after the second time.

## 1.58 · 2026-11-05
- Autocorrect, word suggestions and swipe typing work now. The keyboard couldn't find its own word list in the installed app, so since the keyboard first shipped it has been running with no words at all: nothing was fixed, nothing was suggested, and swipe couldn't find words. If the list ever fails to load again, the keyboard says so instead of going quiet.
- Trade-specific words that had been added to the word list (hay equipment, machinery brands) are gone. Tokalot's keyboard is for everyone; your own words still go in your dictionary.
- Screenshots are on the keyboard's clipboard page now, as on Gboard: the last hour's, newest first, each shown whole. Tap one to paste it.
- If Android stopped letting Tokalot see your photos, the clipboard page says so, with an Allow button, instead of screenshots just not showing up.
- On Android 14 and newer, "Select photos" only lets Tokalot see the pictures you picked that time, never a new screenshot. Settings › Keyboard now says when that's the case, and the button takes you to Allow all.

## 1.57 · 2026-11-05
- Quiet microphones are heard properly. When a microphone records speech much softer than normal, Tokalot raises it to a normal level before it's transcribed, so soft words and soft endings are no longer missed. Your saved recordings stay as they were.

## 1.56 · 2026-11-05
- The speed wheel grows upward from the speed button, with the speed you're on right under your thumb and faster speeds above it, so it's no longer cut off at the bottom of the screen.
- The note's top Copy button is now called Copy text, so it's clear it copies the whole note. The Timeline has its own copy button now, like the Summary.
- A short What's new shows once after this update, with a slide for each new feature. It's also in Settings › About.

## 1.55 · 2026-11-05
- Voice notes have a speed wheel. Press the speed button under a note and drag up or down: it stretches into a wheel, from 0.5× to 4× in steps of 0.1, and shrinks back when you let go. A quick flick goes further. Tap the button for Auto speed and 1×.
- Auto speed (on the same wheel) speeds a voice note up where the person talks slowly or draws words out, and eases off where they talk fast. Pick the pace it aims for, from 180 to 350 words a minute. It never plays slower than 1×.
- Settings has a search box. Type what you're after in everyday words ("dark", "offline", "speed", "um") and tap a result to jump straight to it.
- A new Notes page in Settings holds the voice notes beta and the defaults every note starts with: Skip silence, Skip ums, speed, Auto speed and summary length. A note's ⋮ menu can still change Skip silence and Skip ums for just that note.
- API keys now sit on the Speech & AI page, and Recordings & usage is called Storage & stats.
- A Copy button next to Summary and Timeline copies a note's whole text in one tap.
- Read aloud (beta): share a web link, PDF, Word file or text to "Listen in Tokalot" and it becomes a note you can listen to, in the same player with the speed wheel, tap a word and the Timeline. Menus, ads and related stories are left out of web pages; the article itself is never reworded. It picks up where you left off.
- Read aloud uses Gemini's free voice when you have a Gemini key (pick the voice in Settings › Notes), and the phone's own voice otherwise. A new Privacy switch, Cloud voice for read aloud, keeps it on the phone. Scanned PDFs with no text in them can't be read yet.

## 1.54 · 2026-11-03
- Autocorrect now works in far more apps. Many chat apps and web pages mark their text box "no suggestions", and the keyboard was quietly turning autocorrect off there. It now fixes words everywhere except web and email addresses (and passwords), like Gboard.
- Two words run together are split: "ofthe" becomes "of the", and "thebdog" becomes "the dog" when your thumb hits B, N, V, C or M instead of the space bar. "alot" becomes "a lot".
- A name or abbreviation no longer wins over an ordinary word: "mich" becomes "much", not "Mich", and "nad" becomes "and", not "NAD". A name is still fixed when nothing ordinary is close ("kubota" to "Kubota").
- Common misspellings are fixed ("definatly", "seperate", "nozzel", "augar", "sprayr"), and one vowel typed for another counts as a small slip.
- Texting words are left alone: ur, prolly, omw, tonite, yea, ya, idk and more. Farm and shop words like auger, nozzle, sprayer, header, heifer and welder rank higher.
- A typo autocorrect would have fixed is no longer remembered as one of your words. Before, a typo left alone twice (in an address box, say) stopped being corrected and could get learned into your dictionary.

## 1.53 · 2026-11-03
- The keyboard's keys look softly raised instead of flat: a light top edge, a gentle shade down each key and a soft shadow under it, and a key sinks flat while you press it. Classic and Tinted have it. Prefer the old look? Pick Flat in the keyboard's menu or Settings › Keyboard.
- New screenshots show up on the bar more dependably. Tokalot now recognises screenshots wherever the phone saves them (Pictures, DCIM, a Screenshots album, files named Screenshot), looks again a moment later for phones that save the file late, and keeps offering it for 5 minutes instead of 2.
- The screenshot's button on the bar is always the same size: a tiny copy of the picture, whole and in its own shape, with "Screenshot" beside it ("Image" for a picture you copied).
- In an app that doesn't take pictures from keyboards, tapping the screenshot copies it instead, so you can press and hold the text box and Paste.
- Sign-in codes: a code in an email is offered too, when the email's notification shows it (Gmail, Outlook and other mail apps show the start of the email). Older messages in a conversation, and account or order numbers, are no longer mistaken for a new code.

## 1.52 · 2026-11-03
- Voice messages and text you share to Tokalot now land on Home with your dictations instead of on the Notes page, since you often share them just to read or listen. Tap one to open it big, with the player, Summary and Timeline as before.
- Move to Notes (on Home, or in the ⋮ menu of an opened one) files a shared message in Notes when you want to keep it. Move to Home sends it back.
- Any dictation on Home can be saved to Notes from its ⋮ menu. The dictation stays on Home too.
- Notes is now a tidy list of names: each note shows its title (or its first line) with the time, and one small line for voice length, reminders and tags. With AI cleanup on, untitled notes get a title in the background.
- Where each shared message lives (Home or Notes) syncs to your computers.

## 1.51 · 2026-11-03
- Reminders and checklists on voice notes (beta). With the mic button, start with "Remind me at 7:30 to lock the shop" or "Make a list for the trip: chargers, cooler, dog food, at 6 load the dogs". Lines with a time ring then; the rest just wait to be ticked. "Remind me" only counts when you say a time, so a text that starts "Remind me what time…" still goes to your friend, and the bubble lets you type it there instead.
- With the Voice note tile there's nothing to remember: just talk. When AI cleanup is on, the AI also spots a reminder or a list in what you said and sets it up.
- On a note: a bell pill for its reminder, tick boxes for its list, and a time on any line (tap the little bell). Add a reminder or a checklist to any note from its ⋮ menu. Reminders can ring as a notification or like an alarm clock, with Done and Snooze buttons.
- Reminders use the same kind of alarm as the clock app, so they ring on time even when the phone is asleep, and they're set again after a restart, an update or a time zone change. If something on the phone would stop them (notifications off, battery saver), the note says so with a button to fix it.
- New on the Privacy page: Reminder text on the lock screen. Off (and on Most private), reminders still ring but show their text only once the phone is unlocked.
- Reminders and checklists sync to your computers, which keep them for your other phones; the computers don't show them yet.

## 1.50 · 2026-10-29
- Long dictations no longer lose their last few seconds when you finish softly. The end used to be dropped if it was quieter than the rest, even though the mic had picked it up.

## 1.49 · 2026-10-26
- The floating mic button shows more dependably when the keyboard opens. It no longer waits on the app to say which text box has the keyboard: if the keyboard is up and nothing has named a box after a moment, the button shows anyway (never on a password box, never in Tokalot itself). On Android 13 and newer it also uses Android's own "a text box started taking input" signal, the one the keyboard gets.
- A stray error while the button works out whether to show can no longer stop the mic button's service; it's noted and the button looks again.
- Every quarter of an hour or so, Tokalot checks that Android is still running the mic button's service, not only after an update. If the phone has stopped it, Tokalot switches it back on itself (with Stay on after updates set up) or shows a notification, at most twice a day.
- New in Settings › Setup: Battery saver off for Tokalot, with an Allow button that asks Android to leave Tokalot's background service alone. Phones from some makers (Samsung, OnePlus and others) stop background services that stock Android leaves running.
- New in Settings › Setup: Mic button log. It shows whether the service is running and since when, and a short log of why the button showed or stayed hidden, with View and Share buttons. App names and yes/no answers only, never anything typed, and it stays on the phone unless you share it.

## 1.48 · 2026-10-23
- Tag your voice notes. Tap + Tag on a note (or Tags in its ⋮ menu) to pick tags or make a new one. Tap a tag to see every note with it. Tags sync to your other devices.
- The Notes list has a search box that looks through the words in every note, its title and its tags. Matching words are highlighted, and opening a result takes you to the first match; on a voice note, Play starts there.
- Tag chips above the list filter it, and a sort menu puts notes newest first, oldest first or by title, or shows only a day or a date range.
- Record from a Bluetooth headset: Settings › Recording › Microphone › Bluetooth headset first. When a headset is connected its mic is used, otherwise the phone's. Choose whether that's for voice notes only or for dictation too. Off until you turn it on, because music pauses while the headset mic is in use.

## 1.47 · 2026-10-23
- A tidier Settings › About: the version and Check for updates sit together at the top, and What's new, Changelog, Open-source licenses and Source code are rows you tap, like the rest of Settings.
- Less clutter everywhere: switches keep a one-line description, and the longer explanation is behind a small ⓘ. Fewer grey notes under the cards.
- Home: anything that needs you (finishing setup, words to add, what's new in Settings) is one short list instead of a pile of cards, and the days in your history are small labels instead of big headings.
- Settings › Setup: Stay on after updates reads like the other rows; How shows the command to copy.
- Settings › Speech & AI: model names and the timings of your last dictations moved under Advanced.
- Settings › Recording: one Sound style row with a picker, and Reset position for the floating button inside the card.
- Settings › Shortcuts: tidied into Tiles, Voice notes and Volume keys. Clipboard-only apps and note phrases open from their own rows.
- Usage shows this month in full and older months on one line each; tap one for its breakdown. Sync and backup buttons sit inside their cards.
- Dictionary: the Add button sits next to the box. Notes: a one-line intro once you have notes.

## 1.46 · 2026-10-23
- New: Tokalot Keyboard, an optional keyboard in the style of Gboard. Turn it on in Settings › Keyboard.
- It autocorrects as you type (teh becomes the, dont becomes don't), and a backspace straight after puts back what you typed. Three suggestions sit above the keys, and between words it guesses the next one.
- Swipe typing: slide from letter to letter, in any text box but a password one. Slide along the space bar to move the cursor (an emoji or accented letter is one step), and left from backspace to select whole words, which go when you let go (slide back to keep them). Slide all the way to the left edge to delete everything in the box, and tap Undo on the bar to bring it back.
- Long-press a letter for its symbol or accents. There's a symbols page, a number pad in number fields, an optional number row, and an emoji page with search and skin tones.
- The mic on the keyboard's bar is Tokalot's own five bars, which bounce with your voice while it records and ripple while it transcribes. It dictates the same as the floating button, which hides while the keyboard is up.
- A clipboard: the button next to ✨ opens what you copied in the last hour, and a long press pins one so it stays. Something you just copied shows on the bar, ready to paste, with a link, email address or phone number in it on its own button. It stays on this phone and skips passwords.
- Themes: light, dark, or matching your phone, in four styles (Classic, Tinted, Borderless, High contrast) and your choice of colour, under Settings › Keyboard.
- The keyboard's own menu: tap the four-squares button at the left of its top bar to move, remove or add the bar's buttons (clipboard, AI fix, emoji, light/dark, number row, settings; the mic always stays), change the keyboard's height, switch its look, and flip the common settings.
- A screenshot you just took, or a picture you copied, shows on the bar as a tiny preview; tap it to paste the picture into apps that take pictures. A sign-in code texted to you shows on the bar too, ready to tap. Both are optional: allow photos and "Codes from texts" once in Settings › Keyboard.
- Suggestions show in every text box but password ones, and the number row is shorter than the letter rows, as on Gboard.
- The ✨ button fixes what you typed with your AI cleanup: spelling, typos, capitals and punctuation. It works on the selected text, or the whole text box, and Undo puts it back.
- Get beta updates, under Settings › About: try new features before they're released. Turn it off to go back at the next release.
- Words the keyboard doesn't know, such as names and farm terms, go into your dictionary once you've kept them twice, so they sync and dictation spells them right too. What else it learns from your typing stays on this phone.
- Light and dark to match the app, in your Tokalot color, with key sound and vibration switches. Its settings sync to your other devices.
- New: Terminal commands (beta), in Settings › Style, off until you turn it on. In Termux, start with "shell" and say what you want ("shell, show me the ten biggest files in this folder") or speak a command ("shell git commit dash m quote fix the paste bug quote"), and a shell command is typed in. Anything that doesn't start with "shell" is typed as normal text, so prompts for Claude Code and the like are left alone (Start commands with "shell" turns that off). It is never run: you read it and press Enter yourself. It knows Termux has no root and installs with pkg, and is told your Android version and whether the Termux:API app is installed. It needs AI cleanup.
- The mic button now shows in Termux too, and dictation is typed straight into the terminal (Android 13 and newer; older phones get it on the clipboard). Line breaks become spaces there, so nothing ever presses Enter for you.
- Both Terminal commands switches sync with your computers (Windows, Linux and Mac) when sync is on. Terminal commands is also on the Privacy page, where Everything on turns it on.

## 1.45 · 2026-10-23
- Settings is now a short list of pages, like Android's own Settings. Each row says what it's set to; tap one to open it. No more folding sections that stay open.
- New Privacy page with three levels: Everything on, Balanced and Most private. A level sets the privacy switches all at once, and you can still change any switch. A change made anywhere shows up there, and a mix that matches no level shows as Custom.
- A new install starts with a short welcome: pick a level, then allow the mic, turn on the accessibility switch, and paste a key (or download the on-device model). If you updated, your settings didn't change; a card on Home points to the new page.
- With Learn from my corrections on, a word you spell out while dictating goes straight into your dictionary, marked learned, instead of waiting for you to tap Add.
- The "Without a text box" settings are now called Shortcuts.

## 1.43 · 2026-10-20
- After an update, Tokalot checks that the floating mic button came back. Some phones, such as Samsung, switch it off with every update. If that happens you get a notification that takes you straight to the switch.
- New in Settings › Setup: Stay on after updates. Run one command from a computer once (Tokalot shows it, with a Copy button), and from then on Tokalot turns the mic button back on by itself after an update.

## 1.42 · 2026-10-20
- Notes get a short title, written by the AI when a note is made or first opened. It shows on the note and in the list. Rename it from the ⋮ menu.
- While a recording plays, the page follows the word being said. Scroll yourself and it stops; Back to playing brings it back. The Timeline marks the point being played.
- A one-time tip says you can tap any word to play from there.
- The summary length is now a small label on the Summary card. Tap it to pick another length.
- Quieter Summary and Timeline buttons, more room for the position bar (the time played and left now sit under it), and placeholder lines while a summary is being made.
- Deleting a note no longer asks first: a bar shows Undo for a few seconds instead.
- TalkBack reads a note's text as one block, with a Play from start action.

## 1.41 · 2026-10-20
- On a note, the Summary and Timeline buttons are now at the top, above the text, and open right there. They're for when you want the gist instead of reading, so they come first.

## 1.40 · 2026-10-20
- If Tokalot's accessibility switch is on but Android hasn't started it (some phones, such as Samsung, can do this after an update), the floating mic button can't show. Home now says so, with a Fix it button that opens Tokalot's accessibility page so you can turn it off and on again.

## 1.39 · 2026-10-19
- Tapping Update checks GitHub again first, so it always downloads the newest version, even if another one came out after the banner appeared.

## 1.38 · 2026-10-19
- Notes is a clean list now: tap a note to open it. No more Open buttons.
- A voice note shared from WhatsApp (or any app) is one note, not two. It opens like any other note, with the transcription first and a slim player at the bottom.
- Tap any word in a voice note's transcription to play from there. The player has a seek bar and speeds of 1×, 1.25×, 1.5× and 2×, and you can replay a note any time.
- Summary and Timeline are two small buttons under the transcription. They open right below it, and a long transcription folds up while one is open (tap "Show the whole text" to see it all).
- Summary length, skip silence, skip ums, copy, share and delete are in the ⋮ menu on the note.
- Skip silence listens for voice in the recording itself, so it works with an engine or wind in the background and no longer breaks playback or cuts off words. It's on by default.
- Summary length, playback speed and the skip switches sync with your other devices.

## 1.37 · 2026-10-19
- Home's stats card is simpler: just your three numbers and a gray View stats link. Clean-ups and the all-devices totals are on the word stats page.
- The month in progress shows as partial: Home says how far into the month you are (Day 19 of 31), and the stats page reads "So far" with where you're on track to finish. The average month leaves the unfinished month out.
- Time saved now compares with average phone typing (36 words a minute), and says so.
- Sync carries much more: your settings (speech and cleanup choices, model names, switches, sounds, theme, accent, learned words, app overrides) and each device's clean-up counts. Settings that depend on the phone, like the on-device model, recording retention and the volume-key shortcut, stay on each device.
- New in Settings › Your data › Sync: Include dictation history (off by default) shares the text of your newest 1,000 dictations, so every device has the same history and stats. Recordings never sync.
- If another device syncing the same file has a newer Tokalot, Home shows an "Update Tokalot to sync everything" card with a button to check for updates.

## 1.36 · 2026-10-19
- Choose a bigger on-device model in Settings › Speech & cleanup › On-device model: Standard (60 MB, as before), Better (190 MB) or Best (574 MB, the same model as Groq Whisper, compressed). Bigger ones make fewer mistakes, most of all with background noise, and use more of the phone's cores. Your choice is used once it's downloaded; until then the one you have keeps working.
- New: Prefer on-device in weak signal. With no connection, or a speech service that was slow to answer while you talked, the dictation goes straight to the phone's model, and the cloud only gets a few seconds before the phone takes over (instead of up to half a minute).
- The on-device model runs much faster: phones from about 2018 on get a build that uses their CPU's faster maths instructions, and a short dictation no longer pays for a full 30 seconds of audio.
- While recording, slide the floating button sideways to do that dictation on the phone. It works in tap mode and hold-to-talk; sliding up to the X still cancels.
- When nothing was said, the words in your dictionary are no longer typed back. Whisper sometimes returns them (with a stray "Thank you.") on a near-silent clip; that now counts as nothing said.
- Settings › API keys: the "Get one at" addresses are links now. Tap to open the page, hold to copy the address.

## 1.35 · 2026-10-18
- Accessibility shortcut: if Android's floating accessibility button is on for Tokalot (the default on some phones, such as OnePlus), Settings › Recording & look says so and how to switch to just the volume keys, and its link opens Tokalot's own shortcut page. Removing the floating button by dragging it away can switch Tokalot off on those phones.

## 1.34 · 2026-10-18
- Share a voice message to Tokalot from WhatsApp (or any app) and it's transcribed into a voice note, with the recording kept. Shared text is saved as a note. Sharing turns voice notes on if they were off. Needs a Groq or OpenAI key.
- Open a voice note to play it: the transcript lights up word by word as it plays, and tapping a word jumps there. Skip silence and Skip ums make it quicker to listen to.
- Summarize any note at five levels of detail, from one line to everything, with the cleanup AI you already use. Summaries are saved with the note.
- Make an index of a long voice note: every point in the order it was said, grouped by topic. Tap one to hear that part.
- The "Voice notes are a beta. Worth keeping?" card on Notes has an X to close it, and goes away for good once you close or answer it.

## 1.33 · 2026-10-17
- Sounds: turn them on in Settings › Recording for a short tone when recording starts, stops, finishes or fails, alongside the buzz. Pick a style: Soft, Chime, Retro or Bubble. Off unless you turn it on.

## 1.32 · 2026-10-16
- Tap the stats card on Home to see all your word stats: words for every month since you started (every synced device added together), your best and average month, how long it would have taken to type, speaking pace, longest dictation, streaks, busiest day, top apps, and a breakdown by device.

## 1.31 · 2026-10-14
- The floating record button shows up when you tap a text box, every time. In some apps it could stay hidden until the keyboard was closed and opened again; it now also watches where the cursor lands, and keeps looking a little longer while the keyboard slides up.

## 1.30 · 2026-10-10
- When the on-device speech model hits an error (the phone short of memory, say), the recording is kept in history with a Transcribe button, instead of "Didn't catch anything" and the words lost.
- Cancelling a retry in the app no longer also cancels a dictation running on the floating button at the same time.
- A failed load of the on-device model no longer deletes it. It's only removed if the file itself is damaged; otherwise you're told the phone is short of memory.
- A notes file that can't be read is set aside (kept for recovery) instead of being overwritten with just the newest note.
- History is saved in the background, so Home doesn't stutter with a long history and "My wording" can't crash the floating button when storage is full.
- Stopping a long dictation no longer freezes the floating button for a moment.
- Tapping the mic no longer downloads every provider's model list (tens of KB) just to open the connection.
- Emoji and unusual characters from the on-device model come through intact.

## 1.29 · 2026-10-09
- Cleanup can no longer type a reply of its own. When a dictation was itself a request to an AI ("give me three designs"), the cleanup could answer it, and its answer was typed along with your words. The instructions are firmer, and a result with clearly more words than you said is thrown away in favour of the backup or basic cleanup.

## 1.28 · 2026-10-09
- Settings › About can install a new version right there: "Check for updates" now brings up an Update button, even if you closed the banner on Home.
- Voice notes are part of sync: with a sync file set up, notes made on one device show up on the others, and deleting one deletes it everywhere. Update Tokalot on every device to share them.
- Dictating with no keyboard showing types into the selected text box again (from the Dictate tile, for example), except in apps on the new Clipboard only list (Settings › Recording & look › Without a text box), which get the clipboard. Launchers are on it to start with, so Niagara's hidden search box stays out of it.
- A quick tap with nothing said no longer types "Thank you." Groq Whisper now says when the audio was most likely silence, and that stock phrase is dropped then. A "thank you" you actually say still comes through.

## 1.27 · 2026-10-08
- A short What's new tour opens once after this update (and from Settings › About).
- Spell a word out while dictating ("Kowalski, K-O-W-A-L-S-K-I") and it's written once, without the letters. Home then offers to add it to your dictionary.
- A Dictate tile in Quick Settings: talk with no text box open, and the text goes into the text box if there is one, or onto the clipboard if not.
- Dictated text is only typed when a keyboard is showing; otherwise it goes on the clipboard. Launchers like Niagara keep a hidden search box ready on the home screen, and text no longer lands in it.
- Voice notes (beta, Settings › Recording & look › Without a text box): a Voice note tile and a Notes page, one note per dictation, each also copied to the clipboard. The Notes page asks whether it's worth keeping.
- With voice notes on, start any dictation with "Note this" or "Make a note" (the phrases can be changed) and it's saved as a note instead of typed, with a button to type it after all.
- On Android 11 and newer, holding both volume keys (Android's accessibility shortcut) can start a dictation or a voice note instead of switching Tokalot off and on (Settings › Recording & look).
- Settings is grouped into five categories you tap to open and close; the app remembers which are open.
- Dictating into the middle of a sentence fits in: no capital at the start, and no period when the sentence carries on. Style › Fit into the sentence turns it off.
- The update banner on Home has a small "What's new" arrow that shows what changed since your version.
- Settings › About has a Changelog with the latest versions' changes.
- The floating button keeps out from under a taller keyboard (numbers, emoji, a toolbar), and when you drop it onto the keyboard it stays at that spot on the keys.
- The floating button no longer stays hidden when the keyboard opens a moment after the text box is selected, and tapping a text box that already had the cursor brings it back.

## 1.26 · 2026-10-07
- Long dictations in noisy places are sent in pieces while you talk too: after 15 seconds a dip between words is enough to cut at, and after 25 seconds the quietest moment is used.
- Settings › Speed timings split the speech step into prepare, send and wait.
- An upload that fails within a couple of seconds is tried once more before falling back to the phone's own model.
- AI cleanup is still used when the speech service answered a moment before.

## 1.24 · 2026-10-06
- Quick mode (off by default, Settings › Speed): a short dictation with nothing for the AI to fix skips the cleanup and is tidied on the phone, which is instant.
- Settings › Speed lists how long speech-to-text and cleanup took for your last dictations.
- A progress line runs round the floating button while transcribing, paced by how fast your connection is right now.

## 1.22 · 2026-10-06
- An API key you clear on this phone is no longer filled back in from the sync file.

## 1.21 · 2026-10-06
- Audio is sent as AAC on mobile data or a slow connection, so uploads are smaller.
- With no connection at all, the phone's own model and basic cleanup are used straight away.
- Cleanup replies cut off by the length limit are noticed, and the limit is higher.
- The button's first spot waits for the keyboard to settle.
- A microphone that stops mid-recording says so, and a full phone no longer loses the text.

## 1.20 · 2026-10-05
- No more pop-ups about updates. A new version waits quietly on the Home page.

## 1.19 · 2026-10-05
- Learn names and terms from your corrections (off by default, on the Dictionary page). When you respell a name in a dictation, that spelling is added to your dictionary, with a note to undo it.

## 1.18 · 2026-10-04
- Long dictations come back faster: each pause sends what you've said so far in the background, so only the last few seconds are left when you stop.
- Audio is sent as FLAC, the same sound in about half the data.

## 1.17 · 2026-10-03
- The floating button stays where you put it on the screen, with one spot for upright and one for sideways.

## 1.16 · 2026-10-03
- New versions are found in the background, without opening the app.

## 1.15 · 2026-10-02
- A Paste button for API keys. Pasted keys are tidied and checked.

## 1.14 · 2026-10-01
- "Polish my wording" (off by default) lets the AI tighten what you said, with a "My wording" button to put your own words back.
- Auto-stop no longer cuts off quiet speech.

## 1.13 · 2026-10-01
- A light rim makes the button easier to see on dark apps.
- Settings › Recording › Reset position puts the button back in its first spot.

## 1.12 · 2026-10-01
- Optional sync of your dictionary, snippets, styles and instructions through one file in a folder you already sync.

## 1.11 · 2026-10-01
- The cancel X only appears after 7 seconds of transcribing.
- The button is no longer missed when an app reports the text box a moment late.

## 1.10 · 2026-10-01
- Home shows your speaking pace instead of an estimated cost.

## 1.9 · 2026-10-01
- On Android 13 and newer, text is typed at the cursor, so formatting in rich text boxes is kept.
- Tap the button while transcribing to cancel. Failed and cancelled recordings keep their audio and can be transcribed again from history.
- API keys are encrypted on the phone.
- Better screen-reader labels and bigger touch targets.

## 1.8 · 2026-09-30
- Many small fixes: soft speakers' recordings are no longer trimmed, undo only shows when there's something to undo, and a space is added before a following word.
