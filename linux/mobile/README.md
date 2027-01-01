# Tokalot on a Linux phone (experimental)

The mobile bundle contains the Linux Tokalot app and a separate native Wayland
keyboard. The keyboard uses GTK 3 and gtk-layer-shell. The .NET app starts on
the first Mic tap, then stays in the background for the next recording.
Groq, cleanup styles, and history use the normal Linux app settings.
The mobile build ships without the offline speech engine and needs an internet
connection and API key for dictation.

## Use the bundle

1. Unpack the ARM64 mobile archive or install the Arch package.
2. Open **Tokalot Mobile** and set the Groq key under Settings. Quit an older
   tray instance before switching builds. If the desktop build starts at
   login, turn that setting off in the desktop build first. The mobile
   launcher uses the same Tokalot data directory and starts dictation on demand.
3. Start `./tokalot-mobile --keyboard` from the unpacked folder, or
   `tokalot-mobile --keyboard` from an installed package. The compositor
   allows one input method per seat, so stop the existing keyboard before
   starting another. Start it temporarily in an unlocked session and keep the
   existing keyboard available to restart.
4. Focus a text field. In XWayland apps such as the Tokalot window, double-tap
   Omamobile's home pill to open the keyboard manually. The keyboard exports
   `sm.puri.OSK0` for the pill and the quick-settings toggle. Tap keys or swipe across English US QWERTY. Tap **Mic**
   to start or finish a dictation. The dictation app asks the running Tokalot
   keyboard to send the paste shortcut, so Hyprland can reuse its active
   virtual device. **Hide** dismisses the keyboard until a new
   focus. In an app without Wayland text-input support, `--keyboard --always`
   gives manual tap typing and swipe via virtual keys.

The compositor needs layer-shell, virtual-keyboard-v1 and input-method-v2.
Wayland text-input apps that report surrounding text get conservative
autocorrect when Space is pressed. English swipe and correction use Tokalot's
English dictionary. Linux swipe scores sampled paths and word frequency and
has no Android neural model or sentence ranking. Private fields disable
swipe, correction and dictation in automatic mode. Terminal fields take taps
and dictation without swipe or autocorrect. Manual mode cannot detect
field sensitivity.

The keyboard reads the active XKB source from
`org.gnome.desktop.input-sources`, including live language changes, and
honors Omamobile's keyboard enable setting, and takes its colors from Omamobile's generated
`${XDG_STATE_HOME:-~/.local/state}/omamobile/keyboard.css` at launch.
**Globe** opens Omamobile's language sheet. XKB languages provide tap typing.
The mobile build does not interpret custom squeekboard YAML overlays. Swipe,
autocorrect and the Mic key are supported. Android features tied to its IME,
such as GIFs, clipboard history and personal keyboard learning, stay in
the Android app.

## Build and package

Build on the target architecture or in an ARM64 environment. The keyboard
build needs GTK 3, gtk-layer-shell, libwayland, libxkbcommon, zlib, a C compiler,
pkg-config and wayland-scanner. The app needs the .NET SDK and uses the
existing self-contained Linux publish.

```sh
make -C linux/mobile
dotnet publish linux/Tokalot.Linux -c Release -r linux-arm64 --self-contained -p:TokalotMobile=true -o /tmp/tokalot-publish
linux/mobile/package /tmp/tokalot-publish linux/mobile/build/tokalot-keyboard /tmp/mobile/Tokalot
tar -C /tmp/mobile -czf Tokalot-linux-mobile-arm64-0.34.0.tar.gz Tokalot
```

On Arch Linux ARM, place that tarball next to `arch/PKGBUILD`, run
`updpkgsums` and `makepkg`, then install the resulting package with
`pacman -U`. The package only adds files. Session selection stays with the
owner's existing keyboard launcher.

## Omamobile integration

First confirm both tap and swipe typing, Space autocorrect, Groq from the
physical microphone, and Wayland app focus on an unlocked phone. Also check
the compact window and whether the installed PipeWire, wtype and clipboard
tools work. Compare keyboard idle memory against squeekboard under the same
compositor.

For an Omamobile contribution, ship a small package recipe pinned to the Tokalot
release asset and checksum. Omamobile's keyboard chooser currently has an
explicit keyboard list and an early-crash fallback. Add a `tokalot-mobile`
choice with the same fallback and protect hardware-only Hyprland bindings
from its virtual keyboard (read the actual device name from `hyprctl devices`).
The layer surface uses Omamobile's existing `osk` namespace. Verify the lock
screen and fallback before
enabling it in autostart. Keep Tokalot's code and builds in Tokalot.
