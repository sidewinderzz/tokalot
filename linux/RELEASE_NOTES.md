**Beta.** This is the first Linux build of Tokalot. It is a port of the Windows app with the same pages, settings and dictation pipeline.

## New in 0.36.2

- Home's empty list now says you can drop a voice message, recording or WhatsApp chat on the window to get its text, not just dictate.

## New in 0.36.0

- A voice note whose key ran out of credit no longer gets stuck. OpenAI's newer "You have no credits remaining" reply was read as a short rate limit, so Tokalot waited instead of moving on; now it counts as out of credit and the recording is transcribed on this computer (the on-device model downloads first if needed).
- Failed voice notes and chats have an "On this computer" button, so you can always transcribe them with the on-device model yourself.
- Card errors are in plain words ("the OpenAI key is out of credit") instead of the raw HTTP reply.
- Automatic for voice notes and chats now leaves alone whichever service you dictate with, not just Groq: it uses another key if you have one, otherwise this computer. Pick your dictation service for them yourself if you want it used.

## New in 0.35.1

- Linux phone build (experimental, thanks to tester flyboy-byte): the keyboard's Mic button no longer drops its command when the app is busy, terminals are detected reliably (and apps whose names merely contain a terminal's name are no longer taken for one), and the level meter stays smooth.
- An API key already saved in your login keyring is found on a fresh install, on desktop Linux too.

## New in 0.35.0

- New, experimental: Tokalot for Linux phones (thanks to tester flyboy-byte). Download Tokalot-linux-mobile-arm64-0.35.0.tar.gz from this release. It has a phone build of the app that uses cloud speech only (add a Groq key), and its own touch keyboard for Wayland phones with swipe typing, autocorrect, a row of terminal keys and the mic built in. It has been tested on one phone setup (Omamobile on Hyprland); see MOBILE.md inside the download. Experimental means it may not get every new feature right away.
- A dictation that comes back as only punctuation (a lone "." on silence) is now treated as no speech.
- If Tokalot is force-closed while recording, the microphone is now released instead of staying in use.

## New in 0.34.0

