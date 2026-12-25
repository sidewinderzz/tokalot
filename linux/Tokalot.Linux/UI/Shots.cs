using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Headless;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Styling;
using Avalonia.Threading;
using Tokalot.Desktop.Core;

namespace Tokalot.Desktop.UI;

/**
 * Developer tool: renders every page (light and dark) plus the recording pill to PNGs,
 * using made-up sample data in a throwaway folder. Run: Tokalot --screenshots <folder>
 * Windows are opened on Avalonia's headless platform, so no display is needed.
 */
internal static class Shots
{
    private const double Scale = 1.5;

    public static void Run(string dir)
    {
        Directory.CreateDirectory(dir);
        Seed();
        // TOKALOT_COMPACT=1: only the phone-sized layout, on a 1080 x 2400 screen.
        if (Environment.GetEnvironmentVariable("TOKALOT_COMPACT") == "1")
        {
            foreach (var theme in new[] { "light", "dark" })
            {
                Apply(theme);
                foreach (var (name, page) in new[] { ("home", MainWindow.Page.Home), ("dictionary", MainWindow.Page.Dictionary), ("style", MainWindow.Page.Style), ("snippets", MainWindow.Page.Snippets), ("settings", MainWindow.Page.Settings), ("stats", MainWindow.Page.Stats) })
                {
                    var w = new MainWindow { Width = 1080, Height = 2400, WindowStartupLocation = WindowStartupLocation.Manual };
                    w.Show(); Pump(w); w.Go(page); Pump(w); w.Render(); Pump(w);
                    Save(w, Path.Combine(dir, $"phone-{theme}-{name}.png"));
                    w.Close();
                    Dispatcher.UIThread.RunJobs();
                }
            }
            return;
        }
        foreach (var theme in new[] { "light", "dark" })
        {
            Apply(theme);
            Page(dir, theme, "1-home", w => w.Go(MainWindow.Page.Home));
            Page(dir, theme, "2-dictionary", w => w.Go(MainWindow.Page.Dictionary));
            Page(dir, theme, "3-style", w => { w.SetStyleTab("MESSAGING"); w.Go(MainWindow.Page.Style); });
            Page(dir, theme, "4-snippets", w => w.Go(MainWindow.Page.Snippets));
            Page(dir, theme, "5-snippet-editor", w => { w.Go(MainWindow.Page.Snippets); w.OpenSnippetEditor(null); });
            Page(dir, theme, "6-settings", w => w.Go(MainWindow.Page.Settings));
            Page(dir, theme, "7-wide-home", w => { w.Go(MainWindow.Page.Home); w.Render(); }, 1700);
            Page(dir, theme, "8-wide-settings", w => { w.Go(MainWindow.Page.Settings); w.Render(); }, 1700);
            Page(dir, theme, "9-wide-style", w => { w.SetStyleTab("MESSAGING"); w.Go(MainWindow.Page.Style); w.Render(); }, 1700);
            Page(dir, theme, "10-stats", w => w.Go(MainWindow.Page.Stats));
            Page(dir, theme, "11-wide-stats", w => { w.Go(MainWindow.Page.Stats); w.Render(); }, 1700);
        }
        PillShots(dir);
        IndicatorShots(dir);
        try { MenuShot(dir); } catch (Exception e) { Console.Error.WriteLine("menu.png skipped: " + e.Message); }
        AudioRoundTrip(dir);
        SyncChecks(dir);
    }

