using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Tokalot.Desktop.Core;

/**
 * Keeps each provider on its newest model of the right kind, so a model the provider retires never stops
 * dictation. Once a day (and right away when a request says the model is gone) it asks each provider with a
 * key for its model list and picks, for every choice of that provider, the newest model of the same family:
 * OpenAI's newest transcribe model and newest Luna, Anthropic's newest Haiku, Google's newest stable
 * Flash-Lite, Groq's Whisper and GPT-OSS. A model name typed in Settings still wins (pinned).
 * Same rules as the Android app's AutoModels.
 */
public static class AutoModels
{
    public static readonly TimeSpan CheckEvery = TimeSpan.FromHours(24);

    /**
     * Models that used to be built in. A copy of one sitting in the model box was the old default shown
     * there, not a choice the user made, so it doesn't pin anything.
     */
    public static readonly HashSet<string> OldDefaults = new() { "gpt-4o-transcribe", "gpt-4.1-nano", "gemini-3.1-flash-lite-preview", "claude-haiku-4-5" };

    public sealed record Listed(string Id, long Created);

    /** "stt:OPENAI", "cleanup:CLAUDE"… the key a pick is saved under. */
    public static string Kind(SttOption o) => "stt:" + o.Id;
    public static string Kind(CleanupOption o) => "cleanup:" + o.Id;

    private static readonly Regex Dated = new(@"-\d{4}-?\d{2}-?\d{2}$");
    private static bool Has(string id, params string[] words) => words.Any(id.Contains);

    /** The newest fitting model in listed for kind, or null to keep the built-in one. */
    public static string? Pick(string kind, IEnumerable<Listed> listed)
    {
        var all = listed.Select(l => l with { Id = l.Id.StartsWith("models/") ? l.Id["models/".Length..] : l.Id }).ToList();
        static string? Newest(IEnumerable<Listed> l) => l.OrderByDescending(x => x.Created).FirstOrDefault()?.Id;
        switch (kind)
        {
            // gpt-transcribe today. Live/realtime ones need a streaming connection; mini and diarize are lesser kinds.
            case "stt:OPENAI":
                return Newest(all.Where(x => x.Id.Contains("transcribe") && !Has(x.Id, "live", "realtime", "diarize", "mini", "tts") && !Dated.IsMatch(x.Id)));
            // Turbo is the fast one Tokalot is built around; distil was English-only and retired.
            case "stt:GROQ":
                return all.Where(x => x.Id.Contains("whisper") && !x.Id.Contains("distil"))
                    .OrderByDescending(x => x.Id.Contains("turbo")).ThenByDescending(x => x.Created).FirstOrDefault()?.Id;
            // OpenAI's small, fast family (gpt-6-luna today).
            case "cleanup:OPENAI":
                return Newest(all.Where(x => x.Id.Contains("luna") && !Has(x.Id, "audio", "realtime", "search", "tts", "transcribe", "image") && !Dated.IsMatch(x.Id)));
            case "cleanup:CLAUDE":
            {
                var best = Newest(all.Where(x => x.Id.StartsWith("claude-haiku")));
                if (best == null) return null;
                // A dated id that also has a short name: use the short one.
                var alias = Regex.Replace(best, @"-\d{8}$", "");
                return alias != best && all.Any(x => x.Id == alias) ? alias : best;
            }
            // Preview models are retired within months (that is what broke gemini-3.1-flash-lite-preview), so a
            // stable one wins; a preview only when there is no stable Flash-Lite at all.
            case "cleanup:GEMINI":
            {
                static double Version(string id)
                {
                    var m = Regex.Match(id, @"^gemini-(\d+(?:\.\d+)?)");
                    return m.Success && double.TryParse(m.Groups[1].Value, System.Globalization.NumberStyles.Float,
                        System.Globalization.CultureInfo.InvariantCulture, out var v) ? v : 0;
                }
                static bool Stable(string id) => !Has(id, "preview", "exp") && !Regex.IsMatch(id, @"-\d{2}-\d{4}$|-\d{3}$");
                return all.Where(x => x.Id.StartsWith("gemini-") && x.Id.Contains("flash-lite")
                        && !Has(x.Id, "tts", "image", "audio", "live", "embedding", "latest", "thinking"))
                    .OrderByDescending(x => Stable(x.Id)).ThenByDescending(x => Version(x.Id)).ThenBy(x => x.Id.Length)
                    .FirstOrDefault()?.Id;
            }
            case "cleanup:GROQ":
            {
                var oss = all.Where(x => x.Id.Contains("gpt-oss") && !x.Id.Contains("safeguard")).ToList();
                // The small one while Groq still serves it; else the newest GPT-OSS.
                var groqDefault = Catalog.Cleanup.First(c => c.Id == "GROQ").Model;
                return (oss.FirstOrDefault(x => x.Id == groqDefault)
                    ?? oss.Where(x => x.Id.Contains("20b")).OrderByDescending(x => x.Created).FirstOrDefault()
                    ?? oss.OrderByDescending(x => x.Created).FirstOrDefault())?.Id;
            }
            default:
                return null;
        }
    }