- Imports page (Settings › Imports, or the Imports button on a chat's card): every WhatsApp chat and recording you brought in, how many voice messages are done, and what's left.
- Pause and Resume a chat. A chat you stopped earlier has "Finish the rest", which transcribes only the voice messages it hadn't got to.
- "Transcribe with" for each import: Groq, OpenAI or This computer. Changing it while a chat runs takes effect at the next voice message. Waiting at Groq's limit? "Use this computer now" carries on with the on-device model straight away.
- Voice notes and chats never use Groq unless you pick it: by default they use OpenAI if you have a key, otherwise this computer, so a big chat can't use up the Groq allowance you dictate with.

## New in 0.33.0

- WhatsApp chats and recordings added to Notes can be transcribed on this computer with the on-device model: free, private, no daily limit. A big chat's card has an "On this computer" button, and it downloads the model first if needed. WhatsApp's Opus voice messages and WAV are read directly; other formats need ffmpeg installed.
- Settings › Speech › Voice notes and WhatsApp chats: pick the service for them. Pick OpenAI or On-device to keep your free Groq allowance for dictation; Groq is then never used for them.
- If a key is refused or out of credit, or there's no internet, the next key and then the on-device model take over, and the card says which key failed. An OpenAI account with no credit no longer looks like a limit to wait out.
- The buttons on the WhatsApp card wrap onto a second line in a narrow window.

## New in 0.32.0

- Big WhatsApp chats: the chat shows on Home right away, and its voice messages fill in as they're transcribed, with a card that shows how many are done.
- A chat with more than 2 hours of voice messages asks first. It says how much audio there is, about how long a free Groq key would take, and what a paid Groq plan or an OpenAI API key would cost for that chat. Pick "Use my free key", add a paid key, or leave the voice messages out.
- At Groq's limit, transcribing pauses and carries on by itself at the time Groq gives, even after Tokalot is restarted. Without internet it tries again each minute. Stop is always there.

## New in 0.31.0

- WhatsApp chats: export a chat on your phone (in the chat, ⋮ › More › Export chat), get the .zip or .txt onto this computer and drag it onto Tokalot, or use Add a recording or chat on Notes. It becomes one note on Home, a line per message with a heading for each day, and every voice message is transcribed where it was sent. A long chat shows how many voice messages are done, and Try again picks up where it stopped.
- Single messages: right-click a message in WhatsApp, pick Copy, click Tokalot and press Ctrl+V. Copied messages are tidied into "Sam, 3:45 PM: hi" lines. Text, a chat export or a saved voice message dropped anywhere on the window lands on Home too.

## New in 0.30.0

- AI models now keep themselves current. Once a day Tokalot asks each service you have a key for which models it has, and uses the newest of the right kind: OpenAI's newest transcribe model (gpt-transcribe now) and newest Luna for cleanup, Claude's newest Haiku, Google's newest Flash-Lite. If a service ever says a model is gone, Tokalot checks right away and tries again with the new one, so dictation doesn't stop working when a model is retired.
- New built-in models: OpenAI speech is gpt-transcribe (gpt-4o-transcribe is being retired), OpenAI cleanup is GPT-6 Luna (GPT-4.1 nano was retired), Gemini cleanup is Gemini 3.5 Flash-Lite (the 3.1 preview was retired), Claude cleanup is Haiku 5.5.
- OpenAI Luna cleanup is quick: Tokalot asks it to skip its long thinking step, which it otherwise does before every answer.
- The model box in Settings shows the model in use as "Automatic: …". Leave it blank to keep getting the newest one, or type a model name to keep that one.

## New in 0.29.0

- Voice notes: Skip silence now also shortens the longer pauses between words (half a second or more), measured from where each word's voice really starts and stops, since the word times from speech recognition run on into pauses. It trims firmly on clean recordings, gently on noisy ones, and only cuts parts with no sound. Short gaps are left, because each jump restarts the player here.
- Auto speed no longer counts a pause hidden inside a word as slow talking.
- Older voice notes are listened to again the first time you open them (no new transcription).

## New in 0.28.0

- The sidebar is one item per job, like the phone's tabs: Home, Notes (when it's on) and Words. Dictionary, Snippets and Style live together under Words, with chips at the top to switch. Settings sits at the bottom of the sidebar.
- Settings' pages are grouped under Dictation, Notes and App, with Setup on top.
- Voice notes are out of beta: the switch is now just Notes, under Settings › Notes.

## New in 0.27.0

- New: anonymous problem reports. When Tokalot crashes or a dictation fails at a step (not just a lost connection), a short report goes to the developer: what broke and where in the app, the app version, the operating system, and the last few log lines before it. Never your words, audio, notes, dictionary or keys. It's on unless your privacy level is Most private; switch it off with Send problem reports under Settings › Privacy.
- New: Settings › Privacy › Sent reports shows every report sent from this computer, line by line, and "Send the app log to the developer" sends Tokalot's log when something is hard to explain.

## New in 0.26.0

- Fixed: a dictated list ("option one... option two...") could be pasted as one line with \n in it, like "options:\n1. Go to town". Each item now goes on its own line again.
## New in 0.25.0

- The ⓘ buttons next to switches (How sync works, Connect an AI assistant) are just the icon now, without a circle around them.
## New in 0.24.0

- A voice note's ⋮ menu now has Auto speed (on or off) and "Auto speed aims for" with the paces to pick from, so you don't have to open the speed drawer or Settings. It's the same setting as Settings › Notes, for every note.

## New in 0.23.0

