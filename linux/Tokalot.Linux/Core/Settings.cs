using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Threading.Tasks;
using Tokalot.Desktop.Platform;

namespace Tokalot.Desktop.Core;

/**
 * Where Tokalot keeps its files: ~/.config/Tokalot (or $XDG_CONFIG_HOME/Tokalot; on a Mac
 * ~/Library/Application Support/Tokalot). The folder and
 * everything under it is private to this user (mode 0700): it holds what you dictated.
 */
public static class Paths
{
    private const UnixFileMode Private = UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute;
    private static readonly HashSet<string> Secured = new();

    /** Creates the folder if needed and makes sure only this user can enter it (once per run). */
    private static string Own(string p)
    {
        lock (Secured)
        {
            if (Secured.Contains(p) && Directory.Exists(p)) return p;
            if (OperatingSystem.IsWindows()) Directory.CreateDirectory(p);
            else
            {
                Directory.CreateDirectory(p, Private);
                // A folder made by an earlier version (or by hand) may be open to others: close it.
                try { if (System.IO.File.GetUnixFileMode(p) != Private) System.IO.File.SetUnixFileMode(p, Private); } catch { }
            }
            Secured.Add(p);
            return p;
        }
    }

    public static string Root
    {
        get
        {
            // TOKALOT_DATA points somewhere else (used by the screenshot mode, so real data is never touched).
            var p = Environment.GetEnvironmentVariable("TOKALOT_DATA") is { Length: > 0 } custom
                ? custom
                // A Mac keeps app data in ~/Library/Application Support.
                : OperatingSystem.IsMacOS()
                    ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Library", "Application Support", "Tokalot")
                // DoNotVerify: without it a missing ~/.config comes back as "" and the data would land in the current folder.
                : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData, Environment.SpecialFolderOption.DoNotVerify), "Tokalot");
            return Own(p);
        }
    }

    /** True for a copy started with its own data folder (tests, screenshots). It leaves the keyring and autostart alone. */
    public static bool IsTestInstance => Environment.GetEnvironmentVariable("TOKALOT_DATA") is { Length: > 0 };

    public static string File(string name) => Path.Combine(Root, name);

    public static string Dir(string name) => Own(Path.Combine(Root, name));
}

/**
 * Everything the user sets, as one JSON file with the same shape as the Windows app's.
 * API keys are not in this file: Linux has no DPAPI, so they live in the login keyring
 * (through secret-tool) or, without one, in keys.json readable only by this user; a Mac keeps them
 * in the Keychain. See KeyStore.
 */