    /** The sync merge cases the Android app is tested against too; writes PASS/FAIL per case. */
    private static void SyncChecks(string dir)
    {
        static Sync.Data D(string[]? words = null, (string, string)[]? snips = null, (string, string)[]? styles = null, string ins = "x") => new(
            (words ?? Array.Empty<string>()).ToList(),
            (snips ?? Array.Empty<(string, string)>()).Select(t => new Snippet(t.Item1, t.Item2)).ToList(),
            (styles ?? Array.Empty<(string, string)>()).ToDictionary(t => t.Item1, t => t.Item2), ins);
        var lines = new System.Collections.Generic.List<string>();
        void Check(string name, bool ok) => lines.Add((ok ? "PASS " : "FAIL ") + name);
        string W(Sync.Data d) => string.Join(",", d.Words);
        string St(Sync.Data d) => string.Join(",", d.Styles.OrderBy(kv => kv.Key).Select(kv => kv.Key + "=" + kv.Value));

        Check("tones: every start sound ends inside the 600 ms cue window", Tones.Sets.All(t => Tones.Length(t.Id, Tones.Kind.Start) < 600 && Tones.Pcm(t.Id, Tones.Kind.Start).Length > 0));
        Check("1 first sync unions words", W(Sync.Merge(D(new[] { "Alpha", "Beta" }), D(new[] { "beta", "Gamma" }), D())) == "beta,Gamma,Alpha");
        Check("2 local delete wins", W(Sync.Merge(D(new[] { "Alpha", "Gamma" }), D(new[] { "Alpha", "Beta", "Gamma", "Delta" }), D(new[] { "Alpha", "Beta", "Gamma" }))) == "Alpha,Gamma,Delta");
        Check("3 remote delete applies", W(Sync.Merge(D(new[] { "Alpha", "Beta" }), D(new[] { "Alpha" }), D(new[] { "Alpha", "Beta" }))) == "Alpha");
        var b4 = D(snips: new[] { ("my email", "a@x") });
        Check("4a snippet changed elsewhere", Sync.Merge(D(snips: new[] { ("my email", "a@x") }), D(snips: new[] { ("my email", "b@x") }), b4).Snippets[0].Text == "b@x");
        Check("4b snippet changed here", Sync.Merge(D(snips: new[] { ("my email", "c@x") }), D(snips: new[] { ("my email", "b@x") }), b4).Snippets[0].Text == "c@x");
        Check("5a styles from elsewhere", St(Sync.Merge(D(styles: new[] { ("EMAIL", "FORMAL") }), D(styles: new[] { ("EMAIL", "CASUAL"), ("MESSAGING", "VERY_CASUAL") }), D(styles: new[] { ("EMAIL", "FORMAL") }))) == "EMAIL=CASUAL,MESSAGING=VERY_CASUAL");
        Check("5b style set here", St(Sync.Merge(D(styles: new[] { ("EMAIL", "CASUAL") }), D(styles: new[] { ("EMAIL", "FORMAL") }), D())) == "EMAIL=CASUAL");
        Check("6a instructions from elsewhere", Sync.Merge(D(ins: "x"), D(ins: "y"), D(ins: "x")).Instructions == "y");
        Check("6b instructions changed here", Sync.Merge(D(ins: "z"), D(ins: "y"), D(ins: "x")).Instructions == "z");
        var settled = Sync.Merge(D(new[] { "Alpha", "Beta" }), D(new[] { "beta", "Gamma" }), D());
        Check("9 settles: a second device with the same file changes nothing",
            W(Sync.Merge(D(new[] { "Gamma", "Alpha", "BETA" }), settled, D())) == W(settled) && W(Sync.Merge(settled, settled, settled)) == W(settled));
        var round = Sync.Parse(System.Text.Json.Nodes.JsonNode.Parse(Sync.ToJson(D(new[] { "A" }, new[] { ("t", "v") }, new[] { ("EMAIL", "FORMAL") }, "i"), null).ToJsonString())!.AsObject(), "d");
        Check("8 json round trip", Sync.Same(round, D(new[] { "A" }, new[] { ("t", "v") }, new[] { ("EMAIL", "FORMAL") }, "i")));
        static Sync.Data N(params (long Id, string Text)[] notes) => D() with { Notes = notes.Select(n => new Sync.SyncNote(n.Id, n.Id, n.Text)).ToList() };
        string Ns(Sync.Data d) => string.Join(",", (d.Notes ?? new()).Select(n => n.Id));
        Check("9a notes from both, newest first", Ns(Sync.Merge(N((1, "a"), (3, "c")), N((2, "b")), D())) == "3,2,1");
        Check("9b note deleted here", Ns(Sync.Merge(N((2, "b")), N((1, "a"), (2, "b")), N((1, "a"), (2, "b")))) == "2");
        Check("9c note deleted elsewhere", Ns(Sync.Merge(N((1, "a"), (2, "b")), N((2, "b")), N((1, "a"), (2, "b")))) == "2");
        Check("9d file without notes keeps them", Ns(Sync.Merge(N((1, "a")), D(), N((1, "a")))) == "1");
        Check("9e changed note wins", Sync.Merge(N((1, "a")), N((1, "a2")), N((1, "a"))).Notes![0].Text == "a2");
        var roundNotes = Sync.Parse(System.Text.Json.Nodes.JsonNode.Parse(Sync.ToJson(N((5, "x")), null).ToJsonString())!.AsObject(), "d");
        Check("9f notes json round trip", Ns(roundNotes) == "5" && roundNotes.Notes![0].Text == "x");
        static Sync.DeviceUsage U(string name, long updated, params (string Month, long Words, long Dictations)[] months) =>
            new(name, updated, months.ToDictionary(m => m.Month, m => new Sync.UsageMonth(m.Words, m.Dictations)));
        var pc = U("Windows · FARM-PC", 2, ("2026-09", 1200, 40), ("2026-10", 300, 9));
        var phone = U("Android · Pixel 8", 1, ("2026-10", 500, 20));
        var both = Sync.MergeUsage(new() { ["pc"] = pc }, "phone", phone);
        Check("12a usage: a device adds its own entry", both.Count == 2 && both["pc"] == pc && both["phone"] == phone);
        var more = Sync.MergeUsage(both, "phone", U("Android · Pixel 8", 9, ("2026-10", 800, 31)));
        Check("12b usage: only its own entry changes", more["pc"] == pc && more["phone"].Words == 800 && more.Values.Sum(d => d.Words) == 2300);
        Check("12c usage: same counts make no write", Sync.SameUsage(Sync.MergeUsage(both, "phone", U("Android · Pixel 8", 99, ("2026-10", 500, 20))), both));
        Check("12d usage: nothing counted adds no entry", Sync.MergeUsage(new() { ["pc"] = pc }, "new", U("Linux", 5)).Count == 1);
        var roundUsage = Sync.ParseUsage(System.Text.Json.Nodes.JsonNode.Parse(Sync.ToJson(D(), null, both).ToJsonString())!["usage"]);
        Check("12e usage json round trip", Sync.SameUsage(roundUsage, both) && Sync.ToJson(D(), null)["usage"] == null);
        var bad = Sync.ParseUsage(System.Text.Json.Nodes.JsonNode.Parse(
            "{\"a\":{\"name\":\"Mac\",\"months\":{\"2026-10\":{\"words\":12,\"dictations\":-3},\"oops\":{\"words\":5},\"2026-11\":\"x\"}},\"b\":\"not a device\"}"));
        Check("12f bad usage is skipped", bad!.Count == 1 && bad["a"].Words == 12 && bad["a"].Dictations == 0 && bad["a"].Months.Count == 1);
        static Dictionary<string, Sync.UsageMonth> UM(params (string Month, long Words, long Dictations)[] months) =>
            months.ToDictionary(m => m.Month, m => new Sync.UsageMonth(m.Words, m.Dictations));
        var rowsWs = WordStats.Months(new[] { UM(("2026-07", 100, 4), ("2026-10", 50, 2)), UM(("2026-07", 20, 1), ("2026-09", 0, 0)) }, "2026-11");
        Check("13a stats: months add up across devices, gaps filled to now",
            string.Join(",", rowsWs.Select(r => $"{r.Key}={r.Words}/{r.Dictations}")) == "2026-07=120/5,2026-08=0/0,2026-09=0/0,2026-10=50/2,2026-11=0/0");
        Check("13b stats: nothing counted, or no real month, is no months",
            WordStats.Months(new[] { UM(("2026-07", 0, 0)) }, "2026-11").Count == 0 && WordStats.Months(new[] { UM(("2026-99", 5, 1), ("2026-00", 5, 1)) }, "2026-11").Count == 0);
        Check("13c stats: a clock set years back lists at most ten years", WordStats.Months(new[] { UM(("1990-01", 5, 1)) }, "2026-11").Count == WordStats.MaxMonths);
        var streaks = WordStats.DayStreaks(new[] { 10, 11, 12, 15, 19, 20, 20 }, 21);
        Check("13d stats: days, best streak and the run up to yesterday", streaks == new WordStats.Streaks(6, 3, 2));
        Check("13e stats: a run that ended earlier isn't current", WordStats.DayStreaks(new[] { 1, 2 }, 9).Current == 0);
        Check("13f stats: typing time and what it fills",
            WordStats.TypingTime(1200) == "30 min" && WordStats.TypingTime(2400) == "1 hour" && WordStats.TypingTime(100_000) == "42 hours" &&
            WordStats.Equivalent(299) == "" && WordStats.Equivalent(450) == "1 paperback page" && WordStats.Equivalent(90_000) == "1 novel" && WordStats.Equivalent(135_000) == "1.5 novels");
        var avg = new WordStats.Breakdown(WordStats.Months(new[] { UM(("2026-08", 1000, 10), ("2026-09", 3000, 30), ("2026-10", 200, 2)) }, "2026-10"),
            4200, 42, new(), new Usage.Month(), null, 0, 0, new WordStats.Streaks(0, 0, 0), null, new());
        Check("13g stats: the month in progress is projected and left out of the average",
            WordStats.OnTrack(1900, 19, 31) == 3100 && WordStats.OnTrack(500, 2, 31) == null && WordStats.OnTrack(0, 19, 31) == null &&
            WordStats.OnTrack(3000, 30, 30) == null && avg.Average == 2000);
        Check("10a stray thank you dropped", CloudStt.Text("{\"text\":\" Thank you.\",\"segments\":[{\"no_speech_prob\":0.8}]}") == "");
        Check("10b said thank you kept", CloudStt.Text("{\"text\":\" Thank you.\",\"segments\":[{\"no_speech_prob\":0.05}]}") == " Thank you.");
        var echoWords = new[] { "Tokalot", "qz4417" };
        Check("10e dictionary echoed on silence dropped", TextTools.IsEcho("Thank you. Thank you. Hó, Tokalot, qz4417.", echoWords, false));
        Check("10f dictionary word said kept", !TextTools.IsEcho("Tokalot is working.", echoWords, false));
        Check("10c other words kept", CloudStt.Text("{\"text\":\"Call me\",\"segments\":[{\"no_speech_prob\":0.9}]}") == "Call me");
        static Controller.Act A(string command, Controller.State s, bool handsFree = false, bool byCommand = true) => Controller.ActFor(command, s, handsFree, byCommand);
        Check("14a commands: press and release hold to talk", A("press", Controller.State.Idle) == Controller.Act.Hold && A("release", Controller.State.Recording) == Controller.Act.LetGo && A("release", Controller.State.Starting) == Controller.Act.LetGo);
        Check("14b commands: a press finishes hands-free, or a hold whose release was lost",
            A("press", Controller.State.Recording, handsFree: true) == Controller.Act.Finish && A("press", Controller.State.Recording) == Controller.Act.Finish);
        Check("14c commands: press and release leave a held shortcut alone",
            A("press", Controller.State.Recording, byCommand: false) == Controller.Act.None && A("release", Controller.State.Recording, byCommand: false) == Controller.Act.None);
        Check("14d commands: toggle starts and finishes, and never stops a transcription",
            A("toggle", Controller.State.Idle) == Controller.Act.HandsFree && A("toggle", Controller.State.Starting) == Controller.Act.Cancel && A("toggle", Controller.State.Recording) == Controller.Act.Finish && A("toggle", Controller.State.Processing) == Controller.Act.None);
        Check("14e commands: cancel works at every step but idle", A("cancel", Controller.State.Idle) == Controller.Act.None && A("cancel", Controller.State.Processing) == Controller.Act.Cancel);
        File.WriteAllLines(Path.Combine(dir, "sync-checks.txt"), lines);
    }