- Words show up while you talk. In a long dictation, what's come back from the speech service each time you pause shows in the pill near the indicator, a sentence or two at a time, and the clean text is pasted when you finish. Turn it off in Settings › Recording › Show words as I talk (it needs Transcribe while I talk).
- If a dictation can't finish (timed out, no connection, cancelled while it works), the words shown so far are copied, so they aren't lost.
- Words you added to the dictionary yourself go first in the hint given to speech recognition, ahead of words the Android keyboard learned from typing, like on the phone.

## New in 0.22.0

- Home in a wide window: the month's stats sit centered across the top with a compact search box, and your dictations fill both columns by day instead of leaving one side empty.
- Day names in the history are small labels instead of big headings.
- The month's stats card appears after your first dictation instead of showing zeros.
- Switches that are on use your accent colour (amber by default) with a dark knob, like the Android app.
- Long setting descriptions show one line, with a small arrow that opens the rest.
- On Style, the terminal command switches moved into a folded Advanced section at the bottom.
- Settings › Speech & AI has a "Speed and bad signal" section with Quick mode (still beta), Transcribe while I talk and Prefer offline in weak signal together.
- The "New: privacy levels" card is retired.

## New in 0.21.0

- Quiet microphones are heard properly. When a microphone records speech much softer than normal, Tokalot raises it to a normal level before it's transcribed, so soft words and soft endings are no longer missed. Your saved recordings stay as they were.

## New in 0.20.0

- A short What's new card shows once on Home after this update, with a slide for each new feature and one about what's new in the Android app (skip it if you like).
- The note's Copy button is now called Copy text, so it's clear it copies the whole note. The Timeline has its own Copy button now, like the Summary.

## New in 0.19.0

- Voice notes have a speed wheel. Click the speed button under a note and scroll or drag the wheel to any speed from 0.5× to 4×. Scrolling over the button works too, and right-clicking it goes back to 1×.
- Auto speed speeds a voice note up where the person talks slowly and eases off where they talk fast, aiming for the pace you pick (180 to 350 words a minute). Changing speed restarts ffplay or mpv here, so Auto changes it between words, every few seconds at most.
- Settings has a search box above the page list. Type what you're after in everyday words ("dark", "offline", "speed") and click a result to jump to it.
- A new Notes page in Settings holds the voice notes beta and the defaults every note starts with. A note's ⋯ menu can still change Skip silence and Skip ums for just that note.
- API keys now sit on the Speech & AI page, and Recordings & usage is called Storage & stats.
- A Copy button next to Summary and Timeline copies a note's whole text in one click.

## New in 0.18.0

- Voice messages shared to Tokalot on your phone now show on Home with your dictations (click one to open it, with Summary and Timeline), instead of on the Notes page. Move to Notes files one there; Move to Home sends it back.
- Any dictation on Home can be saved to Notes from its ⋯ menu.
- Notes is now a tidy list of names: each note shows its title (or its first line) with the time, and one small line for voice length and tags. With AI cleanup on, untitled notes get a title in the background.

## New in 0.17.0

- Reminders and checklists made on your phone's voice notes now pass through sync untouched, so they reach your other phones. They don't show here yet.

## New in 0.16.1

- Long dictations no longer lose their last few seconds when you finish softly. The end used to be dropped if it was quieter than the rest, even though the mic had picked it up.

## New in 0.16.0

- A tidier Settings › About: the version and Check for updates sit together at the top, and Open-source licenses, Source code and Quit are rows you click, like the rest of Settings.

## New in 0.15.0

- Tag your voice notes: **Tags…** in a note's ⋮ menu, or **+ Tag** under its date. Click a tag to see every note with it. Tags sync with your phone and other computers.
- The Notes page has a search box that looks through the words in every note, its title and its tags. Matching words are highlighted, and opening a result shows them marked; on a voice note, Play starts at the first one.
- Tag chips above the list filter it, and a sort menu puts notes newest first, oldest first or by title, or shows only a day or a date range.
- New in Settings › Recording › **Microphone**: pick which mic to record from, and **Prefer a headset when one is connected** to use a headset's mic whenever it's plugged in or paired. Off by default.

## New in 0.14.0

