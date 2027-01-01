# Tokalot for Linux (beta)

Voice typing for any app. Hold **Ctrl+Super** and talk, let go, and the cleaned-up text is pasted
where your cursor is. Tap Ctrl+Super once for hands-free (tap again to finish). **Esc** cancels.
It is the same app as Tokalot for Windows: same screens, same settings file, and backups move
between the two.

Works on X11 and Wayland sessions, 64-bit Intel/AMD. You do not need .NET, and the app itself is
just a folder. It does lean on a few things from the system, nearly all of which a normal desktop
already has (see "What it needs from the system").

## Install

1. Download `Tokalot-linux-x64-<version>.tar.gz` (Intel/AMD) or `Tokalot-linux-arm64-<version>.tar.gz`
   (ARM64, such as a Raspberry Pi 4/5; `uname -m` prints `aarch64` there) from the project's GitHub
   Releases page (https://github.com/sidewinderzz/tokalot/releases, the release tagged `linux-v<version>`)
   and unpack it somewhere it can stay, for example:

   ```
   mkdir -p ~/.local/opt && tar -xzf Tokalot-linux-*.tar.gz -C ~/.local/opt
   ```

2. Give your user the two permissions below (once), then **log out and back in**.
3. Start it: `~/.local/opt/Tokalot/Tokalot`. On first start it adds itself to your app menu and to
   your login apps (you can turn "Start at login" off in Settings).
4. Open Settings, paste a free Groq API key (or download the 60 MB offline model), click into any
   text box, hold Ctrl+Super and talk.

`Tokalot --diagnose` prints what works on your machine and the exact command for anything that
doesn't. Run it if something isn't working.

## The two permissions

Linux has no one way for an app to see a global shortcut or to press a key that works on both X11
and Wayland, so Tokalot uses the kernel's own input devices. Both need group membership.

**1. Seeing Ctrl+Super** (reading the keyboard devices in `/dev/input`):

```
sudo usermod -aG input $USER
```

**2. Pressing Ctrl+V for you** (a virtual keyboard through `/dev/uinput`):

```
echo 'KERNEL=="uinput", GROUP="input", MODE="0660", OPTIONS+="static_node=uinput"' | sudo tee /etc/udev/rules.d/60-tokalot-uinput.rules && sudo udevadm control --reload-rules && sudo udevadm trigger
```

Then log out and back in (group changes only apply to new logins). Settings › Setup shows a green
"Working" for both when they are in place, and the same commands with a Copy button when not.

What this means, plainly: a member of the `input` group can read every key typed on the machine,
and with the udev rule can also press keys as if typed. So can any program running as you once you
are in the group, not only Tokalot. On X11 programs could already do both; on Wayland this is a
real loosening.

What Tokalot itself does with it: it follows Ctrl, Super, Shift and Alt (down or up) and Esc. While
the shortcut is held, or a recording or transcription is under way, it also notices *that* some
other key was pressed (so Ctrl+Super+arrow stays a desktop shortcut and doesn't start dictation),
and whether that key was Z (Ctrl+Super+Z puts your own wording back after a polished dictation), not
which text you type. Nothing it sees is stored or logged. A recording can't be started while the
screen is locked or another user is switched in, and a hands-free recording that is running when
that happens is stopped within a few seconds (what you said is kept in history). Its virtual keyboard can only press Ctrl, Shift,
V, Z and Insert.

If you would rather not grant the first permission, Tokalot still works by clicking the small
indicator at the edge of the screen. Without the second, text is copied to the clipboard and you
press Ctrl+V yourself; `xdotool` (X11) or `wtype` (Sway, Hyprland and similar; not GNOME or KDE)
are used instead if installed. `ydotool` is not a way round it: it needs `/dev/uinput` too, though
its daemon may already have that access.

## What it needs from the system

| Needed for | What | Usually already there? |
| --- | --- | --- |
| Running at all | glibc 2.34 or newer (Ubuntu 22.04, Debian 12, Fedora 35 and later), X11 or XWayland, fontconfig | Yes |
| The offline speech model | `libgomp.so.1` (package `libgomp1` on Debian/Ubuntu, `libgomp` on Fedora, `gcc-libs` on Arch) | Usually; `Tokalot --diagnose` says if it is missing. Not needed if you only use Groq/OpenAI |
| Microphone | any one of `pw-record` (PipeWire), `parec` (pulseaudio-utils), `arecord` (alsa-utils) | Yes on Ubuntu, Fedora, most desktops |
| Feedback tones, playing recordings | any one of `pw-play`, `paplay`, `aplay` | Yes |

Optional:

| Tool | What it adds |
| --- | --- |
| `secret-tool` (libsecret-tools) | API keys go in your login keyring instead of a private file (`~/.config/Tokalot/keys.json`, mode 0600) |
| `wl-clipboard` (`wl-copy`, `wl-paste`) | **Needed for automatic pasting on KDE and other non-GNOME Wayland desktops.** Without it Tokalot only copies there and asks you to press Ctrl+V, because its own clipboard may not reach Wayland apps |
| `xdotool`, `wtype` | Fallback for pressing Ctrl+V when `/dev/uinput` isn't available (`ydotool` is tried too, but needs `/dev/uinput` itself) |
| `xclip` or `xsel` | Fallback clipboard on X11 |
| `busctl`, `journalctl` | KDE Wayland only: telling which window is in front, for per-app styles and pasting into terminals (see KDE Plasma below) |
| `ffmpeg` / `ffplay` or `mpv` | Only to play or re-transcribe recordings restored from a Windows backup (.wma / .m4a) |
| `notify-send` | A notification if the shortcut can't be set up when Tokalot starts in the background |
| An AppIndicator / tray | The tray icon (see GNOME below) |

Optional sync: Settings › Sync can keep your dictionary, snippets, styles, instructions, voice notes,
settings and word stats in one small file (`tokalot-sync.json`) that you put in a folder you already sync (Nextcloud, Dropbox,
Syncthing…). Point each device at the same file, including the Windows and Android apps. There is
no account or server; API keys and dictation history stay out of the file unless you switch
"Include API keys" or "Include dictation history" on.

Data lives in `~/.config/Tokalot` (settings, history, recordings, the offline model, `log.txt`).
The folder is private to your user (mode 0700).

## Known limits

All desktops

- Pasting presses the physical **Ctrl+V** keys. On a keyboard layout where V is somewhere else
  (Dvorak, for instance) set `TOKALOT_PASTE=shift+insert` in the environment.
- "Polish my wording" (Style page) offers Ctrl+Super+Z for a few seconds after a dictation to put
  your own words back. Tokalot does that by pressing Ctrl+Z and pasting the original. Linux lets it
  watch the keyboard but not hold a key back, so the app in front also sees your Ctrl+Super+Z; an
  app that treats that as undo too will have undone one step too many. Redo once in that app
  (usually Ctrl+Shift+Z or Ctrl+Y) to fix it. In apps where Ctrl+Z isn't undo (terminals) the swap
  doesn't work.
- After a dictation is pasted, what you had copied goes back on the clipboard: text, a picture or
  files (with `wl-clipboard` or `xclip` only the picture itself, or the list of files, comes back).
  Formatted text comes back plain. A password copied from a password manager isn't put back; the
  clipboard is left empty instead. The dictation only stays on the clipboard when Tokalot couldn't
  press the paste keys itself.
- Recordings are saved as WAV (about 2 MB a minute); the Windows app compresses them.
- No self-update yet: download the newer tar.gz and unpack it over the old folder.
- "Hidden while an app is full screen" and following the monitor you're working on only know about
  X11 (and XWayland) windows.

Wayland (GNOME, KDE and others)

- Tokalot's own windows run through XWayland. That is fine for the main window; the indicator and
  message pill are positioned by Tokalot and that should be honored, but desktops differ.
- Wayland has no general way to ask which window is in front, so Tokalot asks the desktop itself
  where it can: **KDE Plasma, Sway, Hyprland and niri** (details below). There, per-app styles are
  chosen automatically and a terminal gets Ctrl+Shift+V. On any other Wayland desktop (GNOME
  included) every dictation uses the "Everything else" style, and in a terminal the paste does
  nothing and the dictation isn't left on the clipboard (Tokalot puts back what you had copied):
  copy it from History, or start Tokalot with `TOKALOT_PASTE=ctrl+shift+v` if you mostly dictate
  into terminals.

GNOME

- GNOME has no tray unless the "AppIndicator and KStatusNotifierItem Support" extension is on
  (Ubuntu ships it enabled; Fedora doesn't). Without a tray, start Tokalot again from the app menu
  to bring its window up; Quit is at the bottom of Settings.

KDE Plasma

- On Wayland install `wl-clipboard`; until then dictations are copied but not pasted.
- The window in front is read through KWin: Tokalot loads a one-line KWin script that prints the
  window's class and title to KWin's log, runs it, removes it and reads the line back from the
  journal, about 0.2 s, while you start talking. It needs `busctl` and `journalctl` (both part of
  systemd) and permission to read the system journal (members of `wheel`, `adm` or
  `systemd-journal` have it). Without that it quietly does what GNOME does.

Sway, Hyprland, niri

- The window in front comes from `swaymsg -t get_tree`, `hyprctl activewindow -j` or
  `niri msg --json focused-window`, whichever matches the session.

X11

- Per-app styles and terminal detection work. Nothing extra to install.

How it was checked: terminal detection and the Ctrl+Shift+V paste were tried on KDE Plasma 6 on
Wayland (Arch). The Sway, Hyprland and niri readers follow what those tools print and have not been
run on those desktops, so please say if one doesn't work. `Tokalot --diagnose` shows what
Tokalot sees as the window in front ("Active-app detection").

## Terminal commands (beta)

Two switches under Settings › Style: **Terminal commands (beta)**, off until you turn it on, and
**Start commands with "shell"**, on by default. In a terminal, start with the word *shell* and what
you say becomes a shell command: describe it ("shell, show me the ten biggest files in this folder")
or speak one ("shell git commit dash m quote fix the paste bug quote" gives
`git commit -m "fix the paste bug"`). Anything that doesn't start with "shell" is dictated as normal
text, so a prompt for Claude Code or another AI tool stays as you said it. Turn the second switch off
and everything you say in a terminal becomes a command.

- It is only **pasted, never run, and Enter is never pressed**: you read it first. Tokalot adds no
  safety check of its own, so read every command, most of all one with `sudo`, `rm` or `dd`.
- It knows your system, so "shell update the system" gives `sudo pacman -Syu` on Arch and
  `sudo apt update && sudo apt upgrade` on Ubuntu. With each request Tokalot sends your cleanup AI
  your distribution's name, its package manager, your login shell and which handier command-line tools
  are installed (`fd`, `rg`, `bat`, `eza`, `duf`, `jq`…), read from `/etc/os-release` and your path.
  Nothing else about the machine leaves it.
- It uses the cleanup AI you picked, so a small model sometimes chooses a clumsy command.
- It only applies where Tokalot can tell the window in front is a terminal: X11, KDE, Sway, Hyprland
  and niri (see Wayland above). Everywhere else dictation is unchanged. It needs AI cleanup (a Groq
  or OpenAI key); with the offline model only, you get the plain transcript.
- The two switches sync between your computers when sync is on.

## Switches

| | |
| --- | --- |
| `--background` | Start in the tray without opening the window (what "Start at login" uses) |
| `--software` | Draw without the graphics card, if the window comes up blank. Automatic on X11 when a monitor uses fractional scaling (125%, 150%…), which can freeze graphics-card drawing |
| `--gpu` | Draw with the graphics card even under fractional scaling |
| `--dictate <command>` | Control the running Tokalot from a key your desktop binds (see below) |
| `--diagnose` | Print what works on this machine and exit. Add `--download-model` to also fetch and test the offline model |
| `--screenshots <folder>` | Developer tool: draw every page to PNG files with sample data. Needs no display |
| `--transcribe <audio file>` | Developer tool: run the whole dictation on a recording (16 kHz WAV is best; other formats need ffmpeg) and print the text. Add `--terminal` to dictate as if into a terminal. It counts as a dictation, so use it with `TOKALOT_DATA` set to a scratch folder |
| `TOKALOT_DATA=<folder>` | Use another data folder (a test copy that leaves your real data, keyring and autostart alone) |
| `TOKALOT_PASTE=ctrl+v \| ctrl+shift+v \| shift+insert` | Force the paste shortcut |
| `TOKALOT_CLIPBOARD=avalonia \| wl-copy \| xclip \| xsel` | Force how the clipboard is reached |

### Dictating from a key of your own

`Tokalot --dictate` needs no `input` group, so it also suits a computer or phone without a keyboard.
Tokalot must already be running (`Tokalot --background`).

- `press` and `release`: bind them to a key going down and up. Hold to talk, or tap for hands-free and tap again to finish.
- `toggle`: for desktops that only report a key press. Once to start, again to finish.
- `cancel`: what Esc does.

On Hyprland (hyprlang config), for example:

```
bind = , F9, exec, ~/.local/opt/Tokalot/Tokalot --dictate press
bindr = , F9, exec, ~/.local/opt/Tokalot/Tokalot --dictate release
```

## Building

Needs the .NET 10 SDK. From the repository root:

```
dotnet build linux/Tokalot.Linux -r linux-x64
dotnet publish linux/Tokalot.Linux -c Release -r linux-x64 --self-contained -o publish/Tokalot
```

The project is `linux/Tokalot.Linux`. It compiles the platform-neutral files in
`windows/Tokalot.Desktop/Core` directly (they are linked, not copied), so a fix to the dictation
pipeline lands in both apps. The interface is Avalonia 11, written in code like the Windows one.
It also builds with `-r win-x64`, which is only useful for running `--screenshots` on Windows.