    /** Saves two seconds of tone and reads it back, the path "Transcribe" on a failed entry relies on. */
    private static void AudioRoundTrip(string dir)
    {
        var probe = new float[Recorder.SampleRate * 2];
        for (int i = 0; i < probe.Length; i++) probe[i] = (float)(0.3 * Math.Sin(i * 2 * Math.PI * 440 / Recorder.SampleRate));
        AudioStore.Save(1, probe);
        var back = AudioStore.Load(1);
        float peak = 0;
        if (back != null) foreach (var v in back) peak = Math.Max(peak, Math.Abs(v));
        File.WriteAllText(Path.Combine(dir, "audio-roundtrip.txt"),
            FormattableString.Invariant($"{probe.Length} samples saved as {Path.GetExtension(AudioStore.FileFor(1))}, {back?.Length} read back, peak {peak:0.00}"));
        AudioStore.Delete(1);
    }

    private static void Apply(string theme)
    {
        C.Apply(theme);
        Application.Current!.RequestedThemeVariant = C.Dark ? ThemeVariant.Dark : ThemeVariant.Light;
        Application.Current.Resources = Ui.MenuStyles();
    }

    /** Puts a control in a bare window sized to it, so it gets its styles and a layout. */
    private static Window Host(Control content) => new()
    {
        SystemDecorations = SystemDecorations.None, SizeToContent = SizeToContent.WidthAndHeight, Content = content, Background = Brushes.Transparent,
    };