- Settings is now split into pages, listed down the left with a line saying what each is set to. Click one to open it. No more long scroll.
- New **Privacy** page with three levels: **Everything on**, **Balanced** and **Most private**. A level sets the privacy switches all at once, and you can still change any switch. A change made anywhere shows up there, and a mix that matches no level shows as Custom.
- A new install starts with a short welcome: pick a level, then set up what it needs (a key, or the offline model). If you updated, your settings didn't change; a card on Home points to the new page.

## New in 0.13.0

- New: **Terminal commands (beta)**, in Settings › Style, off until you turn it on. In a terminal, start with "shell" and say what you want ("shell, show me the ten biggest files in this folder") or speak a command ("shell git commit dash m quote fix the paste bug quote") and a shell command is pasted. Anything that doesn't start with "shell" is dictated as normal text, so prompts for Claude Code and the like are left alone (**Start commands with "shell"** turns that off). It is never run: you read it and press Enter yourself. It knows your distribution, its package manager and which handier tools you have installed (`fd`, `rg`, `bat`…), which are sent to your cleanup AI with the request, so "update the system" gives the right command for your system. It needs AI cleanup and a desktop where Tokalot can tell the window in front is a terminal (X11, KDE, Sway, Hyprland, niri).
- Both Terminal commands switches sync between your computers (Windows and Linux) when sync is on.
- For testing: `Tokalot --transcribe <recording>` runs a whole dictation on an audio file and prints the text (`--terminal` to dictate as if into a terminal).

## New in 0.12.0

- Pasting into a terminal works on Wayland. Terminals paste with Ctrl+Shift+V, and Tokalot used to press Ctrl+V because a Wayland desktop doesn't say which window is in front. It now asks the desktop itself: **KDE Plasma** (through a one-off KWin script), **Sway**, **Hyprland** and **niri**. On GNOME and other desktops nothing changes.
- That also turns on per-app styles (messages, email, AI and code) on those desktops; before, every dictation on Wayland used "Everything else".
- `Tokalot --diagnose` now says which window it sees in front ("Active-app detection") instead of just "off" on Wayland.
- Checked on KDE Plasma 6 on Wayland. The Sway, Hyprland and niri readers follow what their tools print and haven't been run on those desktops, so please say if one doesn't work.

## New in 0.11.0

- Notes get a short title, written by the AI when a note is made or first opened. It shows on the note and in the list. Rename it from the **⋮** menu.
- While a recording plays, the page follows the word being said. Scroll yourself and it stops; **Back to playing** brings it back. The Timeline marks the point being played.
- A one-time tip says you can click any word to play from there.
- The summary length is now a small label on the Summary card. Click it to pick another length.
- Quieter Summary and Timeline buttons, a cleaner position bar with the time played and left under it, and placeholder lines while a summary is being made.
- Deleting a note no longer asks first: a bar shows **Undo** for a few seconds instead.
- Screen readers read a note's text as one block.
- If ffmpeg isn't installed, the player says so: it is needed to jump to a word and skip silence.

## New in 0.10.1

- On a note, the **Summary** and **Timeline** buttons are now at the top, above the text, and open right there.

## New in 0.10.0

- Notes is a clean list now: click a note to open it. Each note opens on its own page with its text first, **Summary** and **Timeline** as small buttons under it that open right below it (a long text folds up while one is open), and the rest (summary length, skip silence, skip ums, copy, delete) in the **⋮** menu. Esc or **Notes** goes back to the list.
- Recordings play inside Tokalot: click any word to hear it from there, with a player along the bottom of the window (play/pause, a position bar, the time, and 1×, 1.25×, 1.5× or 2× speed). The word being said is lit up as it plays.
- Skip silence listens for voice in the recording itself, so steady noise like an engine or wind counts as silence and words are never cut. Playing from any point, speeds and skipping need **ffplay** (part of ffmpeg) or **mpv**; finding the silence needs **ffmpeg**. Without them a recording plays from the start.
- Summary length, playback speed and the skip switches sync with your other devices.
- New: **Settings › AI assistants › Let AI assistants read my notes** makes Tokalot a read-only MCP server, so Claude Desktop, Claude Code or any MCP app on this computer can list, search and read your notes. Off by default.
- Built for ARM64 Linux too (Raspberry Pi 4/5 and other 64-bit ARM computers): download the **linux-arm64** archive.

