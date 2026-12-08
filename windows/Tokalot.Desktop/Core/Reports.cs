using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Tokalot.Desktop.Core;

/**
 * Anonymous problem reports (Settings › Privacy › Send problem reports), the same as the Android app's Reports.kt.
 * When Tokalot crashes or a dictation fails at a step that isn't just a lost connection, a short report goes to the
 * developer's Sentry project. Reports are built here by hand from a fixed list of fields: the error type and where
 * in the code, the app version, the operating system, which dictation step failed and with what error code, and the
 * last [Trail] log lines before it. Never the words said or pasted, audio, notes, the dictionary, keys or names.
 * Error messages are cut short and anything in quotes, anything key-like, email addresses and the user's folder
 * name are blanked ([Scrub]).
 *
 * A crash is written to disk at once and sent on the next start; everything else goes out in the background. Each
 * one sent is kept on this computer ([Sent]) so Settings › Privacy › Sent reports can show exactly what left.
 */
public static class Reports
{
    /** Where reports go. A Sentry DSN only allows sending events to this one project, so it's safe in a public app. */
    private const string DsnKey = "20847ee64e3cdfa92f49738776611b54";
    private const string Endpoint = "https://o4512528812081152.ingest.us.sentry.io/api/4512563749912576/envelope/";
    public const int Trail = 30, KeepSent = 50;
    private const int MaxADay = 20;

    private static readonly LinkedList<JsonObject> trail = new();
    private static readonly HttpClient http = new() { Timeout = TimeSpan.FromSeconds(20) };
    private static readonly SemaphoreSlim gate = new(1, 1);
    private static bool ready;

    private static string Platform => OperatingSystem.IsWindows() ? "windows" : OperatingSystem.IsMacOS() ? "mac" : "linux";

    /** Once, at start: catches crashes and sends what's waiting. */
    public static void Init()
    {
        if (ready) return;
        ready = true;
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
        {
            try { if (Enabled && e.ExceptionObject is Exception x) Write(Event(x, "fatal", "crash", null, "Crash")); } catch { }
        };
        _ = Task.Run(Flush);
    }

    public static bool Enabled => ready && Settings.Current.ProblemReports == true;

    /** One line on the trail: a log line (no text that was said or typed goes in the log). */
    public static void Step(string category, string message)
    {
        var o = new JsonObject { ["timestamp"] = Now(), ["category"] = category, ["message"] = Scrub(message, 200) };
        lock (trail) { trail.AddLast(o); while (trail.Count > Trail) trail.RemoveFirst(); }
    }

    /**
     * A dictation step failed. step is "speech to text", "cleanup" or "dictation"; service the provider.
     * Lost connections and timeouts aren't reported: they are the network, not a bug.
     */
    public static void DictationFailed(string step, string? service, Exception e, double audioSeconds)
    {
        if (!Enabled || e is OperationCanceledException or TimeoutException or HttpRequestException) return;
        var http = HttpCode(e);
        if (e is IOException && http == null) return;
        // Setup problems (no model, no key) are told to the user, not reported.
        if (e is InvalidOperationException && (e.Message.StartsWith("No speech model") || e.Message.Contains("isn't downloaded"))) return;
        var tags = new Dictionary<string, string> { ["step"] = step, ["audio_s"] = ((int)audioSeconds).ToString() };
        if (service != null) tags["service"] = service;
        if (http != null) tags["http"] = http;
        var title = $"Dictation failed at {step}" + (service != null ? $" ({service})" : "") + (http != null ? $": HTTP {http}" : "");
        Send(Event(e, "error", "dictation", tags, title));
    }

    /** Something went wrong that the app got past, worth knowing about. */
    public static void Problem(string kind, Exception e)
    {
        if (Enabled) Send(Event(e, "error", kind, null, null));
    }

    /** A log the user chose to send (Send to developer). Asked first, so it goes whatever the switch says. */
    public static async Task<bool> SendLog(string name, string text)
    {
        var ev = Base("info", "log");
        ev["message"] = new JsonObject { ["formatted"] = name + " sent from the app" };
        var clean = string.Join("\n", text.Split('\n').TakeLast(2000).Select(l => Scrub(l, 400)));
        var ok = await Post(ev, name.ToLowerInvariant().Replace(' ', '-') + ".txt", clean);
        if (ok) Keep(ev, clean);
        return ok;
    }

    // ---------- building a report ----------

    private static double Now() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() / 1000.0;