    /** The pop-up menu (history's three dots, the app list on Style) in the dark theme. */
    private static void MenuShot(string dir)
    {
        Apply("dark");
        var menu = Ui.Menu();
        menu.Items.Add(new MenuItem { Header = "Copy original" });
        menu.Items.Add(new MenuItem { Header = "Delete" });
        menu.Items.Add(new MenuItem { Header = "Messages", ToggleType = MenuItemToggleType.CheckBox, IsChecked = true });
        var anchor = new Border { Width = 260, Height = 170, Background = C.Bg };
        var w = Host(anchor);
        w.Show();
        Pump(w);
        menu.Open(anchor);
        Pump(w);
        // On the headless platform the menu opens inside the window (an overlay), so the window's picture includes it.
        Save(w, Path.Combine(dir, "menu.png"));
        menu.Close();
        w.Close();
    }

    /** Every indicator style in each state, plus the ripple pill on the side edges. */
    private static void IndicatorShots(string dir)
    {
        Apply("dark");
        var row = new WrapPanel { Width = 900, Background = C.Hex("#1F2023") };
        void Add(string look, string dock, IndicatorView.Mode mode)
        {
            var v = new IndicatorView { Look = look, Dock = dock, Scale = 1.3, CurrentMode = mode, Level = () => 0.06f, Margin = new Thickness(12) };
            row.Children.Add(new Border { Child = v });
        }
        foreach (var look in IndicatorView.Styles)
            foreach (var mode in new[] { IndicatorView.Mode.Idle, IndicatorView.Mode.Listening, IndicatorView.Mode.Working })
                Add(look, "bottom", mode);
        Add("ripple", "left", IndicatorView.Mode.Listening);
        Add("ripple", "right", IndicatorView.Mode.Listening);
        Add("bars", "left", IndicatorView.Mode.Listening);
        var w = Host(row);
        w.Show();
        Pump(w);
        // Each drawing moves the animation one frame on; let the level meter settle.
        for (int i = 0; i < 20; i++) Draw(w);
        Save(w, Path.Combine(dir, "indicators.png"));
        w.Close();
    }

