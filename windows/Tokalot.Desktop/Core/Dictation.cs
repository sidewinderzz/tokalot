using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace Tokalot.Desktop.Core;

/**
 * The whole speech -> text pipeline:
 *   1. speech-to-text: chosen cloud provider, then any other keyed cloud provider, then on-device
 *   2. snippets swapped for placeholders
 *   3. AI cleanup with the chosen provider, then one keyed backup, then basic cleanup
 *   4. snippets restored, saved to history, usage counted, recording kept
 */
public sealed class Dictation : IDisposable
{
    private readonly LocalWhisper local = new();

    /** Plain: the user's own wording (fillers out, no AI), set only when Polish reworded it, so it can be put back. */
    public sealed record Outcome(string Text, string? Warning, long? EntryId, string? Plain = null);

    /** How long the speech service's warm-up took ([Net.Warm]), -1 if it failed; only meaningful once warmDone. */
    private volatile int warmMs = -1;
    private volatile bool warmDone;
    private long warmedAt; // Environment.TickCount64 when it began, 0 if nothing was measured

    /** Opens connections to the chosen providers while the user talks. */
    public void WarmUp()
    {
        var s = Settings.Current;
        warmDone = false;
        warmMs = -1;
        Interlocked.Exchange(ref warmedAt, s.CloudSttReady ? Environment.TickCount64 : 0);
        AutoModels.RefreshSoon(s); // once a day: move to the providers' newest models
        _ = Task.Run(async () =>
        {
            if (s.CloudSttReady)
            {
                warmMs = await Net.Warm(s.SttOption.BaseUrl + "/models",
                    new Dictionary<string, string> { ["Authorization"] = "Bearer " + s.Key(s.SttOption.Service) });
                warmDone = true;
            }
            if (s.CleanupReady && !(s.CloudSttReady && s.SttOption.BaseUrl == s.CleanupOption.BaseUrl))
            {
                var c = s.CleanupOption;
                var h = c.Id == "CLAUDE"
                    ? new Dictionary<string, string> { ["x-api-key"] = s.Key(c.Service), ["anthropic-version"] = "2023-06-01" }
                    : new Dictionary<string, string> { ["Authorization"] = "Bearer " + s.Key(c.Service) };
                await Net.Warm(c.BaseUrl + "/models", h);
            }
        });
    }

    /**
     * The dictionary as a hint for the speech model. Its prompt holds ~224 tokens; this stays well under that (newest
     * words win). Words the phone's keyboard learned from typing go after the ones added by hand, like on Android.
     */
    public static string Hint(Settings s)
    {
        var hint = new StringBuilder();
        var typed = new HashSet<string>(s.KeyboardLearned);
        var newest = Enumerable.Reverse(TextTools.SpeechWords(s.Words)).ToList();
        foreach (var w in newest.Where(w => !typed.Contains(w)).Concat(newest.Where(typed.Contains)))
        {
            if (hint.Length + w.Length + 2 > 600) break;
            if (hint.Length > 0) hint.Append(", ");
            hint.Append(w);
        }
        return hint.ToString();
    }

    /** For the progress line: 0 while the speech is being recognised, 1 during cleanup, 2 when the text is ready. */
    /** "shell" as the first word, with whatever punctuation the recognizer put after it. */
    private static readonly System.Text.RegularExpressions.Regex ShellCue = new(@"^\s*shell\b[\s,.:;!-]*", System.Text.RegularExpressions.RegexOptions.IgnoreCase);

    public static volatile int Stage;
    /** How long the recognised text is, once Stage is 1 (the cleanup's wait grows with it). */
    public static volatile int StageChars;
    /**
     * How long things have been taking since Tokalot started, for the progress line's estimate: speech-to-text
     * in milliseconds per second of audio, cleanup in milliseconds per character. Running averages.
     */
    public static volatile float SttRate = 150f, CleanRate = 6f;

    /**
     * What speech recognition heard (sound tags taken out), raised on the dictation's own thread before cleanup.
     * The Windows app looks in it for words spelled out letter by letter, to offer them for the dictionary.
     */
    public static event Action<string>? Heard;

