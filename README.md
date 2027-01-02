<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/hero-dark.png">
    <img src="docs/readme/hero-light.png" alt="Tokalot: voice typing for Android, Windows, Linux and Mac. Talk, and it types what you meant." width="100%">
  </picture>
</p>

<p align="center">
  <a href="https://sidewinderzz.github.io/tokalot/"><img src="https://img.shields.io/badge/%E2%AC%87%20Download%20Tokalot-F2A93B?style=for-the-badge" alt="Download Tokalot" height="48"></a>
</p>
<p align="center"><b><a href="https://sidewinderzz.github.io/tokalot/">Download page</a></b> picks the right file for your device: Android, Windows, Mac or Linux.</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3A3A3C?logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Windows-10%20%26%2011-3A3A3C" alt="Windows 10 and 11">
  <img src="https://img.shields.io/badge/Linux-beta-3A3A3C?logo=linux&logoColor=white" alt="Linux beta">
  <img src="https://img.shields.io/badge/macOS-15%2B%20experimental-3A3A3C?logo=apple&logoColor=white" alt="macOS 15+, experimental">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/sidewinderzz/tokalot?color=3A3A3C" alt="MIT license"></a>
  <a href="https://github.com/sidewinderzz/tokalot/releases"><img src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fsidewinderzz%2Ftokalot%2Fstats%2Fdownloads.json" alt="Downloads"></a>
</p>

<br>

**Tokalot** *(talk-a-lot)* is voice typing for your phone and your PC. Talk, and Tokalot types what you meant: filler words gone, self-corrections applied, formatted for the app you're in. On Android a small button floats above the keyboard you already use. On Windows you hold **Ctrl+Win** in any app, and there are early Linux (**Ctrl+Super**) and Mac (**Ctrl+Cmd**) builds that work the same way. You bring your own API keys, so there's no subscription, account or Tokalot server.

<sub>Inspired by <a href="https://wisprflow.ai">Wispr Flow</a>, which is excellent and worth paying for if you want a polished product. Tokalot is an independent, open-source take for people who'd rather bring their own keys. Not affiliated with Wispr.</sub>

## Download