## New in 0.9.0

- Voice notes (beta) can now turn recordings into notes. Switch on Settings › Recording › Voice notes (beta), open Notes, and click **Add a recording** to pick an audio file (a WhatsApp voice message saved to this computer, say: .opus, .ogg, .m4a, .mp3, .wav and more). It's transcribed with Groq Whisper (or OpenAI) and saved as a note. A recording that fails stays on the page with Try again.
- Each note has **Summarize** (five lengths, from one line to everything) and, for a recording, an **Index** of every point made with when it was said, plus **Play recording**. Uses the cleanup AI you picked in Settings.
- Notes from your phone and other computers show up on the Notes page through sync, as on Windows.
- The Notes beta card can be closed.

## New in 0.8.0

- Choose a bigger offline model in Settings › Offline model: Standard (60 MB, as before), Better (190 MB) or Best (574 MB, the same model as Groq Whisper, compressed). Bigger ones make fewer mistakes, most of all with background noise. Your choice is used once it's downloaded; until then the one you have keeps working.
- New: Prefer offline in weak signal (Settings › Offline model). With no connection, or a speech service that was slow to answer while you talked, the dictation goes straight to the offline model, and the cloud only gets a few seconds before the offline model takes over.
- When nothing was said, the words in your dictionary are no longer typed back. Whisper sometimes returns them on a near-silent clip; that now counts as nothing said.

## New in 0.7.0

- Pick a sound style in Settings › Recording: Soft (the original), Chime, Retro or Bubble. Click one to hear it.

## New in 0.6.0

- Click the stats card on Home to see all your word stats: words for every month since you started (every synced device added together), your best and average month, how long it would have taken to type, speaking pace, longest dictation, streaks, busiest day, top apps, and a breakdown by device.

## New in 0.5.3

- Cleanup can no longer type a reply of its own. When a dictation was itself a request to an AI ("give me three designs"), the cleanup model could answer it and its answer was pasted along with your words. The instructions are firmer, and a result with clearly more words than you said is now thrown away in favour of the backup or basic cleanup.

## New in 0.5.1

- Long dictations in noisy places: Tokalot sends a long dictation for transcription in pieces while you talk, cutting at pauses. Where it is never quiet it never saw a pause, so the whole recording went up at the end. It now also cuts at a dip between words after 15 seconds, and at the quietest moment after 25. Settings › Recording › "Transcribe while I talk" turns pieces off.

## New in 0.5.0

- Quick mode (beta), off until you turn it on in Settings › Speed: when a short dictation (20 words or fewer) has nothing for the AI cleanup to fix, the cleanup is skipped and the text is tidied on this computer, which is instant.
- The log now records how long speech-to-text and cleanup took for each dictation, in seconds.

## New in 0.4.2

- A hands-free recording stops within a few seconds of the screen being locked; what you said is kept in history.
- A microphone that is slow to start, such as a Bluetooth headset, gets a second, longer chance instead of "no microphone".
- If the login keyring didn't answer in time at start-up, Tokalot asks it again at the next dictation instead of showing no keys until a restart.
- An API key you clear is no longer filled back in from the sync file.
- The offline model is only removed when its file is actually damaged.

## New in 0.4.1

- Recording on PipeWire systems (most current distros): `pw-record` sends its audio in a different byte order from the other recorders, and Tokalot was reading it as noise. It now reads it correctly. This was found by reading the code, not on a real PipeWire machine, so please report whether recording works for you.
- A short hold is no longer mistaken for a tap (hands-free) when the microphone is slow to open.
- A program that isn't responding can no longer hold up the start of transcription.
- Long dictations: if one background piece fails, Tokalot stops sending pieces and transcribes the whole recording once, and silence after your last words is no longer sent on its own.