    /** The model list in any of the usual shapes (OpenAI, Groq, Gemini: created in seconds; Anthropic: created_at). */
    public static List<Listed> Parse(string body)
    {
        var list = new List<Listed>();
        if (JsonNode.Parse(body)?["data"] is not JsonArray data) return list;
        foreach (var o in data)
        {
            var id = o?["id"]?.ToString();
            if (string.IsNullOrWhiteSpace(id)) continue;
            long created = 0;
            try
            {
                if (o!["created"] is JsonValue c) created = c.GetValue<long>();
                else if (o["created_at"] is JsonValue ca && DateTimeOffset.TryParse(ca.ToString(), out var at)) created = at.ToUnixTimeSeconds();
            }
            catch { }
            list.Add(new Listed(id!, created));
        }
        return list;
    }

    /** True when a request failed because the model is gone or renamed, not because of the key, the audio or the network. */
    public static bool Retired(Exception e)
    {
        var m = (e.Message ?? "").ToLowerInvariant();
        if (m.StartsWith("http 404")) return true;
        if (!m.StartsWith("http 400")) return false;
        return m.Contains("model") && new[]
        {
            "not found", "does not exist", "decommission", "deprecat", "retired", "no longer", "not supported",
            "invalid model", "unknown model", "not available", "shut down",
        }.Any(m.Contains);
    }

    /**
     * How hard a reasoning model should think before cleaning up text: as little as it allows, so cleanup
     * stays under a second. Null for models that don't take the setting.
     */
    public static string? ReasoningEffort(string model)
    {
        if (model.Contains("gpt-oss")) return "low";
        if (model.Contains("-luna") || model.Contains("-sol") || Regex.IsMatch(model, @"^gpt-(5\.[1-9]|[6-9])")) return "none";
        if (model.StartsWith("gpt-5")) return "minimal";
        if (Regex.IsMatch(model, @"^o\d")) return "low";
        return null;
    }

    /** gpt-transcribe takes a list of languages; Whisper and the gpt-4o models take one. */
    public static bool LanguagesList(string model) => model.StartsWith("gpt-") && !model.StartsWith("gpt-4o");

    // ---- Checking

    private static readonly HashSet<string> Running = new();

    /** Starts a check in the background for each provider with a key whose last check is over a day old. */
    public static void RefreshSoon(Settings s)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        foreach (var (service, _, _) in Catalog.Services)
        {
            if (s.Key(service).Length == 0) continue;
            if (now - s.AutoChecked.GetValueOrDefault(service) < (long)CheckEvery.TotalMilliseconds) continue;
            lock (Running) if (!Running.Add(service)) continue;
            _ = Task.Run(async () =>
            {
                try { await Refresh(s, service); }
                catch { }
                finally { lock (Running) Running.Remove(service); }
            });
        }
    }

    /** Asks service for its models now and saves the picks. Throws when the provider can't be reached. */
    public static async Task Refresh(Settings s, string service, CancellationToken ct = default)
    {
        var key = s.Key(service);
        if (key.Length == 0) return;
        var baseUrl = Catalog.Stt.FirstOrDefault(o => o.Service == service)?.BaseUrl
            ?? Catalog.Cleanup.FirstOrDefault(o => o.Service == service)?.BaseUrl;
        if (baseUrl == null) return;
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(8000);
        using var req = new HttpRequestMessage(HttpMethod.Get, baseUrl + (service == "anthropic" ? "/models?limit=1000" : "/models"));
        if (service == "anthropic") { req.Headers.TryAddWithoutValidation("x-api-key", key); req.Headers.TryAddWithoutValidation("anthropic-version", "2023-06-01"); }
        else req.Headers.TryAddWithoutValidation("Authorization", "Bearer " + key);
        using var res = await Net.Http.SendAsync(req, cts.Token);
        var body = await res.Content.ReadAsStringAsync(cts.Token);
        if (!res.IsSuccessStatusCode) throw new IOException($"HTTP {(int)res.StatusCode}: {Net.ErrorMessage(body)}");
        var listed = Parse(body);
        if (listed.Count == 0) return;
        lock (s.AutoModels)
        {
            foreach (var o in Catalog.Stt.Where(o => o.Service == service))
                if (Pick(Kind(o), listed) is { } m) s.AutoModels[Kind(o)] = m;
            foreach (var o in Catalog.Cleanup.Where(o => o.Service == service))
                if (Pick(Kind(o), listed) is { } m) s.AutoModels[Kind(o)] = m;
            s.AutoChecked[service] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        }
        try { s.Save(); } catch { }
    }

    /**
     * Runs work; when it fails because the model is gone, checks service for the newest model right away
     * and, if that gives a different one, runs work once more (current reads the model in use).
     */
    public static async Task<T> RetryIfRetired<T>(Settings s, string? service, Func<string> current, Func<Task<T>> work)
    {
        try { return await work(); }
        catch (Exception e) when (service != null && Retired(e))
        {
            var before = current();
            try { await Refresh(s, service); } catch { throw e; }
            if (current() == before) throw;
            return await work();
        }
    }

    /**
     * Posts a chat request; if the model turns down the reasoning setting, sends it again without it, so a
     * model with different rules still answers.
     */
    public static async Task<JsonNode> PostChat(string url, IDictionary<string, string> headers, JsonObject body, int timeoutMs,
        CancellationToken ct = default)
    {
        try { return await Net.PostJson(url, headers, body, timeoutMs, ct); }
        catch (IOException e) when (e.Message.StartsWith("HTTP 400") && body.ContainsKey("reasoning_effort")
                                    && e.Message.Contains("reasoning", StringComparison.OrdinalIgnoreCase))
        {
            body.Remove("reasoning_effort");
            return await Net.PostJson(url, headers, body, timeoutMs, ct);
        }
    }
}