| Your device | Download |
|---|---|
| **Windows** (most PCs, Intel or AMD) | [**TokalotSetup.exe**](https://github.com/sidewinderzz/tokalot/releases/download/desktop/TokalotSetup.exe) |
| **Windows on ARM** (Snapdragon laptops) | [**TokalotSetup-arm64.exe**](https://github.com/sidewinderzz/tokalot/releases/download/desktop/TokalotSetup-arm64.exe) |
| **Android** phone or tablet | [**Tokalot .apk**](https://sidewinderzz.github.io/tokalot/?get=android) |
| **Mac** with Apple silicon (M1 or newer), experimental | [**Tokalot for Mac**](https://sidewinderzz.github.io/tokalot/?get=mac) |
| **Linux**, Intel or AMD, beta | [**Tokalot for Linux**](https://sidewinderzz.github.io/tokalot/?get=linux) |
| **Linux on ARM** (Raspberry Pi 4/5), beta | [**Tokalot for Linux ARM**](https://sidewinderzz.github.io/tokalot/?get=linux-arm) |

Not sure which Windows you have? Open **Settings › System › About**: if **System type** says "ARM-based processor", pick Windows on ARM. If in doubt, the regular Windows one also runs on ARM PCs and moves itself to the ARM build at its next update. Step-by-step install help is on the [download page](https://sidewinderzz.github.io/tokalot/), and every older version is under [Releases](https://github.com/sidewinderzz/tokalot/releases).

## How it works

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/flow-dark.png">
    <img src="docs/readme/flow-light.png" alt="You talk, then speech to text (Groq, OpenAI or on-device), then AI cleanup (fillers, corrections, style), then typed into your text box" width="100%">
  </picture>
</p>

If a provider is down or out of free quota, Tokalot tries another one you have a key for, then falls back to on-device speech recognition and basic cleanup. You always get your words. (On Android you can turn the on-device model off, fallback included: the dictation then fails and is kept to try again.)

## Features

<p align="center">
  <img src="docs/features/home.webp" width="19%" alt="Home: recent dictations with Copy and Original">
  <img src="docs/features/keyboard.webp" width="19%" alt="Tokalot Keyboard with suggestions and the mic on its bar">
  <img src="docs/features/notes.webp" width="19%" alt="Notes with tags and search">
  <img src="docs/features/float.webp" width="19%" alt="Drawing: a voice message's main points floating over a chat while you record a reply">
  <img src="docs/features/looks.webp" width="19%" alt="Keyboard looks, including colours that match your phone">
</p>
<p align="center">
  <img src="docs/features/desktop.webp" width="49%" alt="Tokalot on a computer: dictations from Slack, Outlook and WhatsApp">
  <img src="docs/features/desktop-style.webp" width="49%" alt="Style: a different tone for messages, email and AI and code apps">
</p>

<table>
  <tr>
    <td width="33%" valign="top">
      <b>Talk in any app</b><br>
      Android: a small mic floats over the keyboard you already use. Computer: hold Ctrl+Win (Ctrl+Cmd on Mac, Ctrl+Super on Linux) and the text lands at your cursor. Hold to talk or tap for hands-free, and watch your words appear while you talk.
    </td>
    <td width="33%" valign="top">
      <b>Types what you meant</b><br>
      Drops "um" and "uh", applies "no wait, I mean…" corrections, turns spoken lists into real lists and keeps the slang you meant, like lol.
    </td>
    <td width="33%" valign="top">
      <b>Styles per app</b><br>
      Messages, email, and AI &amp; code apps each get their own tone, from formal to very casual, plus your own rules ("Use US spelling").
    </td>
  </tr>
  <tr>
    <td valign="top">
      <b>Your words, spelled right</b><br>
      A dictionary for names and unusual words, plus snippets: say "my email" and get the full address. Spell a name out ("K-O-W-A-L-S-K-I") and it's written once, then offered for your dictionary.
    </td>
    <td valign="top">
      <b>Notes, reminders and lists</b><br>
      Save a dictation as a note with tags and search. "Remind me to call back at 7:30" sets a reminder. On Android, hold the floating mic and slide to Note, Reminder or List.
    </td>
    <td valign="top">
      <b>Voice messages as text</b><br>
      Share a voice message to Tokalot to read it, or import a whole WhatsApp chat: one note, with every voice message typed out where it was sent. The player has a speed wheel, Auto speed and Skip silence.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <b>Float a note (Android)</b><br>
      A small panel over any app shows a note or voice message in full, as a summary or as its main points, so you can read it while you record your reply.
    </td>
    <td valign="top">
      <b>A keyboard too (Android)</b><br>
      Optional Tokalot Keyboard in the style of Gboard: autocorrect and swipe typing that read the whole sentence, next-word suggestions, emoji with search, GIFs, a clipboard, one-handed mode and looks that match your phone's colours.
    </td>
    <td valign="top">
      <b>Learns how you type</b><br>
      The keyboard learns where your thumbs really land and moves each key's touch spot to match. Words you keep go into your dictionary, so dictation spells them right too, on every device. The ✨ button fixes what you typed, with Undo.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <b>Private by design</b><br>
      No account, no subscription, no Tokalot server. Pick one of three privacy levels, up to "Most private", where nothing leaves the phone. Dictation goes only to the providers you pick, with your keys.
    </td>
    <td valign="top">
      <b>Works offline</b><br>
      An on-device speech model works with no internet and takes over if a service is down or out of free quota, so you always get your words.
    </td>
    <td valign="top">
      <b>Fast and cheap</b><br>
      Groq Whisper and GPT-OSS by default. Groq's free tier covers most people; heavy use costs cents. Tokalot picks the newest models by itself, and long dictations are sent in pieces while you talk.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <b>History you can search</b><br>
      Every dictation with playback, the original transcript and one-tap copy. A failed or cancelled recording is kept so you can transcribe it again.
    </td>
    <td valign="top">
      <b>No text box needed</b><br>
      On Android, a Quick Settings tile or both volume keys (Android 11+) start a dictation from anywhere. Once your words are pasted, the clipboard goes back to what it held before.
    </td>
    <td valign="top">
      <b>Yours to keep</b><br>
      One-file backup and restore, in-app updates with a changelog, light and dark themes, word stats, and optional sync of your dictionary, snippets, styles, notes, settings and (if you want) dictation history between devices.
    </td>
  </tr>
</table>

## Get started

### Android

1. **Install.** Open the [download page](https://sidewinderzz.github.io/tokalot/) on your phone, tap **Download for Android** and open the file. Want new features early? Install the [beta](https://github.com/sidewinderzz/tokalot/releases/download/android-beta/Tokalot-beta.apk) instead, or turn on **Get beta updates** under Settings › About.
2. **Add a key.** Get a free key at [console.groq.com/keys](https://console.groq.com/keys) and paste it in Tokalot's ☰ Settings.
3. **Allow the mic and turn on the accessibility switch.** The app explains exactly what that permission is used for before it takes you there.
4. **Talk.** Tap any text box, then tap the floating button.

Want a keyboard that does the same? Turn on **Tokalot Keyboard** under Settings › Keyboard. It types like Gboard (autocorrect, swipe typing, emoji), with the mic and an AI fix button on its suggestion bar, and the floating button steps aside while it's up.

No text box? Add the **Dictate** tile to Quick Settings: your words go into the text box if there is one, or onto the clipboard if not. Turn on **Voice notes (beta)** under Settings › Recording & look to keep each dictation as a note instead.

> [!NOTE]
> Android and Play Protect show strong warnings for any app installed outside the Play Store that uses the accessibility permission, because that permission is powerful. That's expected. Everything Tokalot does is in this repo for you to read, and every release is built and signed by GitHub Actions from this code.

### Windows

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/features/desktop-dark.webp">
    <img src="docs/features/desktop.webp" alt="Tokalot for Windows: the Home page with this month's stats and dictation history" width="80%">
  </picture>
</p>

1. **Install.** Download [TokalotSetup.exe](https://github.com/sidewinderzz/tokalot/releases/download/desktop/TokalotSetup.exe) and run it. On a Windows on ARM PC (Snapdragon), use [TokalotSetup-arm64.exe](https://github.com/sidewinderzz/tokalot/releases/download/desktop/TokalotSetup-arm64.exe) instead; an x64 copy already installed there moves itself to the ARM64 build at its next update. Tokalot then lives in the tray and updates itself.
2. **Add a key.** Get a free key at [console.groq.com/keys](https://console.groq.com/keys) and paste it under Settings › API keys.
3. **Talk.** Click into any text box, hold **Ctrl+Win** while you talk, and let go. Tap Ctrl+Win once for hands-free and tap again to finish. Esc cancels.

No text box? Turn on **Voice notes (beta)** in Settings, then hold **Ctrl+Shift+Win** (or pick *New voice note* in the tray menu): each dictation is saved as a note and copied to the clipboard.

> [!NOTE]
> Windows may show "Windows protected your PC" because the installer isn't code-signed yet. Click **More info → Run anyway**. Every release is built by GitHub Actions from this code.

### Linux (beta)

A port of the Windows app, for X11 and Wayland desktops on 64-bit Intel/AMD and ARM64 (such as a Raspberry Pi 4/5): hold **Ctrl+Super** and talk. Get it from the [download page](https://sidewinderzz.github.io/tokalot/?get=linux) ([ARM64 here](https://sidewinderzz.github.io/tokalot/?get=linux-arm)) and follow [linux/README.md](linux/README.md). It needs two one-time permissions, which the app shows you with a Copy button.

> [!WARNING]
> The Linux build has only been run under WSL so far, not on a real Linux desktop. Recording, pasting, the tray icon and the on-screen indicator may need fixes on your setup. If you try it, please open an issue with your distro, desktop and the output of `Tokalot --diagnose`.

### Linux mobile

The ARM64 mobile bundle includes the Linux dictation app and an optional
Wayland touch keyboard. Swipe and English autocorrect run on the device.
Autocorrect reads the active field's surrounding text on Wayland so it can fix
a word at Space. The Mic key uses the Linux app's existing dictation settings
and privacy controls. See [Linux mobile setup](linux/mobile/README.md).

### Mac (experimental)

A port of the Linux app for Macs with Apple silicon (M1 or newer) on macOS 15 or newer: hold **Ctrl+Cmd** and talk. Get it from the [download page](https://sidewinderzz.github.io/tokalot/?get=mac), move Tokalot.app to Applications and follow [mac/README.md](mac/README.md). The app isn't signed by Apple yet, so the first start needs **System Settings › Privacy & Security › Open Anyway**, and it asks for three permissions (Input Monitoring, Accessibility, Microphone), which the app shows you with a button to each.

> [!WARNING]
> The Mac build has only been run on GitHub's build machines, never by a person on a real Mac. The shortcut, the microphone, pasting, the permission prompts, the menu-bar icon and the recording indicator have not been tried by hand and may need fixes. If you try it, please comment on the ["Mac testers wanted" issue](https://github.com/sidewinderzz/tokalot/issues/6) with your Mac, macOS version and the output of `Tokalot --diagnose`.

## Let Claude read your notes (optional)

The Windows, Linux and Mac apps can act as an MCP server, so an AI assistant on the same computer (Claude Desktop, Claude Code, or any app that speaks MCP) can list, search and read your voice notes, with their summaries and index. It's read-only and off by default. Turn on **Settings › AI assistants › Let AI assistants read my notes**, then press **Copy setup**:

- **Claude Desktop:** Settings › Developer › Edit Config, paste it into `claude_desktop_config.json` (merge it with anything already under `mcpServers`) and restart Claude.
- **Claude Code:** `claude mcp add tokalot-notes -- "<path to Tokalot>" --mcp`

Notes from your phone are included once they sync to that computer. Turning the switch off cuts access straight away, even for an assistant that is already connected.

## What it costs

Tokalot is free. You pay your AI providers directly, at their rates:

| | Typical monthly cost for heavy use |
|---|---|
| Groq (default) | Free tier covers most people; paid is a few cents |
| Claude Haiku for cleanup | Around a dollar |
| On-device only | $0, fully offline |

<sub>Estimates for roughly 40,000 spoken words over 7 weeks, from each provider's list prices. The app tracks your own usage and estimated cost under Settings › Usage.</sub>

## Privacy

- **Linux mobile keyboard:** Wayland surrounding text is held in memory to correct the word before the cursor. It is never saved or sent. The mobile build uses cloud speech recognition with your API key. Swipe and autocorrect stay on the device.
- **Android:** the accessibility permission is used only to notice when the keyboard is open on a text box, to know which app you're in, and to put your words into that text box. Tokalot doesn't read your messages, and it skips password fields. If you turn on the keyboard's optional "Codes from texts", Android lets it see new notifications only to spot a sign-in code; the code stays in memory for a few minutes on the phone and is never saved or sent. "Paste new screenshots" uses photo access only to show your newest screenshot on the keyboard's bar.
- **Windows:** the Ctrl+Win listener only watches for that shortcut; it never records your typing. API keys are encrypted with your Windows account. Dictated text is kept out of Windows clipboard history, and whatever you had copied before is put back after the paste.
- **Android keyboard:** Tokalot Keyboard keeps what it learns from your typing (which words you use, and what follows what) on the phone only, never in sync or backups, and learns nothing in password fields or incognito tabs. Its clipboard list stays on the phone too, keeps unpinned items for an hour, and skips anything copied from a password box or marked private. Typed text only leaves the phone when you tap ✨ to fix it, and then only to your cleanup service. A word it learns goes into your dictionary, which syncs like any other dictionary word. GIFs and stickers are off until you turn them on; then what you search there, and which ones you send, go to [KLIPY](https://klipy.com) with a random ID made for that phone.
- History, recordings, settings and keys live only on your device. Backups leave out your API keys unless you choose to include them.
- Audio and text go only to the speech and cleanup services you picked, using your keys. A cleanup request also carries the name of the app you're dictating into, your dictionary words and, on Android, whether the cursor is in the middle of a sentence (never the text around it), so the model can match the style, spelling and capitals. With Terminal commands (beta) on, a request made in a terminal also carries what the command has to fit: on Linux your distribution's name, its package manager, your login shell and which handy command-line tools are installed; on a Mac your macOS version, the chip, your login shell, whether Homebrew or MacPorts is there and those same tools; in Termux on Android your Android version, the processor type and whether Termux:API is installed (never your files or what the terminal shows). With on-device speech recognition and cleanup turned off, nothing you say leaves your device.
- Sync is optional and off by default. It works through one small file that you keep in a folder you already sync (Google Drive, OneDrive, Dropbox, Syncthing); there is no Tokalot account or server. Recordings are never put in it; API keys and dictation history (the newest 1,000 dictations, as text) only if you turn those on. Settings sync too, except the few that belong to one device (the on-device model, how long recordings are kept, where the indicator sits). Each device adds its own word, dictation and clean-up counts per month (under a random id and the device's name), so every app can show the total across all your devices.
- Letting AI assistants read your notes is optional and off by default. Only apps on that computer can use it, it can only read notes (never change them), and what the assistant does with them is up to that assistant and its provider.
- The apps check GitHub for new releases. There are no Tokalot servers, accounts or tracking.

<details>
<summary><b>Building from source and releasing</b></summary>
<br>

**Android** (`app/`). Requirements: JDK 17, Android SDK 34, NDK 26.1.10909125, CMake 3.22.1. Then:

```sh
gradle assembleRelease
```

For a public beta, put `[beta]` in a commit message on any branch (or run the Build APK workflow by hand with *beta* ticked): it replaces the `android-beta` pre-release, versioned `<versionName>-beta.<run>`, which only phones with Get beta updates on are offered.

To release, bump `versionCode` and `versionName` in `app/build.gradle.kts`, add a `## <version>` section at the top of [`app/src/main/assets/CHANGELOG.md`](app/src/main/assets/CHANGELOG.md) (a unit test checks it's there), and push to `main`. The workflow publishes a signed Release for that version with that section as its notes, and installed copies offer it as an update, with the changes under the banner's "What's new". Releases are signed with a key stored as repository secrets (`TOKALOT_KEYSTORE_BASE64`, `TOKALOT_KEYSTORE_PASSWORD`). It's never committed. Forks without those secrets still build, signed with a throwaway debug key.

GIFs and stickers work without each user getting a key if the build has one: create a key for Tokalot at [partner.klipy.com](https://partner.klipy.com), ask for production access there (a test key allows 100 requests an hour, for everyone together), and store it as the repository secret `KLIPY_KEY`. Anyone can read a key out of an APK, so use one made only for this, with ads off. Builds without it ask each user for their own.

**Windows** (`windows/Tokalot.Desktop`). Requirements: the .NET 10 SDK. Then:

```sh
dotnet publish windows/Tokalot.Desktop -c Release -r win-x64 --self-contained
```

Use `-r win-arm64` for Windows on ARM. CI builds both, and checks the ARM64 one on a Windows on ARM machine.

To release, bump `<Version>` in `Tokalot.Desktop.csproj` and push to `main`. The workflow publishes `desktop-v<version>` and refreshes the rolling `desktop` release that the installer links and the in-app updater use (x64 and ARM64 each have their own update channel there). `Tokalot.exe --screenshots <folder>` renders every page with sample data, which is how the screenshots here are made.

**Linux** (`linux/Tokalot.Linux`, which also compiles the shared code in `windows/Tokalot.Desktop/Core`). Requirements: the .NET 10 SDK. Then:

```sh
dotnet publish linux/Tokalot.Linux -c Release -r linux-x64 --self-contained
```

Use `-r linux-arm64` for ARM64. CI builds and tests both, each on its own kind of machine.

To release, bump `<Version>` in `Tokalot.Linux.csproj` and push to `main`. The workflow publishes `linux-v<version>` as a pre-release.

**Mac** (`mac/Tokalot.Mac`, which also compiles the shared code in `windows/Tokalot.Desktop/Core` and the Linux app's interface). Requirements: the .NET 10 SDK, on a Mac. Then:

```sh
dotnet publish mac/Tokalot.Mac -c Release -r osx-arm64 --self-contained
```

To release, bump `<Version>` in `Tokalot.Mac.csproj` and push to `main`. The workflow assembles and checks `Tokalot.app` on a macOS build machine and publishes `mac-v<version>` as a pre-release.

GitHub Actions builds every push and runs the Android unit tests.

</details>

## Credits

On-device speech recognition uses [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT), through [Whisper.net](https://github.com/sandrohanea/whisper.net) on Windows, Linux and Mac. The Linux and Mac interface uses [Avalonia](https://github.com/AvaloniaUI/Avalonia). Audio on Windows uses [NAudio](https://github.com/naudio/NAudio), and installs and updates use [Velopack](https://github.com/velopack/velopack). Headings use [EB Garamond](https://github.com/octaviopardo/EBGaramond12) (SIL Open Font License). The Android keyboard's word list comes from the [Android Open Source Project](https://source.android.com/) (Apache 2.0), its swipe typing is adapted from [FlorisBoard](https://github.com/florisboard/florisboard) (Apache 2.0), and its emoji names and keywords come from [unicode-emoji-json](https://github.com/muan/unicode-emoji-json) and [emojilib](https://github.com/muan/emojilib) (MIT).

## License

[MIT](LICENSE). Use it, change it, share it. Contributions welcome.