    private static JsonObject Base(string level, string kind)
    {
        var version = Updater.CurrentVersion;
        JsonArray crumbs;
        lock (trail) crumbs = new JsonArray(trail.Select(c => (JsonNode)c.DeepClone()).ToArray());
        return new JsonObject
        {
            ["event_id"] = Guid.NewGuid().ToString("N"),
            ["timestamp"] = Now(),
            ["platform"] = "csharp",
            ["level"] = level,
            ["logger"] = kind,
            ["release"] = $"tokalot-{Platform}@{version}",
            ["environment"] = "release",
            ["user"] = new JsonObject { ["id"] = InstallId(), ["ip_address"] = null },
            ["tags"] = new JsonObject { ["kind"] = kind, ["app"] = Platform },
            ["contexts"] = new JsonObject
            {
                ["os"] = new JsonObject { ["name"] = Platform == "windows" ? "Windows" : Platform == "mac" ? "macOS" : "Linux", ["version"] = Environment.OSVersion.Version.ToString(), ["kernel_version"] = RuntimeInformation.OSDescription },
                ["device"] = new JsonObject { ["arch"] = RuntimeInformation.OSArchitecture.ToString() },
                ["runtime"] = new JsonObject { ["name"] = ".NET", ["version"] = Environment.Version.ToString() },
                ["app"] = new JsonObject { ["app_version"] = version },
            },
            ["breadcrumbs"] = new JsonObject { ["values"] = crumbs },
        };
    }

    private static JsonObject Event(Exception e, string level, string kind, Dictionary<string, string>? tags, string? title)
    {
        var ev = Base(level, kind);
        if (tags != null) foreach (var (k, v) in tags) ev["tags"]![k] = v;
        // Causes first, the error itself last, as Sentry expects.
        var chain = new List<Exception>();
        for (var x = e; x != null && chain.Count < 5; x = x.InnerException) chain.Add(x);
        chain.Reverse();
        var values = new JsonArray();
        foreach (var x in chain)
        {
            var frames = new JsonArray();
            var st = new System.Diagnostics.StackTrace(x, true).GetFrames();
            foreach (var f in st.Take(60).Reverse())
            {
                var m = f.GetMethod();
                var type = m?.DeclaringType?.FullName ?? "";
                frames.Add(new JsonObject
                {
                    ["module"] = type, ["function"] = m?.Name ?? "?", ["filename"] = Path.GetFileName(f.GetFileName() ?? ""),
                    ["lineno"] = f.GetFileLineNumber(), ["in_app"] = type.StartsWith("Tokalot"),
                });
            }
            values.Add(new JsonObject
            {
                ["type"] = x.GetType().Name, ["module"] = x.GetType().Namespace ?? "", ["value"] = Scrub(x.Message, 200),
                ["stacktrace"] = new JsonObject { ["frames"] = frames },
            });
        }
        ev["exception"] = new JsonObject { ["values"] = values };
        if (title != null) ev["message"] = new JsonObject { ["formatted"] = title };
        return ev;
    }

    /** An error message or log line with nothing personal left in it. */
    public static string Scrub(string? s, int max)
    {
        if (string.IsNullOrEmpty(s)) return "";
        if (s.Length > max) s = s[..max];
        s = Regex.Replace(s, "\"[^\"]*\"|“[^”]*”|'[^']{3,}'", "\"…\"");
        s = Regex.Replace(s, @"[\w.+-]+@[\w-]+\.[\w.]+", "(email)");
        s = Regex.Replace(s, @"[A-Za-z0-9_\-]{24,}", "(key)");
        s = Regex.Replace(s, @"(?i)([\\/](?:Users|home)[\\/])[^\\/\s]+", "$1…");
        return s;
    }

    private static string? HttpCode(Exception e)
    {
        for (var x = e; x != null; x = x.InnerException)
        {
            var m = Regex.Match(x.Message, @"^HTTP (\d{3})");
            if (m.Success) return m.Groups[1].Value;
        }
        return null;
    }

    // ---------- sending ----------

    private static string Dir(string name) => Paths.Dir(Path.Combine("reports", name));