    private static void Page(string dir, string theme, string name, Action<MainWindow> setup, double width = 1100)
    {
        var w = new MainWindow { Width = width, Height = 800, WindowStartupLocation = WindowStartupLocation.Manual };
        w.Show();
        Pump(w);
        setup(w);
        Pump(w);
        // Grow the window until the whole page fits without scrolling (the page is drawn at 0.9 scale under the 32 px top strip).
        var h = Math.Max(800, Math.Ceiling((w.ExtentHeight + 32) * 0.9) + 4);
        w.Height = h;
        Pump(w);
        w.Render();
        Pump(w);
        Save(w, Path.Combine(dir, $"{theme}-{name}.png"));
        w.Close();
        Dispatcher.UIThread.RunJobs();
    }

    private static void PillShots(string dir)
    {
        Apply("dark");
        var states = new (string Name, Bars.Mode Mode, IBrush Brush, string Text)[]
        {
            ("pill-listening", Bars.Mode.Listening, C.Argb(Settings.Current.Accent), ""),
            ("pill-handsfree", Bars.Mode.Listening, C.Argb(Settings.Current.Accent), $"Hands-free · {Platform.Host.Shortcut} to finish · Esc to cancel"),
            ("pill-working", Bars.Mode.Working, Brushes.White, ""),
            ("pill-message", Bars.Mode.Idle, Brushes.White, "The mic heard nothing. Check the input device in your sound settings."),
        };
        foreach (var (name, mode, brush, text) in states)
        {
            var pill = new Pill(() => 0.09f);
            var content = pill.Preview(mode, brush, text);
            pill.Content = null;
            var w = Host(new Border { Background = C.Hex("#6E6E73"), Padding = new Thickness(10), Child = content });
            w.Show();
            Pump(w);
            // Drawn by the renderer real windows use (at 1x): the off-screen one misplaces what is inside a shadowed border.
            for (int i = 0; i < 25; i++)
            {
                AvaloniaHeadlessPlatform.ForceRenderTimerTick();
                Dispatcher.UIThread.RunJobs();
            }
            w.CaptureRenderedFrame()?.Save(Path.Combine(dir, name + ".png"));
            w.Close();
            pill.Close();
        }
    }