    /** How the last dictation's wait was spent, for the log. */
    public static string LastTiming { get; private set; } = "";

    private static readonly List<string> recent = new();
    /** The last 20 dictations' timings, newest first, for the Speed section in Settings. */
    public static string[] Recent { get { lock (recent) return recent.ToArray(); } }

    /** sparse: barely any sound was heard, so a stock Whisper phrase ("Thank you.") is treated as silence. */
    /** ct: the user cancelled. entryId: re-transcribing a saved recording, so update that history entry instead of adding one. */
    /** live: the pieces already sent off while the user was talking, if any. */
    /** user: cancelled by the user only (ct also carries the time limit). Running out of time during cleanup falls back to basic cleanup. */
    public async Task<Outcome> Process(float[] samples, ActiveApp? app, bool sparse = false, CancellationToken ct = default, long? entryId = null,
        LiveStt? live = null, CancellationToken? user = null)
    {
        var userCt = user ?? ct;
        var s = Settings.Current;
        var warnings = new List<string>();
        var seconds = samples.Length / (double)Recorder.SampleRate;
        var category = AppDetect.Categorize(app, s);
        var hint = Hint(s);
        var clock = System.Diagnostics.Stopwatch.StartNew();
        LastTiming = "";
        Stage = 0;
        Reports.Step("dictation", $"started: {(int)seconds} s of audio, into {category.Id}");

        // 1. Speech to text
        string? raw = null;
        var usedLocal = false;
        var inPieces = false;
        if (live != null)
        {
            raw = await live.Finish(samples, ct);
            inPieces = raw != null;
            if (inPieces) Usage.RecordStt(s.Stt, seconds);
        }
        // Weak-signal mode: with no connection, or a slow warm-up while the user talked, go straight to the offline
        // model; otherwise the cloud gets a few seconds before it takes over.
        var weak = s.WeakSignal && ModelManager.IsReady && raw == null && SttOrder(s).Any();
        var weakSwitch = weak && PoorLink();
        foreach (var c in raw != null || weakSwitch ? Array.Empty<SttOption>() : SttOrder(s))
        {
            using var attempt = CancellationTokenSource.CreateLinkedTokenSource(ct);
            if (weak) attempt.CancelAfter(Net.WeakCloudMs(samples.Length));
            try
            {
                raw = await AutoModels.RetryIfRetired(s, c.Service, () => s.SttModel(c),
                    () => CloudStt.Transcribe(c.BaseUrl, s.Key(c.Service), s.SttModel(c), samples, hint, !s.AutoLanguage, attempt.Token));
                Usage.RecordStt(c.Id, seconds);
                Reports.Step("dictation", $"speech to text done ({c.Id})");
                if (c.Id != s.Stt) warnings.Add($"{s.SttOption.Label} unavailable, used {c.Label}");
                break;
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception) when (weak && attempt.IsCancellationRequested)
            {
                weakSwitch = true; // out of time: the link is the problem, so another provider would wait the same
                break;
            }
            catch (Exception e)
            {
                Reports.DictationFailed("speech to text", c.Id, e, seconds);
                if (warnings.Count == 0) warnings.Add(TextTools.SttTrouble(c.Label, e.Message, Short(e.Message)));
            }
        }
        if (raw == null)
        {
            if (!ModelManager.Supported)
                throw new InvalidOperationException(warnings.FirstOrDefault() ?? "Choose Groq and add its API key in Settings › Speech & AI.");
            if (!ModelManager.IsReady)
                throw new InvalidOperationException(warnings.Count == 0
                    ? "No speech model: add a Groq key or download the offline model in Settings"
                    : warnings[0] + ", and the offline model isn't downloaded");
            if (weakSwitch && warnings.Count == 0) warnings.Add("Weak signal, transcribed offline");
            raw = await local.Transcribe(samples, hint, !s.AutoLanguage, ct);
            usedLocal = true;
        }
        var sttMs = clock.ElapsedMilliseconds;
        var baseText = TextTools.StripNoise(raw);
        StageChars = baseText.Length;
        Stage = 1;
        if (baseText.Length == 0 || TextTools.IsPunctuationOnly(baseText) || (sparse && TextTools.IsPhantom(baseText)) || TextTools.IsEcho(baseText, s.Words, sparse)) return new Outcome("", warnings.FirstOrDefault(), null);
        // Terminal commands (a setting, off by default): the dictation becomes a shell command that is pasted, never run. With the cue on,
        // only one that starts with "shell" does ("shell, show me the biggest files"), so prompts for an AI tool stay as said.
        var shell = s.ShellCommands && AppDetect.IsTerminal(app);
        if (shell && s.ShellCue)
        {
            var cue = ShellCue.Match(baseText);
            if (cue.Success) baseText = baseText[cue.Length..].Trim();
            else shell = false;
            if (baseText.Length == 0) return new Outcome("", warnings.FirstOrDefault(), null);
        }
        // A word spelled out letter by letter is offered for the dictionary in the app (nothing is added unasked).
        try { Heard?.Invoke(baseText); } catch { }

        // 2-4. Snippets + cleanup
        var (protectedText, map) = TextTools.Protect(baseText, s.Snippets);
        var cleaned = false;
        string? final = null;
        string? cleanupErr = null;
        // Quick mode: a short dictation with nothing for the AI to fix skips it and is tidied here, at once.
        var quick = !shell && s.QuickSkip && !s.Polish && !inPieces && s.Cleanup != "OFF"
            && TextTools.NothingToFix(baseText, map.Count > 0, s.StyleFor(category).Id, category.Id, s.CustomInstructions);
        // The link was too poor for the speech step: waiting on the cleanup service too would only add delay.
        foreach (var c in quick || weakSwitch ? Array.Empty<CleanupOption>() : CleanupOrder(s))
        {
            try
            {
                var r = await Cleanup.Run(s, c, protectedText, map.Count > 0, category, app?.Label, ct, inPieces, shell);
                Usage.RecordLlm(c.Id, r.InTokens, r.OutTokens);
                cleaned = true;
                final = TextTools.Restore(r.Text, map);
                if (c.Id != s.Cleanup) warnings.Add($"{s.CleanupOption.Label} unavailable, cleaned with {c.Label}");
                break;
            }
            catch (OperationCanceledException) when (userCt.IsCancellationRequested) { throw; }
            catch (Exception e)
            {
                if (!ct.IsCancellationRequested) Reports.DictationFailed("cleanup", c.Id, e, seconds);
                cleanupErr ??= ct.IsCancellationRequested ? "Cleanup took too long; basic cleanup used" : "Cleanup failed: " + Short(e.Message);
                if (ct.IsCancellationRequested) break; // out of time: the text is in hand, don't try a second service
            }
        }
        if (!cleaned && cleanupErr != null) warnings.Add(cleanupErr);
        if (shell && !cleaned && cleanupErr == null) warnings.Add("Command mode needs AI cleanup: turn it on and add its key in Settings");
        final ??= TextTools.Restore(TextTools.BasicClean(protectedText), map);

        var inv = System.Globalization.CultureInfo.InvariantCulture;
        var allMs = clock.ElapsedMilliseconds;
        Stage = 2;
        if (!usedLocal && !inPieces) SttRate = SttRate * 0.6f + 0.4f * (float)(sttMs / Math.Max(seconds, 3));
        if (cleaned) CleanRate = CleanRate * 0.6f + 0.4f * ((allMs - sttMs) / (float)Math.Max(baseText.Length, 40));
        LastTiming = string.Format(inv, "{0:0.0} s spoken · speech {1:0.00} s", seconds, sttMs / 1000.0) +
            (inPieces ? $" ({live!.Pieces} pieces)" : usedLocal ? $" (on device, {local.LastModel?.Id}{(weakSwitch ? ", weak signal" : "")})" : "") +
            (quick ? " · cleanup skipped, nothing to fix"
                : cleaned ? string.Format(inv, " · cleanup {0:0.00} s", (allMs - sttMs) / 1000.0)
                : s.Cleanup == "OFF" ? " · cleanup off"
                : weakSwitch ? " · weak signal, basic cleanup" : string.Format(inv, " · cleanup failed after {0:0.00} s", (allMs - sttMs) / 1000.0)) +
            string.Format(inv, " · total {0:0.00} s", allMs / 1000.0);
        lock (recent)
        {
            recent.Insert(0, DateTime.Now.ToString("HH:mm:ss", inv) + "  " + LastTiming);
            if (recent.Count > 20) recent.RemoveAt(20);
        }
        userCt.ThrowIfCancellationRequested();
        var now = entryId ?? DateTimeOffset.Now.ToUnixTimeMilliseconds();
        // A history file that's briefly locked must not stop the text from being pasted.
        try
        {
            var entry = new Entry
            {
                Id = now, Time = now, Text = final, Raw = baseText, DurationMs = (long)(seconds * 1000),
                Cleaned = cleaned, AppKey = app?.Key ?? "", AppLabel = app?.Label ?? "",
            };
            if (entryId != null) History.Replace(entry); else History.Add(entry);
        }
        catch { }
        Usage.RecordDictation(TextTools.WordCount(final), usedLocal);
        Usage.RecordEdits(AppDetect.FillerCount(baseText), cleaned ? AppDetect.CorrectionCount(baseText) : 0);
        string? plain = null;
        if (cleaned && s.Polish)
        {
            plain = TextTools.Restore(TextTools.BasicClean(protectedText), map);
            if (plain == final) plain = null;
        }
        return new Outcome(final, warnings.FirstOrDefault(), now, plain);
    }