    private static void Write(JsonObject ev) =>
        File.WriteAllText(Path.Combine(Dir("pending"), $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}-{((string)ev["event_id"]!)[..6]}.json"), ev.ToJsonString());

    private static void Send(JsonObject ev)
    {
        try { Write(ev); } catch { return; }
        _ = Task.Run(Flush);
    }

    /** Sends what's waiting, oldest first. Kept for next time if the computer is offline. */
    private static async Task Flush()
    {
        if (!await gate.WaitAsync(0)) return;
        try
        {
            foreach (var f in Directory.GetFiles(Dir("pending"), "*.json").OrderBy(x => x, StringComparer.Ordinal))
            {
                JsonObject? ev = null;
                try { ev = JsonNode.Parse(File.ReadAllText(f)) as JsonObject; } catch { }
                if (!Enabled || ev == null || !Allowed(ev)) { try { File.Delete(f); } catch { } continue; }
                if (!await Post(ev, null, null)) return;
                Keep(ev, null);
                try { File.Delete(f); } catch { }
            }
        }
        catch { }
        finally { gate.Release(); }
    }

    /** At most [MaxADay] a day, and the same problem once an hour, so a loop can't flood anything. */
    private static bool Allowed(JsonObject ev)
    {
        var f = Path.Combine(Dir(""), "limits.json");
        JsonObject state;
        try { state = JsonNode.Parse(File.ReadAllText(f)) as JsonObject ?? new(); } catch { state = new(); }
        var day = DateTimeOffset.UtcNow.ToUnixTimeSeconds() / 86400;
        var count = state["day"]?.GetValue<long>() == day ? state["count"]?.GetValue<int>() ?? 0 : 0;
        if (count >= MaxADay) return false;
        var text = ev["exception"]?.ToJsonString() ?? ev["message"]?.ToJsonString() ?? "";
        var sig = "sig_" + Convert.ToHexString(System.Security.Cryptography.SHA1.HashData(Encoding.UTF8.GetBytes(text.Length > 400 ? text[..400] : text)))[..12];
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        if (state[sig] is JsonValue last && now - last.GetValue<long>() < 3600) return false;
        state["day"] = day; state["count"] = count + 1; state[sig] = now;
        try { File.WriteAllText(f, state.ToJsonString()); } catch { }
        return true;
    }

    private static async Task<bool> Post(JsonObject ev, string? file, string? attachment)
    {
        try
        {
            var body = new MemoryStream();
            void Line(string s) { var b = Encoding.UTF8.GetBytes(s + "\n"); body.Write(b); }
            Line(new JsonObject { ["event_id"] = (string)ev["event_id"]!, ["sent_at"] = DateTimeOffset.UtcNow.ToString("o") }.ToJsonString());
            var evBytes = Encoding.UTF8.GetBytes(ev.ToJsonString());
            Line(new JsonObject { ["type"] = "event", ["length"] = evBytes.Length }.ToJsonString());
            body.Write(evBytes); body.WriteByte((byte)'\n');
            if (file != null && attachment != null)
            {
                var a = Encoding.UTF8.GetBytes(attachment);
                Line(new JsonObject { ["type"] = "attachment", ["length"] = a.Length, ["filename"] = file, ["content_type"] = "text/plain" }.ToJsonString());
                body.Write(a); body.WriteByte((byte)'\n');
            }
            using var req = new HttpRequestMessage(HttpMethod.Post, Endpoint) { Content = new ByteArrayContent(body.ToArray()) };
            req.Content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/x-sentry-envelope");
            req.Headers.TryAddWithoutValidation("X-Sentry-Auth", $"Sentry sentry_version=7, sentry_key={DsnKey}, sentry_client=tokalot-{Platform}/1");
            using var res = await http.SendAsync(req);
            return res.IsSuccessStatusCode || (int)res.StatusCode == 429; // 429: Sentry is full for now; don't keep retrying
        }
        catch { return false; }
    }

    // ---------- what was sent ----------

    public sealed record Sent(DateTime At, string Title, string Text);

    private static void Keep(JsonObject ev, string? attachment)
    {
        try
        {
            var title = ev["message"]?["formatted"]?.GetValue<string>()
                ?? (ev["exception"]?["values"] is JsonArray v && v.Count > 0 ? $"{v[^1]?["type"]} in the {ev["logger"]}" : "Report");
            var pretty = ev.ToJsonString(new System.Text.Json.JsonSerializerOptions { WriteIndented = true, Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping });
            var text = pretty + (attachment != null ? "\n\nAttached:\n" + attachment : "");
            File.WriteAllText(Path.Combine(Dir("sent"), $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}.json"), new JsonObject { ["title"] = title, ["text"] = text }.ToJsonString());
            foreach (var old in Directory.GetFiles(Dir("sent"), "*.json").OrderByDescending(x => x, StringComparer.Ordinal).Skip(KeepSent)) File.Delete(old);
        }
        catch { }
    }

    /** Reports sent from this computer, newest first. */
    public static List<Sent> SentList()
    {
        var output = new List<Sent>();
        try
        {
            foreach (var f in Directory.GetFiles(Dir("sent"), "*.json").OrderByDescending(x => x, StringComparer.Ordinal))
            {
                try
                {
                    var o = JsonNode.Parse(File.ReadAllText(f))!;
                    var at = DateTimeOffset.FromUnixTimeMilliseconds(long.Parse(Path.GetFileNameWithoutExtension(f))).LocalDateTime;
                    output.Add(new Sent(at, o["title"]!.GetValue<string>(), o["text"]!.GetValue<string>()));
                }
                catch { }
            }
        }
        catch { }
        return output;
    }

    public static void ClearSent()
    {
        try { foreach (var f in Directory.GetFiles(Dir("sent"))) File.Delete(f); } catch { }
    }

    /** A random number made the first time a report goes out. Not tied to the computer, the user or any account. */
    private static string InstallId()
    {
        var f = Path.Combine(Dir(""), "install-id.txt");
        try { if (File.Exists(f)) { var id = File.ReadAllText(f).Trim(); if (id.Length == 32) return id; } } catch { }
        var n = Guid.NewGuid().ToString("N");
        try { File.WriteAllText(f, n); } catch { }
        return n;
    }

    /** The app's own log (log.txt), for Send to developer. */
    public static string ReadLog()
    {
        try { return Files.ReadText(Paths.File("log.txt")); } catch { return ""; }
    }
}
