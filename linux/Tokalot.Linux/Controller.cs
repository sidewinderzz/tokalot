using System;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Avalonia.Controls;
using Avalonia.Threading;
using Tokalot.Desktop.Core;
using Tokalot.Desktop.Platform;
using Tokalot.Desktop.UI;

namespace Tokalot.Desktop;

/**
 * The hotkey → record → transcribe → paste loop, shared by the Linux and Mac apps (the shortcut
 * is Ctrl+Super on Linux and Ctrl+Cmd on a Mac; Host.Shortcut names it).
 *   Hold the shortcut: records while held, finishes on release.
 *   Tap it (under 350 ms): hands-free; tap again to finish. Esc cancels either way.
 *   The shortcut plus another key quickly (a desktop shortcut): quietly cancels, so shortcuts keep working.
 */
public sealed class Controller : IDisposable
{
    // Starting: the microphone is being opened in the background (which can take seconds on Linux).
    internal enum State { Idle, Starting, Recording, Processing }

    private const int TapMs = 350;          // shorter press = hands-free
    private const int ShortcutWindowMs = 600; // another key this soon = a desktop shortcut, not dictation
    private const int AutoStopSeconds = 30;
    private const int RevertSeconds = 8;
    private const int MicRetrySeconds = 5;  // after no microphone would start, presses this soon say so at once
    private string? plainText;             // the user's own wording for the last (polished) dictation
    private long? plainEntry;
    private ActiveApp? plainApp;
    private DateTime revertUntil;          // the shortcut plus Z puts it back until then

    private readonly Dispatcher ui = Dispatcher.UIThread;
    private readonly HotkeyHook hook;
    private readonly Recorder recorder = new();
    private readonly Dictation dictation = new();
    private readonly Pill pill;               // short messages (desktop only; kept unshown on mobile for AnyWindow)
    private readonly IndicatorWindow? indicator;
    private static bool MobileBuild => !ModelManager.Supported;
    private readonly DispatcherTimer tick;
    private readonly DispatcherTimer levelTick;
    private readonly object watchLock = new();
    private readonly System.Collections.Generic.List<Action<string>> watchers = new();
    private string watchLine = "idle";
    private int sayToken;
    private State state = State.Idle;
    private bool handsFree;
    private bool byCommand;                // started by Command, so the keyboard can't say whether it is still held
    private bool ignoreNextRelease;
    private DateTime pressedAt;
    private DateTime? releasedAt;          // the shortcut was let go while the microphone was still starting
    private DateTime micFailedAt = DateTime.MinValue;
    private bool micOpening;
    private ActiveApp? app;
    private Task<ActiveApp?>? appLookup;   // which app has focus, found in the background while recording
    private CancellationTokenSource? work; // the transcription in progress, so Esc can stop it
    private bool userCancelled;