## New in 0.4.0

- Long dictations come back faster: each time you pause, what you've said so far is sent to the speech service in the background, so when you stop only the last few seconds are left to transcribe. Nothing is pasted until you finish. Needs a cloud speech service and AI cleanup; Settings › Recording › "Transcribe while I talk" turns it off.
- Smaller uploads: audio is sent as FLAC (the same sound in about half the data) instead of WAV.
- The log (`Tokalot --diagnose` says where it is) now records how long speech-to-text and cleanup took for each dictation.

## New in 0.3.1

- No more freezes under fractional scaling: on X11, when a monitor is set to 125%, 150% and so on, the window now draws with the processor instead of the graphics card, which could stall it for many seconds. Start with `--gpu` to keep the graphics card anyway.

## New in 0.3.0

- Your own words are kept by default: cleanup removes fillers and fixes punctuation and formatting without rewording you.
- "Polish my wording" (Style page) is opt-in: the AI may also tighten and clarify what you said. For a few seconds after a polished dictation, **Ctrl+Super+Z** puts your own wording back.
- Recordings are no longer cut off on quiet microphones: what counts as "talking" now follows the room's background level, so hands-free auto-stop doesn't end a recording mid-sentence when you speak softly.
- The hands-free reminder above the indicator has an X that turns it off for good (Settings › Recording brings it back).

## New in 0.2.0

- Optional settings sync (Settings › Sync): keep your dictionary, snippets, styles and instructions in one file inside a folder you already sync, and point your other devices, including the Windows and Android apps, at the same file. No account, no server; API keys are left out unless you choose to include them.

## What has and hasn't been tested

It was built and run under WSL (Ubuntu 24.04): the window, all pages, the recording indicator, the Ctrl+Super shortcut (with a simulated keyboard), recording (with a simulated microphone), offline transcription and the paste keystroke were exercised there. Sync was checked there with two copies sharing one file.

It has **not yet been run on a real Linux desktop**. Expect rough edges with:

- recording from a real microphone (`pw-record`, `parec` or `arecord`)
- text actually landing in the app you're typing in, and your clipboard being put back afterwards
- the tray icon (GNOME needs the AppIndicator extension)
- the on-screen recording indicator: staying on top, never taking focus, and its position on Wayland
- tiling window managers and multi-monitor or fractionally scaled setups
- the Ctrl+Super+Z revert after a polished dictation: it has not been exercised at all yet, and in an app that itself treats Ctrl+Super+Z as undo it may undo one step too many (redo once in that app)
- sync through a real sync service (it was only tested with a local file), and the file choosers that pick the sync file

If you try it, please open an issue saying which distro and desktop you use and what happened. `Tokalot --diagnose` prints a summary worth pasting in.

## Install

1. Download `Tokalot-linux-x64-<version>.tar.gz` below (or `Tokalot-linux-arm64-<version>.tar.gz` on an ARM64 machine such as a Raspberry Pi 4/5) and unpack it, for example:

   ```
   mkdir -p ~/.local/opt && tar -xzf Tokalot-linux-*.tar.gz -C ~/.local/opt
   ```

2. Run `~/.local/opt/Tokalot/Tokalot`. The Home page and Settings › Setup show the two one-time permission commands (keyboard shortcut and paste) with a Copy button; run them, then log out and back in.
3. Add a free Groq API key in Settings, click into any text box, hold **Ctrl+Super** and talk.

The full guide, including what the permissions mean and the known limits per desktop, is in `README.md` inside the download and in [`linux/README.md`](https://github.com/sidewinderzz/tokalot/blob/main/linux/README.md).

There is no in-app updater yet: to update, download the newer build and unpack it over the old one.