    /** Keeps the audio for playback (after the text is delivered). Failed runs still get an entry. */
    public Task KeepAudio(float[] samples, long? entryId, string? error, ActiveApp? app, bool cancelled = false)
    {
        var s = Settings.Current;
        return Task.Run(() =>
        {
            var id = entryId;
            var pending = false;
            if (id == null && error != null)
            {
                var now = DateTimeOffset.Now.ToUnixTimeMilliseconds();
                History.Add(new Entry
                {
                    Id = now, Time = now, Pending = true,
                    Text = cancelled ? "Cancelled before it was transcribed." : "Transcription failed: " + error,
                    DurationMs = samples.Length * 1000L / Recorder.SampleRate, AppKey = app?.Key ?? "", AppLabel = app?.Label ?? "",
                });
                id = now;
                pending = true;
            }
            // A recording that still needs transcribing is kept even when "Don't save audio" is on, so it can be retried.
            if (id != null && (s.AudioKeepDays > 0 || pending))
            {
                AudioStore.Save(id.Value, samples);
                History.NotifyChanged();
            }
            AudioStore.Prune(s.AudioKeepDays);
        });
    }

    private static string Short(string m) => m.Length > 80 ? m[..80] : m;

    /**
     * Weak-signal mode, before anything is sent: true with no network at all, or when the warm-up taken while the
     * user talked failed, was slow, or still hadn't finished a couple of seconds in.
     */
    private bool PoorLink()
    {
        if (!Net.Online()) return true;
        var at = Interlocked.Read(ref warmedAt);
        var since = Environment.TickCount64 - at;
        // Nothing measured for this recording (a retry from history): only the check above to go by.
        if (at == 0 || since > 120_000) return false;
        if (warmDone) return warmMs < 0 || warmMs > Net.WeakWarmMs;
        return since > Net.WeakWarmMs;
    }

    /** Chosen cloud STT first (if keyed), then the other keyed cloud option. Empty = on-device. */
    private static IEnumerable<SttOption> SttOrder(Settings s)
    {
        if (s.Stt == "LOCAL") return Array.Empty<SttOption>();
        return new[] { s.SttOption }.Concat(Catalog.Stt.Where(o => o.Id != s.Stt))
            .Where(o => o.Id != "LOCAL" && s.Key(o.Service).Length > 0);
    }

    /** Chosen cleanup first, then one backup provider with a key. Empty = basic cleanup. */
    private static IEnumerable<CleanupOption> CleanupOrder(Settings s)
    {
        if (s.Cleanup == "OFF") return Array.Empty<CleanupOption>();
        return new[] { s.CleanupOption }.Concat(Catalog.Cleanup.Where(o => o.Id != s.Cleanup))
            .Where(o => o.Id != "OFF" && s.Key(o.Service).Length > 0).Take(2);
    }

    public void Dispose() => local.Dispose();
}