    private static void Pump(Window w)
    {
        Dispatcher.UIThread.RunJobs();
        w.UpdateLayout();
        Dispatcher.UIThread.RunJobs();
    }

    private static RenderTargetBitmap Draw(Window w)
    {
        var bmp = new RenderTargetBitmap(
            new PixelSize((int)Math.Ceiling(w.Bounds.Width * Scale), (int)Math.Ceiling(w.Bounds.Height * Scale)), new Vector(96 * Scale, 96 * Scale));
        bmp.Render(w);
        return bmp;
    }

    private static void Save(Window w, string path)
    {
        using var bmp = Draw(w);
        bmp.Save(path);
    }

    /** Made-up sample content so every screen has something on it. */
    private static void Seed()
    {
        var s = Settings.Current;
        s.Words.AddRange(new[] { "Kubernetes", "PostgreSQL", "Nguyen", "Tokalot", "Groq", "Wispr" });
        s.Snippets.Add(new Snippet("my email", "me@example.com"));
        s.Snippets.Add(new Snippet("home address", "123 Main St, Springfield"));
        s.Snippets.Add(new Snippet("meeting link", "Here's the link for our call: https://meet.example.com/abc-defg-hij"));
        s.SetKey("groq", "sample-key-for-screenshots");
        s.Save();

        // Six earlier months of counts, so the word stats page has a history to show.
        var earlier = new Dictionary<string, Usage.Month>();
        int[] made = { 2100, 3400, 2800, 5200, 4100, 6300 };
        for (int i = 0; i < made.Length; i++)
            earlier[DateTime.Now.AddMonths(i - made.Length).ToString("yyyy-MM", System.Globalization.CultureInfo.InvariantCulture)] =
                new Usage.Month { Words = made[i], Dictations = made[i] / 24, Fillers = made[i] / 90, Corrections = made[i] / 400 };
        File.WriteAllText(Paths.File("usage.json"), System.Text.Json.JsonSerializer.Serialize(earlier, Settings.Json));
        Usage.Reload();

        var now = DateTimeOffset.Now;
        void Add(TimeSpan ago, string text, string raw, string app, int secs, bool cleaned = true)
        {
            var t = now - ago;
            History.Add(new Entry
            {
                Id = t.ToUnixTimeMilliseconds(), Time = t.ToUnixTimeMilliseconds(), Text = text, Raw = raw, DurationMs = secs * 1000,
                Cleaned = cleaned, AppKey = "app:" + app.ToLowerInvariant(), AppLabel = app,
            });
            Usage.RecordDictation(TextTools.WordCount(text), false);
        }
        Add(TimeSpan.FromDays(1.2), "Running about 10 minutes late, save me a seat lol", "um running about ten minutes late uh save me a seat lol", "WhatsApp", 4);
        Add(TimeSpan.FromHours(5), "Hi Sam,\n\nThanks for sending the quote. Could we move the delivery to Thursday? Friday is booked.\n\nThanks,\nAlex", "hi sam thanks for sending the quote could we move the delivery to wednesday no wait thursday friday is booked thanks alex", "Outlook", 11);
        Add(TimeSpan.FromHours(2), "We have three options:\n1. We fix it ourselves\n2. We call the dealer\n3. We wait until spring", "we have three options option one we fix it ourselves option two we call the dealer option three we wait until spring", "Slack", 8);
        Add(TimeSpan.FromMinutes(20), "Add a retry to `fetchOrders()` (three attempts with backoff) and log the final error.", "add a retry to fetch orders three attempts with backoff and uh log the final error", "Claude", 7);
        Usage.RecordStt("GROQ", 30);
        Usage.RecordLlm("GROQ", 4200, 380);
        Usage.RecordEdits(5, 1);
    }
}