public sealed class Settings
{
    public string Stt { get; set; } = "GROQ";
    /**
     * The service for recordings and WhatsApp chats brought into Notes ("" = the same as Stt). Picking one other than
     * Groq keeps Groq's free allowance for dictation: Groq is then never used for them. Kept on this computer.
     */
    public string ImportStt { get; set; } = "";
    /** Big imports: the way picked last time in the pop-up ("local", "GROQ", "OPENAI"). This computer only. */
    public string ImportLastPick { get; set; } = "";
    /** Big imports: a paid way estimated above this many dollars asks once more (0 = never). This computer only. */
    public double ImportCap { get; set; } = 1;
    /** Estimated import spend by month ("2027-01") and service ("OPENAI"). This computer only. */
    public Dictionary<string, Dictionary<string, double>> ImportSpend { get; set; } = new();
    /** How long the on-device model takes per second of audio (ms), by model id, learned from big imports. */
    public Dictionary<string, double> LocalRates { get; set; } = new();
    public string Cleanup { get; set; } = "GROQ";
    public Dictionary<string, string> SttModels { get; set; } = new();
    public Dictionary<string, string> CleanupModels { get; set; } = new();
    /** AutoModels' picks ("stt:OPENAI" → model) and when each provider was last asked (Unix ms). This computer only; not synced. */
    public Dictionary<string, string> AutoModels { get; set; } = new();
    public Dictionary<string, long> AutoChecked { get; set; } = new();
    public Dictionary<string, string> CategoryStyles { get; set; } = new();
    public Dictionary<string, string> AppOverrides { get; set; } = new();
    public string CustomInstructions { get; set; } = Catalog.DefaultInstructions;
    public List<string> Words { get; set; } = new();
    public List<Snippet> Snippets { get; set; } = new();
    public bool AutoStop { get; set; } = true;
    /** Windows-only features; kept here so a backup that passes through this app doesn't lose them. */
    public bool LearnWords { get; set; }
    public List<string> LearnedWords { get; set; } = new();
    /** Words the Android keyboard learned from typing (synced as keyboardLearned). The speech hint lists them after the words added by hand. */
    public List<string> KeyboardLearned { get; set; } = new();
    /** Beta: skip the AI cleanup when a short dictation has nothing for it to fix. */
    public bool QuickSkip { get; set; }
    /** Send long dictations to the speech service in pieces while they are still being spoken. */
    public bool LiveStt { get; set; } = true;
    /** Show the words in the pill while the user is still talking (the pieces from LiveStt, for now). */
    public bool LiveWords { get; set; } = true;
    /** Which on-device model to use: "base", "small" or "turbo" (see ModelManager.All). */
    public string LocalModel { get; set; } = "base";
    /**
     * Weak signal: skip the cloud when there's no connection or the service was slow to answer while the user
     * talked, and give the cloud only a few seconds before the on-device model takes over.
     */
    public bool WeakSignal { get; set; }
    public bool AutoLanguage { get; set; }
    public bool Sounds { get; set; } = true;
    /** Which Tones set plays (soft, chime, retro, bubble). */
    public string SoundSet { get; set; } = "soft";
    public string Theme { get; set; } = "system";
    public uint Accent { get; set; } = Catalog.Accents[0].Argb;
    public int AudioKeepDays { get; set; } = 30;
    /** Recording indicator: style (ripple, half, bars, edge, disc), screen edge, spot along it (0..1). */
    public string IndicatorStyle { get; set; } = "ripple";
    public string IndicatorDock { get; set; } = "bottom";
    public double IndicatorAlong { get; set; } = 0.5;
    /** Keep a slim bar on screen between dictations (click it to dictate, drag it to move it). */
    public bool ShowIdleIndicator { get; set; } = true;
    public bool LaunchAtStartup { get; set; } = true;
    /** The "Hold to talk" card in the sidebar was closed. */
    public bool HideShortcutTip { get; set; }
    /** The "Hands-free · Ctrl+Super to finish" reminder above the indicator was closed. */
    public bool HideHandsFreeHint { get; set; }
    /** Let the cleanup model reword for clarity. Off: the user's own words are kept. */
    public bool Polish { get; set; }
    /** Synced between devices (Android: in Termux): dictating into a terminal turns what you say into a shell command (pasted, never run). */
    public bool ShellCommands { get; set; }
    /** Anonymous problem reports go to the developer (see Reports). Synced; set when loaded if the file predates it. */
    public bool? ProblemReports { get; set; }
    /** With Terminal commands on: only a dictation that starts with the word "shell" becomes a command; anything else is dictated normally. */
    public bool ShellCue { get; set; } = true;
    /** Beta: a Notes page for voice notes (synced from other devices) and recordings added from files. */
    public bool NotesBeta { get; set; }
    /** Voice notes: jump over stretches with no voice and over "um"s while playing, where this computer can. */
    public bool NoteSkipSilence { get; set; } = true;
    public bool NoteSkipUms { get; set; } = true;
    /** How long a note's summary is, 1 (one line) to 5 (everything). */
    public int NoteSummaryLevel { get; set; } = 3;
    /** Voice note playback speed, 0.5 to 4 (the speed wheel). */
    public double NoteSpeed { get; set; } = 1;
    /** Auto speed: voice notes speed up where the talking is slow, aiming for NoteTargetWpm. */
    public bool NoteAutoSpeed { get; set; }
    /** The pace Auto speed aims for, in words a minute. */
    public int NoteTargetWpm { get; set; } = NoteMedia.DefaultWpm;
    /** The "Click any word to play from there" hint on a voice note was closed or used. This computer only: not synced. */
    public bool NoteWordHintSeen { get; set; }