    public Controller()
    {
        pill = new Pill(() => 0);
        if (!MobileBuild)
        {
            indicator = new IndicatorWindow(() => recorder.Level);
            indicator.Clicked += OnClicked;
        }
        TextInjector.Init();
        hook = new HotkeyHook();
        hook.Pressed += () => ui.Post(OnPressed);
        hook.Released += () => ui.Post(OnReleased);
        hook.KeyWhileHeld += vk => ui.Post(() => OnOtherKey(vk));
        hook.Escape += () => ui.Post(() => { if (state == State.Processing) CancelWork(); else Cancel(true); });
        tick = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(250) };
        tick.Tick += (_, _) => Tick();
        levelTick = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(66) }; // ~15 Hz while listening
        levelTick.Tick += (_, _) => { if (state == State.Recording) Broadcast($"listening {recorder.Level.ToString("0.000", System.Globalization.CultureInfo.InvariantCulture)}"); };
    }

    public bool HotkeyWorks => hook.Installed;

    /** No keyboard is attached (a phone): the shortcut can't be used, so nothing should ask for the permission to see it. */
    public bool NoKeyboard => hook.NoKeyboard;

    /** Where the indicator is and whether it shows, for the log (diagnosing placement on new desktops). */
    internal string IndicatorState => indicator == null ? "hidden (mobile keyboard strip)" : $"{(indicator.IsVisible ? "shown" : "hidden")} at {indicator.ScreenBounds} ({indicator.Dock}, {indicator.Mode})";

    internal Window AnyWindow => pill;

    /** Re-reads the indicator's style, edge and idle visibility (after a Settings change). */
    public void RefreshIndicator() => indicator?.ApplySettings();

    /** Subscribes a show.sock "watch" connection and returns the current line immediately. */
    internal string SubscribeWatch(Action<string> send)
    {
        lock (watchLock)
        {
            watchers.Add(send);
            return watchLine;
        }
    }

    internal void UnsubscribeWatch(Action<string> send)
    {
        lock (watchLock) watchers.Remove(send);
    }

    private void Broadcast(string line)
    {
        Action<string>[] copy;
        lock (watchLock)
        {
            watchLine = line;
            if (watchers.Count == 0) return;
            copy = watchers.ToArray();
        }
        foreach (var send in copy)
        {
            try { send(line); } catch { }
        }
    }

    private static string SingleLine(string text) => text.Replace('\r', ' ').Replace('\n', ' ').Trim();

    private void SetMode(IndicatorView.Mode mode)
    {
        if (MobileBuild)
        {
            if (mode == IndicatorView.Mode.Listening)
            {
                levelTick.Start();
                Broadcast($"listening {recorder.Level.ToString("0.000", System.Globalization.CultureInfo.InvariantCulture)}");
            }
            else
            {
                levelTick.Stop();
                Broadcast(mode == IndicatorView.Mode.Working ? "working" : "idle");
            }
            return;
        }
        indicator!.SetMode(mode);
    }

    private void Say(string text, int ms)
    {
        wordsShown = false; // the message takes the pill's place
        if (MobileBuild)
        {
            var token = ++sayToken;
            Broadcast("say " + SingleLine(text));
            _ = Task.Delay(Math.Clamp(ms, 1500, 4000)).ContinueWith(_ =>
            {
                lock (watchLock)
                {
                    if (token == sayToken && watchLine.StartsWith("say ")) watchLine = "idle";
                }
            });
            return;
        }
        pill.FlashNear(text, indicator!.ScreenBounds, indicator.Dock, ms);
    }

    /** A reminder of how hands-free works. It has an X; once closed it never shows again (Settings can bring it back). */
    private void Hint(string text, int ms)
    {
        if (MobileBuild) return;
        var s = Settings.Current;
        if (s.HideHandsFreeHint) return;
        pill.HintNear(text, indicator!.ScreenBounds, indicator.Dock, ms, () => { s.HideHandsFreeHint = true; s.Save(); });
    }

    private void OnPressed()
    {
        if (state == State.Recording && handsFree)
        {
            ignoreNextRelease = true;
            Finish();
            return;
        }
        if (state != State.Idle) return;
        Begin(handsFreeMode: false);
    }

    /** Clicking the indicator: start hands-free, or finish. Focus stays in your app. */
    private void OnClicked()
    {
        if (state == State.Recording) { Finish(); return; }
        if (state == State.Processing) { CancelWork(); return; }
        if (state != State.Idle) return;
        Begin(handsFreeMode: true);
    }

    /** What a command does, given what is going on (see Command). */
    internal enum Act { None, Hold, HandsFree, LetGo, Finish, Cancel }

    /** The words Command takes. */
    internal static readonly string[] Commands = { "press", "release", "toggle", "cancel" };

    internal static Act ActFor(string command, State state, bool handsFree, bool byCommand) => (command, state) switch
    {
        ("press", State.Idle) => Act.Hold,
        // Also when it isn't hands-free: the release went missing, and this press must not leave the microphone on.
        ("press", State.Recording) when handsFree || byCommand => Act.Finish,
        ("release", State.Starting or State.Recording) when byCommand && !handsFree => Act.LetGo,
        ("toggle", State.Idle) => Act.HandsFree,
        ("toggle", State.Starting) when byCommand => Act.Cancel,
        ("toggle", State.Recording) => Act.Finish,
        ("cancel", not State.Idle) => Act.Cancel,
        _ => Act.None,
    };

    /**
     * Dictation driven from outside (a key the desktop binds, a phone's mic key) instead of by the shortcut.
     * "press" and "release" act like the shortcut going down and up, so a quick tap is hands-free;
     * "toggle" starts hands-free or finishes; "cancel" is Esc.
     */
    internal void Command(string command)
    {
        // On mobile, a double tap while starting must not silently cancel; X sends "cancel".
        if (MobileBuild && command == "toggle" && state == State.Starting) return;
        switch (ActFor(command, state, handsFree, byCommand))
        {
            case Act.Hold: Begin(handsFreeMode: false, command: true); break;
            case Act.HandsFree: Begin(handsFreeMode: true, command: true); break;
            case Act.LetGo:
                if (state == State.Starting) releasedAt = DateTime.UtcNow;
                else Released(DateTime.UtcNow);
                break;
            case Act.Finish: Finish(); break;
            case Act.Cancel: if (state == State.Processing) CancelWork(); else Cancel(true); break;
        }
    }

    /**
     * Opens the microphone off the window's thread (trying each recorder program can take seconds when
     * none answers) and starts listening. A release, Esc or desktop shortcut that comes meanwhile is
     * handled once the microphone is open.
     */
    private async void Begin(bool handsFreeMode, bool command = false)
    {
        if (micOpening) return; // a start that was cancelled is still finishing
        if (!ModelManager.Supported && !Settings.Current.CloudSttReady)
        {
            Say("Choose Groq and add its key in Settings › Speech & AI.", 4500);
            return;
        }

        // Finding the focused app can mean starting a helper program; it runs beside the recording and is
        // only needed once the recording is over.
        app = null;
        appLookup = Task.Run(AppDetect.Detect);
        // Timed before the microphone opens (which can take half a second): a short hold must not be
        // measured from when the mic was ready and so be taken for a tap.
        pressedAt = DateTime.UtcNow;
        recorder.CueSamples = Settings.Current.Sounds ? Recorder.SampleRate * 6 / 10 : 0;
        state = State.Starting;
        if (MobileBuild) Broadcast("starting");
        handsFree = handsFreeMode;
        byCommand = command;
        releasedAt = null;
        hook.Listening = true; // so Esc is reported while the microphone starts
        // No microphone would start a moment ago: say so straight away instead of trying them all again.
        bool started = false;
        micOpening = true;
        try
        {
            started = (DateTime.UtcNow - micFailedAt).TotalSeconds >= MicRetrySeconds && await Task.Run(recorder.Start);
            if (state != State.Starting)
            {
                // Cancelled (Esc, a desktop shortcut) while the microphone was starting.
                if (started) await Task.Run(recorder.Stop);
                return;
            }
        }
        finally { micOpening = false; }
        if (!started)
        {
            micFailedAt = DateTime.UtcNow;
            state = State.Idle;
            hook.Listening = false;
            Sounds.Play(Sounds.Kind.Error);
            Say(Host.MicProblem(), 4000);
            return;
        }
        micFailedAt = DateTime.MinValue;
        state = State.Recording;
        dictation.WarmUp();
        live = LiveStt.Usable(Settings.Current) ? new LiveStt(Settings.Current) : null;
        draft = "";
        if (live != null && Settings.Current.LiveWords) live.Progress = t => ui.Post(() => ShowWords(t));
        Sounds.Play(Sounds.Kind.Start);
        SetMode(IndicatorView.Mode.Listening);
        tick.Start();
        if (handsFree) Hint(byCommand ? "Listening · same again to finish" : $"Listening · click again or press {Host.Shortcut} to finish", 3500);
        // Let go while the microphone was starting: a tap or a hold, measured from when it really happened.
        else if (releasedAt is { } r) Released(r);
    }

    private void OnReleased()
    {
        if (ignoreNextRelease) { ignoreNextRelease = false; return; }
        if (byCommand) return; // only a "release" command ends what a command started
        if (state == State.Starting && !handsFree) { releasedAt = DateTime.UtcNow; return; }
        if (state != State.Recording || handsFree) return;
        Released(DateTime.UtcNow);
    }

    private void Released(DateTime at)
    {
        if ((at - pressedAt).TotalMilliseconds < TapMs)
        {
            handsFree = true;
            Hint(byCommand ? "Hands-free · tap again to finish" : $"Hands-free · {Host.Shortcut} to finish · Esc to cancel", 3500);
            return;
        }
        Finish();
    }

    private void OnOtherKey(int vk)
    {
        // The shortcut plus Z just after a polished dictation: put the user's own wording back.
        if (vk == HotkeyHook.KeyZ && plainText != null && DateTime.UtcNow < revertUntil)
        {
            if (state == State.Recording && !handsFree && !byCommand) Cancel(false); // the press also started a recording
            if (state == State.Idle) Revert();
            return;
        }
        if (state is not (State.Recording or State.Starting) || handsFree || byCommand) return;
        // Shortcut+D, Shortcut+Arrow, etc.: the user meant a desktop shortcut.
        if ((DateTime.UtcNow - pressedAt).TotalMilliseconds < ShortcutWindowMs) Cancel(false);
    }

    private void Tick()
    {
        if (state != State.Recording) { tick.Stop(); return; }
        var s = Settings.Current;
        live?.Feed(recorder); // long dictations: send what's been said so far at each pause
        // With nothing on the keyboard to check, a held command is watched like a hands-free recording.
        var unheld = handsFree || byCommand;
        // Locked, or another user switched in, while a hands-free recording runs: stop, and keep what was said.
        // (Asked off the window's thread, every couple of seconds. Always "usable" where there is no loginctl.)
        if (unheld && !sessionCheck && (DateTime.UtcNow - sessionAsked).TotalSeconds > 2)
        {
            sessionCheck = true;
            sessionAsked = DateTime.UtcNow;
            Task.Run(() => Session.Usable).ContinueWith(t =>
            {
                var usable = t.Status != TaskStatus.RanToCompletion || t.Result;
                ui.Post(() =>
                {
                    sessionCheck = false;
                    if (!usable && state == State.Recording && (handsFree || byCommand)) Cancel(true);
                });
            });
        }
        // In hold mode, ask the keyboards what is really held, in case a key-up never arrived.
        if (!unheld) hook.Poll();
        if (recorder.Died)
        {
            // The recorder program quit (microphone unplugged, sound server restarted): keep what was heard.
            Say("The microphone stopped. Transcribing what it heard…", 3000);
            Finish();
        }
        else if (recorder.Full)
        {
            Say("Reached the 10 minute limit. Transcribing…", 3000);
            Finish();
        }
        else if (unheld && s.AutoStop && (DateTime.UtcNow - recorder.LastVoiceAt).TotalSeconds > AutoStopSeconds)
            Finish(trimSilence: true);
        // Hold mode, but the keys are up and the release never arrived (the keyboard was unplugged mid-press).
        else if (!unheld && !HotkeyHook.ComboHeld && (DateTime.UtcNow - pressedAt).TotalMilliseconds > ShortcutWindowMs)
            Finish();
    }

    private LiveStt? live; // pieces of the current recording already sent for transcription

    /** The words so far (Show words as I talk), and whether the pill is showing them. */
    private string draft = "";
    private bool wordsShown;

    private void ShowWords(string text)
    {
        if (MobileBuild) return; // watch sends state only, never the transcript
        if (state is not (State.Recording or State.Processing) || text.Length == 0) return;
        draft = text;
        wordsShown = true;
        pill.WordsNear(text, indicator!.ScreenBounds, indicator.Dock);
    }

    /** The dictation is over: the words make way, unless a message has already replaced them. */
    private void EndWords()
    {
        if (wordsShown && !MobileBuild) pill.FadeOut();
        wordsShown = false;
        draft = "";
    }

    /** A dictation that couldn't finish: the words shown so far are copied, so they aren't lost. */
    private async Task<string> CopyDraft()
    {
        if (draft.Length == 0) return "";
        var t = draft;
        draft = "";
        return await TextInjector.Copy(t) ? " · rough draft copied" : "";
    }
    private bool sessionCheck;       // a "is the screen locked" question is out
    private DateTime sessionAsked;

    /** Stops recording without transcribing. */
    public void Cancel(bool audible)
    {
        if (state == State.Starting)
        {
            // The microphone is still opening; Begin closes it again when it's done.
            state = State.Idle;
            handsFree = false;
            hook.Listening = false;
            if (audible) Say("Cancelled", 1200);
            return;
        }
        if (state != State.Recording) return;
        var samples = recorder.Stop();
        live?.Cancel();
        live = null;
        EndWords();
        Reset();
        app = FoundApp();
        SetMode(IndicatorView.Mode.Idle);
        if (audible)
        {
            Sounds.Play(Sounds.Kind.Cancel);
            // Esc may have been meant for another app: anything longer than a few seconds is kept so it can still be transcribed.
            if (samples.Length >= Recorder.SampleRate * 3)
            {
                dictation.KeepAudio(samples, null, "Cancelled", app, cancelled: true);
                Say("Cancelled · the recording is in history", 2400);
            }
            else Say("Cancelled", 1200);
        }
    }

    /**
     * Swaps the polished text that was just pasted for the user's own wording.
     * Tokalot watches the keyboard but doesn't hold keys back, so the app in front also receives the
     * Ctrl+Super+Z (Ctrl+Cmd+Z on a Mac) that asked for this. Tokalot waits for the keys to be let go,
     * sends a plain undo to take the polished text out, then pastes the original wording.
     */
    private async void Revert()
    {
        var text = plainText;
        var id = plainEntry;
        var target = plainApp;
        plainText = null;
        if (text == null) return;
        state = State.Processing; // no new recording while keys are being sent
        try
        {
            var result = await TextInjector.Replace(text, target);
            if (result == TextInjector.Result.Pasted)
            {
                var entry = id == null ? null : History.All().FirstOrDefault(e => e.Id == id);
                if (entry != null)
                    History.Replace(new Entry
                    {
                        Id = entry.Id, Time = entry.Time, Text = text, Raw = entry.Raw, DurationMs = entry.DurationMs,
                        Cleaned = false, AppKey = entry.AppKey, AppLabel = entry.AppLabel,
                    });
                Say("Your own wording is back", 1800);
            }
            // Nothing was swapped: say what did happen instead.
            else if (result == TextInjector.Result.Copied) Say($"Your own wording is copied · press {Host.PasteKeys}", 3500);
            else Say("Couldn't reach the clipboard", 3000);
        }
        catch (Exception e) { App.Log("Revert failed: " + e.Message); }
        finally
        {
            state = State.Idle;
            App.Current.RefreshAfterDictation();
        }
    }

    /** The app found by the background look-up, if it has finished. */
    private ActiveApp? FoundApp() => appLookup is { IsCompletedSuccessfully: true } t ? t.Result : app;

    /** Stops a transcription in progress (Esc, or clicking the indicator). */
    private void CancelWork()
    {
        if (work == null) return;
        userCancelled = true;
        try { work.Cancel(); } catch { }
    }

    /** Gives up after a while even on a dead connection: a minute plus twice the recording's length. */
    private CancellationToken StartWork(int sampleCount)
    {
        work = new CancellationTokenSource();
        userCancelled = false;
        work.CancelAfter(TimeSpan.FromSeconds(60 + 2.0 * sampleCount / Recorder.SampleRate));
        hook.Listening = true; // so Esc is reported while working
        return work.Token;
    }

    private void EndWork()
    {
        hook.Listening = false;
        work?.Dispose();
        work = null;
    }

    /** Transcribes a saved recording again (one that failed or was cancelled) and copies the result. */
    public async void Retry(Entry e)
    {
        if (state != State.Idle) return;
        state = State.Processing;
        SetMode(IndicatorView.Mode.Working);
        try
        {
            var samples = await Task.Run(() => AudioStore.Load(e.Id));
            if (samples == null || samples.Length == 0) throw new InvalidOperationException("That recording couldn't be read");
            var ct = StartWork(samples.Length);
            var target = e.AppKey.Length > 0 ? new ActiveApp(e.AppKey, e.AppLabel) : null;
            var outcome = await Task.Run(() => dictation.Process(samples, target, ct: ct, entryId: e.Id));
            SetMode(IndicatorView.Mode.Idle);
            if (outcome.Text.Length > 0)
            {
                await TextInjector.Copy(outcome.Text);
                Sounds.Play(Sounds.Kind.Done);
                Say("Transcribed · copied to the clipboard", 2600);
            }
            else Say("Didn't catch anything", 1800);
        }
        catch (OperationCanceledException) when (userCancelled)
        {
            SetMode(IndicatorView.Mode.Idle);
            Say("Cancelled", 1200);
        }
        catch (Exception ex)
        {
            SetMode(IndicatorView.Mode.Idle);
            Sounds.Play(Sounds.Kind.Error);
            Say(ex is OperationCanceledException ? "Timed out" : ex.Message, 4500);
        }
        finally
        {
            EndWork();
            state = State.Idle;
            EndWords();
            App.Current.RefreshAfterDictation();
        }
    }

    private void Reset()
    {
        state = State.Idle;
        handsFree = false;
        hook.Listening = false;
        tick.Stop();
    }

    private async void Finish(bool trimSilence = false)
    {
        if (state != State.Recording) return;
        // Stopping lets the recorder hand over its last fraction of a second, which can take a moment:
        // it is done off the window's thread. The state changes first, so nothing else starts meanwhile.
        state = State.Processing;
        hook.Listening = false;
        tick.Stop();
        handsFree = false;
        var samples = await Task.Run(() => recorder.Stop());
        var lastVoice = recorder.LastVoiceSample;
        int speech = recorder.SpeechChunks, lateSpeech = recorder.LateSpeechChunks;
        // The look-up usually finished long ago. An app that isn't answering must not hold up the transcription.
        try
        {
            if (appLookup != null && await Task.WhenAny(appLookup, Task.Delay(400)) == appLookup) app = await appLookup;
        }
        catch { }

        // Auto-stop: drop the long silent tail (keep half a second after the last speech).
        if (trimSilence && lastVoice > 0)
        {
            var keep = Math.Min(samples.Length, lastVoice + Recorder.SampleRate / 2);
            samples = samples[..keep];
        }

        if (samples.Length < Recorder.SampleRate * 3 / 10)
        {
            state = State.Idle;
            SetMode(IndicatorView.Mode.Idle);
            Say(byCommand ? "Too short. Try again and talk a little longer." : $"Too short. Hold {Host.Shortcut} while you talk.", 2200);
            return;
        }
        float peak = 0;
        foreach (var v in samples) { var a = Math.Abs(v); if (a > peak) peak = a; }
        if (peak < 0.0005f)
        {
            state = State.Idle;
            SetMode(IndicatorView.Mode.Idle);
            Sounds.Play(Sounds.Kind.Error);
            Say("The mic heard nothing. Check the input device in your sound settings.", 4500);
            return;
        }

        // A quick press with nothing said: only the start tone or room noise got in, and Whisper
        // would turn that into "Thank you." Six chunks is 300 ms of sound.
        var heard = lateSpeech >= 2 || speech >= 6;
        if (!heard && samples.Length < Recorder.SampleRate * 5 / 2)
        {
            state = State.Idle;
            SetMode(IndicatorView.Mode.Idle);
            Say("Didn't catch anything", 1800);
            return;
        }

        state = State.Processing;
        Sounds.Play(Sounds.Kind.Stop);
        SetMode(IndicatorView.Mode.Working);
        var target = app;
        var early = live;
        live = null;
        if (early != null) early.LastVoice = lastVoice;
        var ct = StartWork(samples.Length);
        try
        {
            var outcome = await Task.Run(() => dictation.Process(samples, target, sparse: speech < 6, ct: ct, live: early));
            if (Dictation.LastTiming.Length > 0) App.Log("Dictation: " + Dictation.LastTiming);
            hook.Listening = false;
            var pasted = TextInjector.Result.Pasted;
            if (outcome.Text.Length > 0)
            {
                pasted = await TextInjector.Paste(outcome.Text, target);
                // The "done" tone means the text is in your app; when it could only be copied, the message says so instead.
                if (pasted == TextInjector.Result.Pasted) Sounds.Play(Sounds.Kind.Done);
                else if (pasted == TextInjector.Result.Failed) Sounds.Play(Sounds.Kind.Error);
                if (pasted != TextInjector.Result.Pasted) App.Log("Paste: " + pasted + " (keys: " + TextInjector.Method + ", clipboard: " + TextInjector.ClipboardMethod + ")");
            }
            SetMode(IndicatorView.Mode.Idle);
            // The revert only makes sense when the polished text really went into the app.
            var canRevert = outcome.Plain != null && outcome.Text.Length > 0 && pasted == TextInjector.Result.Pasted;
            plainText = canRevert ? outcome.Plain : null;
            plainEntry = outcome.EntryId;
            plainApp = target;
            revertUntil = DateTime.UtcNow.AddSeconds(RevertSeconds);
            if (outcome.Warning != null) Say(outcome.Warning, 3500);
            else if (outcome.Text.Length == 0) Say("Didn't catch anything", 1800);
            else if (canRevert) Say($"Polished · {Host.Shortcut}+Z for your own wording", RevertSeconds * 1000);
            // Tokalot couldn't press the paste shortcut itself (see Settings › Setup).
            else if (pasted == TextInjector.Result.Copied) Say(TextInjector.ClipboardNeedsWlCopy ? $"Copied · press {Host.PasteKeys} (install wl-clipboard to paste automatically)" : $"Copied · press {Host.PasteKeys}", 3500);
            else if (pasted == TextInjector.Result.Failed) Say("Couldn't reach the clipboard. The text is in Tokalot's history.", 4500);
            dictation.KeepAudio(samples, outcome.EntryId, null, target);
        }
        catch (OperationCanceledException) when (userCancelled)
        {
            SetMode(IndicatorView.Mode.Idle);
            Sounds.Play(Sounds.Kind.Cancel);
            Say("Cancelled · the recording is in history" + await CopyDraft(), 2400);
            dictation.KeepAudio(samples, null, "Cancelled", target, cancelled: true);
        }
        catch (Exception e)
        {
            var message = e is OperationCanceledException ? "Timed out" : e.Message;
            App.Log("Dictation failed: " + e);
            Reports.DictationFailed("dictation", null, e, samples.Length / (double)Recorder.SampleRate);
            SetMode(IndicatorView.Mode.Idle);
            Sounds.Play(Sounds.Kind.Error);
            Say(message + " · the recording is in history" + await CopyDraft(), 4500);
            dictation.KeepAudio(samples, null, message, target);
        }
        finally
        {
            EndWork();
            state = State.Idle;
            EndWords();
            App.Current.RefreshAfterDictation();
        }
    }

    public void Dispose()
    {
        hook.Dispose();
        recorder.Dispose();
        dictation.Dispose();
        Player.Stop(false);
        levelTick.Stop();
        pill.Close();
        indicator?.Close();
    }
}