    /** Settings › Recording › Microphone: the mic picked (Recorder.Mics' Id), or "" for the system default. This computer only. */
    public string MicDevice { get; set; } = "";
    /** Record from a connected headset's mic when there is one, whatever is picked above. This computer only. */
    public bool PreferHeadset { get; set; }
    /** The Notes beta card was answered or closed. */
    public bool NotesFeedbackDone { get; set; }
    /** "Let AI assistants read my notes": whether "Tokalot --mcp" answers (see NotesMcp). Off unless turned on. This PC only: not synced. */
    public bool NotesMcp { get; set; }
    /** The cloud speech service in use before cloud speech was switched off on the Privacy page, to go back to. Not synced. */
    public string LastCloudStt { get; set; } = "GROQ";
    /** Same for the AI cleanup service. */
    public string LastCleanup { get; set; } = "GROQ";
    /** The first-run welcome (privacy level and setup) was finished or skipped, or wasn't needed. Not synced. */
    public bool WelcomeDone { get; set; }
    /** The welcome has started, and set the level it opens on. */
    public bool WelcomeStarted { get; set; }
    /** The one-time card that introduces privacy levels to people who updated. */
    public bool PrivacyCardSeen { get; set; }
    /** The version whose one-time What's new card on Home was seen or skipped ("" = none yet). Not synced. */
    public string WhatsNewSeen { get; set; } = "";
    /** No settings file existed when this run started: a new install (see the welcome). */
    [JsonIgnore] public bool Fresh { get; private set; }
    /** Optional sync: the shared file's path on this computer ("" = off), and whether this computer puts its API keys in it. */
    public string SyncFile { get; set; } = "";
    public bool SyncKeys { get; set; }
    /** "Include dictation history": whether this device shares its dictations through the sync file. Off unless turned on. */
    public bool SyncHistory { get; set; }
    /** Services this device has held a key for. One of these with no key now was cleared by the user, so sync doesn't refill it. */
    public List<string> KnownKeys { get; set; } = new();
    /** This device's id for its own word counts in the sync file (made on its first sync). Not this device's name. */
    public string UsageDevice { get; set; } = "";
    /**
     * Same name as on Windows (the shared Backup code copies it), but on Linux the value is only a
     * note of where that service's key is kept: "keyring" or "file". The key itself is in KeyStore.
     */
    public Dictionary<string, string> EncryptedKeys { get; set; } = new();

    // ---------- keys ----------

    public string Key(string? service)
    {
        if (service == null) return "";
        string? where;
        lock (Gate) { if (!EncryptedKeys.TryGetValue(service, out where) || string.IsNullOrEmpty(where)) return ""; }
        return KeyStore.Get(service, where);
    }

    public void SetKey(string service, string value)
    {
        value = value.Trim();
        if (value.Length == 0)
        {
            bool had;
            lock (Gate) had = EncryptedKeys.Remove(service);
            if (had) KeyStore.Remove(service);
            return;
        }
        var where = KeyStore.Set(service, value);
        lock (Gate) EncryptedKeys[service] = where;
    }

    /** The keyring turned a key away and it went to the file instead, or an existing keyring key was found on fresh settings. */
    internal void NoteKeyPlace(string service, string where, bool addIfMissing = false)
    {
        lock (Gate)
        {
            if (EncryptedKeys.TryGetValue(service, out var w))
            {
                if (w == where) return;
            }
            else if (!addIfMissing) return;
            EncryptedKeys[service] = where;
        }
        try { Save(); } catch { }
    }

    /** The services that have a key noted, and where. A copy, safe to walk on any thread. */
    internal Dictionary<string, string> KeyPlaces() { lock (Gate) return new Dictionary<string, string>(EncryptedKeys); }

    // ---------- derived ----------

    [JsonIgnore] public SttOption SttOption => Catalog.SttById(Stt);
    [JsonIgnore] public CleanupOption CleanupOption => Catalog.CleanupById(Cleanup);

    /**
     * The model in use: one typed in Settings (pinned), else the newest one AutoModels found, else the built-in one.
     * A box holding an old built-in default isn't a pin (it was shown there before models updated themselves).
     */
    public string SttModel(SttOption o)
    {
        var pinned = SttModelPinned(o);
        if (pinned.Length > 0) return pinned;
        lock (AutoModels) return AutoModels.TryGetValue(Core.AutoModels.Kind(o), out var a) && a.Length > 0 ? a : o.Model;
    }

    public string CleanupModel(CleanupOption o)
    {
        var pinned = CleanupModelPinned(o);
        if (pinned.Length > 0) return pinned;
        lock (AutoModels) return AutoModels.TryGetValue(Core.AutoModels.Kind(o), out var a) && a.Length > 0 ? a : o.Model;
    }

    /** The name typed in Settings, or "" for automatic. */
    public string SttModelPinned(SttOption o) => Pinned(SttModels, o.Id);
    public string CleanupModelPinned(CleanupOption o) => Pinned(CleanupModels, o.Id);

    private static string Pinned(Dictionary<string, string> d, string id) =>
        d.TryGetValue(id, out var m) && !string.IsNullOrWhiteSpace(m) && !Core.AutoModels.OldDefaults.Contains(m.Trim()) ? m.Trim() : "";

    public StyleOption StyleFor(AppCategory c) =>
        Catalog.StyleById(CategoryStyles.TryGetValue(c.Id, out var s) ? s : c.DefaultStyle);

    [JsonIgnore] public bool CloudSttReady => Stt != "LOCAL" && Key(SttOption.Service).Length > 0;
    [JsonIgnore] public bool CleanupReady => Cleanup != "OFF" && Key(CleanupOption.Service).Length > 0;

    // ---------- load / save ----------

    internal static readonly JsonSerializerOptions Json = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
    };

    private static Settings? current;
    private static readonly object Gate = new();
    private static long triedAt;

    /** The live settings object. Call Save() after changing it. */
    public static Settings Current
    {
        get
        {
            lock (Gate)
            {
                // A file that couldn't be read at start-up (locked for a moment) is tried again, rather than running
                // the whole session on defaults with no keys and every change thrown away.
                if (current != null && !(current.unread && Files.RetryDue(ref triedAt))) return current;
                var f = Paths.File("settings.json");
                try
                {
                    current = System.IO.File.Exists(f)
                        ? JsonSerializer.Deserialize<Settings>(Files.ReadText(f, current == null ? 6 : 1), Json) ?? new Settings()
                        : new Settings { Fresh = true };
                }
                catch (JsonException)
                {
                    // Keep the broken file for recovery rather than silently losing it.
                    try { System.IO.File.Copy(f, Paths.File("settings.corrupt.json"), true); } catch { }
                    current = new Settings();
                }
                catch
                {
                    // The file is there but couldn't be read (locked, no permission…): run on defaults for now and never save over it.
                    if (current == null) { current = new Settings { unread = true }; triedAt = Environment.TickCount64; }
                }
                // Problem reports came after the privacy levels: an older file follows its level (off for Most private).
                current.ProblemReports ??= !(current.Stt == "LOCAL" && current.Cleanup == "OFF");
                return current;
            }
        }
    }

    /** These are stand-in defaults: settings.json couldn't be read yet. */
    private bool unread;

    public void Save()
    {
        if (unread) return;
        lock (Gate)
        {
            var f = Paths.File("settings.json");
            var tmp = f + ".tmp";
            System.IO.File.WriteAllText(tmp, JsonSerializer.Serialize(this, Json));
            System.IO.File.Move(tmp, f, true);
        }
        Sync.Queue(); // no-op unless sync is on
    }

    /** Replaces the live settings (used by restore). */
    internal static void Replace(Settings s)
    {
        lock (Gate) { current = s; }
        s.Save();
    }
}
