using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json.Nodes;
using System.Threading;
using System.Threading.Tasks;

namespace Tokalot.Desktop.Core;

/**
 * Recordings added to Notes (a WhatsApp voice message saved to the PC, say) and what a note can carry besides its
 * text: the recording, the time of every word, its summaries and its index. The same layout as the Android app:
 * each such note has a folder, notes-media/<note id>/, holding info.json and, for a recording, audio.<ext>. A
 * recording gets its folder first and becomes a note once it's transcribed, so one that fails stays on the Notes
 * page with Try again. Only the note's text syncs; the folder stays on this computer.
 */
public static class NoteImport
{
    public const string DirName = "notes-media";
    private static readonly object Gate = new();
    private static readonly HashSet<long> Running = new();

    /** Something changed (a recording finished or failed). Raised on a worker thread. */
    public static event Action? Changed;

    public sealed class Info
    {
        public long Id { get; init; }
        public JsonObject O { get; init; } = new();
        public string Status => (string?)O["status"] ?? ""; // pending, failed, done; "" for a text note's summaries only
        public string Error => (string?)O["error"] ?? "";
        public string? Audio => (string?)O["audio"] is { Length: > 0 } a ? a : null;
        public string Name => (string?)O["name"] ?? "";
        /** The note's short title, made by the AI or by Rename. titleOff: the user cleared it, so don't make another. */
        public string? Title => (string?)O["title"] is { Length: > 0 } t ? t : null;
        public bool TitleOff => (bool?)O["titleOff"] ?? false;
        /** This note's own Skip silence / Skip ums from its ⋮ menu, or null to follow Settings › Notes. Same keys as Android. */
        public bool? SkipSilence => (bool?)O["skipSilence"];
        public bool? SkipUms => (bool?)O["skipUms"];
        public double Duration => (double?)O["duration"] ?? 0;
        public List<NoteMedia.Segment> Segments => (O["segments"] as JsonArray)?.Select(s =>
            new NoteMedia.Segment((double)s![0]!, (double)s[1]!, (string)s[2]!)).ToList() ?? new();
        public string? Summary(int level) => (string?)O["summaries"]?[level.ToString()] is { Length: > 0 } s ? s : null;
        public List<NoteMedia.Word> Words => (O["words"] as JsonArray)?.Select(w =>
            new NoteMedia.Word((string)w![0]!, (double)w[1]!, (double)w[2]!)).ToList() ?? new();
        /** It goes on Home, not the Notes page, once it's a note (something shared or dropped in). */
        public bool Home => (bool?)O["home"] ?? false;
        /** A WhatsApp chat being read in: the export's file in the folder, and how far transcribing its voice messages got. */
        public string? ChatFile => (string?)O["chat"] is { Length: > 0 } c ? c : null;
        public string Progress => (string?)O["progress"] ?? "";
        /** A chat's voice messages: ask (waiting for the person's choice), run, done, off (left out) or failed. */
        public string VoiceState => (string?)O["voiceState"] ?? "";
        public int VoiceCount => (int?)O["voiceCount"] ?? 0;
        public double VoiceSeconds => (double?)O["voiceSeconds"] ?? 0;
        public double VoiceBilled => (double?)O["voiceBilled"] ?? 0;
        /** Transcripts so far, by file name ("" no speech; WhatsAppChat.Unreadable and Missing mark the ones that can't be). */
        public Dictionary<string, string> Voice => (O["voice"] as JsonObject)?.Where(kv => kv.Value != null)
            .ToDictionary(kv => kv.Key, kv => (string)kv.Value!) ?? new();
        /** Paused until then: at Groq's limit ("limit") or without internet ("offline"). */
        public DateTimeOffset? ResumeAt => (long?)O["resumeAt"] is { } ms ? DateTimeOffset.FromUnixTimeMilliseconds(ms) : null;
        public string WaitWhy => (string?)O["waitWhy"] ?? "";
        /** The app a shared recording came from ("WhatsApp"), if known. */
        public string? Source => (string?)O["source"] is { Length: > 0 } src ? src : null;
        /** Bumped when how silence is found changes, so notes listened to before are listened to again. 2: even pauses. */
        public const int SilenceV = 2;
        /** The stretches with no voice, found once and kept (see NoteMedia.SilenceCuts). */
        public List<NoteMedia.Cut>? Silence => (int?)O["silenceV"] != SilenceV ? null : (O["silence"] as JsonArray)?.Select(c => new NoteMedia.Cut((double)c![0]!, (double)c[1]!)).ToList();
        public List<NoteMedia.Point>? Index => (O["index"] as JsonArray)?.Select(p =>
            new NoteMedia.Point((double)p![0]!, (string)p[1]!, (string)p[2]!)).ToList();
    }

    private static string Root => Paths.Dir(DirName);
    private static string Folder(long id) => Path.Combine(Root, id.ToString());
    private static string InfoPath(long id) => Path.Combine(Folder(id), "info.json");

    public static Info? Get(long id)
    {
        lock (Gate)
        {
            try { return File.Exists(InfoPath(id)) ? new Info { Id = id, O = JsonNode.Parse(File.ReadAllText(InfoPath(id)))!.AsObject() } : null; }
            catch { return null; }
        }
    }

    public static string? AudioFile(long id) =>
        Get(id)?.Audio is { } a && File.Exists(Path.Combine(Folder(id), a)) ? Path.Combine(Folder(id), a) : null;

    /** Changes a note's info.json (made if it isn't there yet) through a side file, so a crash can't half-write it. */
    public static void Update(long id, Action<JsonObject> change)
    {
        lock (Gate)
        {
            Directory.CreateDirectory(Folder(id));
            JsonObject o;
            try { o = File.Exists(InfoPath(id)) ? JsonNode.Parse(File.ReadAllText(InfoPath(id)))!.AsObject() : new(); }
            catch { o = new(); }
            change(o);
            var tmp = InfoPath(id) + ".tmp";
            File.WriteAllText(tmp, o.ToJsonString());
            File.Move(tmp, InfoPath(id), true);
        }
    }

    public static void DeleteMedia(long id)
    {
        try { if (Directory.Exists(Folder(id))) Directory.Delete(Folder(id), true); } catch { }
    }

    private static IEnumerable<long> Ids() =>
        Directory.EnumerateDirectories(Root).Select(d => long.TryParse(Path.GetFileName(d), out var v) ? v : 0).Where(v => v > 0);

    /** Recordings that aren't notes yet: being transcribed, or failed. Newest first. */
    /** Whether any import is being transcribed right now. */
    public static bool AnyRunning() { lock (Running) return Running.Count > 0; }

    public static List<Info> Waiting() =>
        Ids().Select(Get).Where(i => i is { Status: "pending" or "failed" or "ask" }).Select(i => i!).OrderByDescending(i => i.Id).ToList();

    public static bool IsRunning(long id) { lock (Running) return Running.Contains(id); }

    /** Removes the folders of notes deleted on another device. Ones still waiting to become a note are kept. */
    public static void Prune(ISet<long> noteIds)
    {
        foreach (var id in Ids().ToList())
        {
            if (noteIds.Contains(id) || IsRunning(id)) continue;
            if (Get(id)?.Status is "pending" or "failed" or "ask") continue;
            DeleteMedia(id);
        }
    }

    /** File types the transcription services take. WhatsApp's .opus is Ogg inside. */
    public static readonly string[] Extensions = { ".ogg", ".opus", ".oga", ".m4a", ".mp3", ".mp4", ".wav", ".webm", ".flac", ".aac", ".mpeg", ".mpga" };

    private static string Mime(string ext) => ext switch
    {
        "ogg" => "audio/ogg", "m4a" or "mp4" => "audio/mp4", "mp3" or "mpeg" or "mpga" => "audio/mpeg",
        "wav" => "audio/wav", "webm" => "audio/webm", "flac" => "audio/flac", _ => "application/octet-stream",
    };

    /** A new id with an empty folder. */
    private static long NewFolder()
    {
        lock (Gate)
        {
            var taken = Notes.All().Select(n => n.Id).ToHashSet();
            var id = DateTimeOffset.Now.ToUnixTimeMilliseconds();
            while (taken.Contains(id) || Directory.Exists(Folder(id))) id++;
            Directory.CreateDirectory(Folder(id));
            return id;
        }
    }

    /** Copies a recording in and starts transcribing it in the background. False if it couldn't be read. [home]: dropped or pasted in, so it goes on Home. */
    public static bool AddRecording(Settings s, string path, bool home = false)
    {
        var id = NewFolder();
        var folder = Folder(id);
        var ext = Path.GetExtension(path).TrimStart('.').ToLowerInvariant() switch
        {
            "opus" or "oga" => "ogg", "aac" => "m4a", var e when e.Length > 0 => e, _ => "ogg",
        };
        var file = "audio." + ext;
        try
        {
            File.Copy(path, Path.Combine(folder, file));
            if (new FileInfo(Path.Combine(folder, file)).Length == 0) throw new IOException("empty");
        }
        catch { DeleteMedia(id); return false; }
        var length = GuessSeconds(Path.Combine(folder, file));
        var ask = length > AskAboveSeconds;
        Update(id, o =>
        {
            o["status"] = ask ? "ask" : "pending"; o["audio"] = file; o["name"] = Path.GetFileName(path); if (home) o["home"] = true;
            // The same fields a chat has, so the pop-up works out cost and time the same way.
            o["duration"] = Math.Round(length); o["voiceCount"] = 1; o["voiceSeconds"] = Math.Round(length); o["voiceBilled"] = Math.Round(Math.Max(10, length));
        });
        if (ask) Changed?.Invoke(); else _ = Transcribe(s, id);
        return true;
    }

    /**
     * A recording's length without decoding it: from the last Ogg page (Opus counts at 48 kHz), a WAV header, or else
     * its size at 128 kbit/s, which guesses long rather than short. Good enough to decide whether to ask first.
     */
    public static double GuessSeconds(string path)
    {
        try
        {
            var b = File.ReadAllBytes(path);
            var ext = Path.GetExtension(path).ToLowerInvariant();
            if (ext is ".ogg" or ".opus" or ".oga")
                for (var k = b.Length - 27; k >= 0 && k >= b.Length - 70000; k--)
                {
                    if (b[k] != 'O' || b[k + 1] != 'g' || b[k + 2] != 'g' || b[k + 3] != 'S') continue;
                    var granule = BitConverter.ToInt64(b, k + 6);
                    if (granule > 0) return granule / 48000.0;
                    break;
                }
            if (ext == ".wav" && b.Length > 44 && BitConverter.ToInt32(b, 28) is var rate and > 0) return (b.Length - 44) / (double)rate;
            return b.Length * 8 / 128000.0;
        }
        catch { return 0; }
    }

    /**
     * Reads in a chat exported from WhatsApp (.zip or .txt). The note is made on Home right away, with each voice
     * message marked where it was sent; their transcripts are filled in as they come back (see [RunVoice]). A chat with
     * more than [AskAboveSeconds] of voice audio waits for the person to choose how (see [Advice]). The export is kept
     * in the note's folder so transcribing can carry on after a restart. False if it isn't a chat Tokalot can read.
     */
    public static bool AddChat(Settings s, string path, string? display = null)
    {
        WhatsAppChat.Chat chat;
        try { chat = WhatsAppChat.Read(path, display); }
        catch { return false; }
        if (chat.Messages.Count == 0) return false;
        var id = NewFolder();
        var file = "chat" + Path.GetExtension(path).ToLowerInvariant();
        var copy = Path.Combine(Folder(id), file);
        try { File.Copy(path, copy); }
        catch { DeleteMedia(id); return false; }
        var lengths = WhatsAppChat.Durations(copy, VoiceFiles(chat));
        var name = chat.Name.Length > 0 ? "WhatsApp chat with " + chat.Name : "WhatsApp chat";
        var state = lengths.Count == 0 ? "done" : lengths.Values.Sum() > AskAboveSeconds ? "ask" : "run";
        Update(id, o =>
        {
            o["status"] = "done"; o["chat"] = file; o["home"] = true; o["source"] = "WhatsApp";
            o["name"] = name; o["title"] = name;
            o["voiceState"] = state;
            o["voiceCount"] = lengths.Count;
            o["voiceSeconds"] = Math.Round(lengths.Values.Sum());
            o["voiceBilled"] = Math.Round(lengths.Values.Sum(d => Math.Max(10, d))); // Groq bills at least 10 s a recording
            // Voice messages the export doesn't have (saved without media) say so in the note.
            var missing = VoiceFiles(chat).Where(f => !lengths.ContainsKey(f)).ToList();
            if (missing.Count > 0) o["voice"] = new JsonObject(missing.Select(f => KeyValuePair.Create(f, (JsonNode?)WhatsAppChat.Missing)));
        });
        Notes.Add(WhatsAppChat.Format(chat.Messages, Get(id)?.Voice, state == "run" ? Later : NotYet), id, home: true);
        if (state == "run") _ = RunVoice(s, id);
        Changed?.Invoke();
        return true;
    }

    /**
     * Voice audio above this (10 minutes, in a chat or one recording) asks first, with every way to do it and its cost
     * and time (Shelby's pick, January 2027; it was 2 hours and chats only). Same as Android's ASK_ABOVE_SECONDS.
     */
    public const double AskAboveSeconds = 10 * 60;

    /** This many voice messages turned down in a row stops a chat (see [RunVoice]). */
    public const int TurnedDownStop = 3;
    private const string Later = "(voice message, transcribing…)";
    private const string NotYet = "(voice message, not transcribed)";

    private static List<string> VoiceFiles(WhatsAppChat.Chat chat) =>
        chat.Messages.Select(m => m.Attachment).Where(WhatsAppChat.IsAudio).Select(f => f!).Distinct().ToList();

    /** Chats whose voice messages are waiting for a choice, being transcribed, paused (by the person or a limit) or stopped by an error. */
    public static List<Info> VoiceJobs() =>
        Ids().Select(Get).Where(i => i is { ChatFile: not null, VoiceState: "ask" or "run" or "paused" or "failed" }).Select(i => i!).OrderByDescending(i => i.Id).ToList();

    /** Pause: the chat stops after the voice message it's on and waits, with what's done in the note, until Resume. */
    public static void PauseVoice(long id)
    {
        Update(id, o => { o["voiceState"] = "paused"; o.Remove("resumeAt"); o.Remove("waitWhy"); });
        FlushChat(id);
        Changed?.Invoke();
    }

    /**
     * What import [id] is transcribed with from now on: "GROQ", "OPENAI", "local" (this computer) or null (Settings'
     * choice). A chat that's running switches at its next voice message; one waiting at a limit carries on at once.
     */
    public static void SetVia(Settings s, long id, string? via)
    {
        Update(id, o => { if (via == null) o.Remove("voiceVia"); else o["voiceVia"] = via; o.Remove("resumeAt"); o.Remove("waitWhy"); o.Remove("error"); });
        if (Get(id) is { ChatFile: not null, VoiceState: "run" } && !IsRunning(id)) _ = RunVoice(s, id);
        Changed?.Invoke();
    }

    /** Voice messages of chat [i] not transcribed yet (ones the export left out don't count). */
    public static int Remaining(Info i) => Math.Max(0, i.VoiceCount - i.Voice.Values.Count(v => v != WhatsAppChat.Missing));

    /**
     * Everything brought in that the Imports page tracks: every WhatsApp chat with voice messages, whatever its state,
     * and single recordings still being transcribed or that failed. Newest first.
     */
    public static List<Info> Imports() =>
        Ids().Select(Get).Where(i => i is { ChatFile: not null, VoiceCount: > 0 } || i is { ChatFile: null, Audio: not null, Status: "pending" or "failed" or "ask" })
            .Select(i => i!).OrderByDescending(i => i.Id).ToList();

    /** The person's choice on a big chat: transcribe the voice messages ([go]) or leave them out, and how ([via]). */
    public static void ChooseVoice(Settings s, long id, bool go, string? via = null)
    {
        Update(id, o =>
        {
            o["voiceState"] = go ? "run" : "off"; o.Remove("error"); o.Remove("resumeAt"); o.Remove("waitWhy"); o.Remove("modelPct");
            // "local" (on this computer) or "cloud" (as Settings says); null keeps what was picked (Resume, Try again, Finish the rest)
            if (via == "cloud") o.Remove("voiceVia"); else if (via != null) o["voiceVia"] = via;
        });
        if (go) _ = RunVoice(s, id);
        else FlushChat(id);
        Changed?.Invoke();
    }

    /** At start: carries on with every chat that was transcribing when Tokalot closed. */
    public static void ResumeChats(Settings s)
    {
        try
        {
            foreach (var i in Ids().Select(Get))
            {
                if (i is { ChatFile: not null, VoiceState: "run" }) _ = RunVoice(s, i.Id);
                // Read in by 1.35.0, which made the note only at the end.
                else if (i is { ChatFile: not null, Status: "pending" or "failed" } && i.VoiceState.Length == 0) _ = Transcribe(s, i.Id);
            }
        }
        catch { }
    }

    /** The note's text from what's been transcribed so far. */
    private static void FlushChat(long id)
    {
        if (Get(id) is not { ChatFile: { } file } info) return;
        try
        {
            var chat = WhatsAppChat.Read(Path.Combine(Folder(id), file), info.Name);
            var text = WhatsAppChat.Format(chat.Messages, info.Voice, info.VoiceState is "run" ? Later : NotYet);
            if (Notes.Has(id)) Notes.SetText(id, text);
            else Notes.Add(text, id, home: true);
        }
        catch { }
    }

    /**
     * Transcribes chat [id]'s voice messages one by one, saving each as it comes back and refreshing the note now and
     * then. At Groq's limit it pauses until the time Groq gives and carries on by itself; without internet it tries
     * again each minute. A refused key stops it with the reason. Runs until done, stopped or the note is deleted.
     */
    public static async Task RunVoice(Settings s, long id)
    {
        lock (Running) if (!Running.Add(id)) return;
        Changed?.Invoke();
        try
        {
            if (Get(id) is not { ChatFile: { } file } info) return;
            var path = Path.Combine(Folder(id), file);
            var chat = WhatsAppChat.Read(path, info.Name);
            var flushed = DateTime.UtcNow;
            var sinceFlush = 0;
            // Voice messages the service just turned down one after another. Three in a row means the trouble is the
            // service (a retired model, say), not the recordings, so it stops instead of skipping the whole chat.
            var turnedDown = new List<string>();
            foreach (var f in VoiceFiles(chat))
            {
                while (true)
                {
                    info = Get(id);
                    if (info is not { VoiceState: "run" } || !Notes.Has(id)) return;
                    if (info.Voice.ContainsKey(f)) break;
                    // Read each time, so a change on the Imports page takes effect at the next voice message.
                    var via = (string?)info.O["voiceVia"];
                    var local = Order(s, via) is ["LOCAL"];
                    if (local && !ModelManager.IsReady)
                    {
                        // On this computer without the model here: fetch it first, showing how far along it is.
                        Update(id, o => { o["waitWhy"] = "model"; o["modelPct"] = 0; });
                        Changed?.Invoke();
                        var last = -1;
                        var err = await ModelManager.Download(new Progress<int>(pct =>
                        {
                            if (pct / 5 == last) return;
                            last = pct / 5;
                            Update(id, o => o["modelPct"] = pct);
                            Changed?.Invoke();
                        }));
                        Update(id, o => { o.Remove("waitWhy"); o.Remove("modelPct"); });
                        if (err != null) throw new IOException("Couldn't download the on-device model: " + err);
                    }
                    if (info.ResumeAt is { } at && at > DateTimeOffset.Now)
                    {
                        if (sinceFlush > 0) { FlushChat(id); sinceFlush = 0; flushed = DateTime.UtcNow; }
                        await Task.Delay(TimeSpan.FromSeconds(Math.Min(30, Math.Max(1, (at - DateTimeOffset.Now).TotalSeconds))));
                        continue;
                    }
                    var tmp = Path.Combine(Folder(id), "voice" + Path.GetExtension(f).ToLowerInvariant() switch { ".opus" or ".oga" => ".ogg", ".aac" => ".m4a", var e => e });
                    string? said = null;
                    try
                    {
                        if (!WhatsAppChat.Extract(path, f, tmp)) said = WhatsAppChat.Missing; // exported without media
                        else if (local)
                        {
                            try { said = string.Concat((await LocalSegments(tmp)).Select(g => g.Text)).Trim(); }
                            catch (InvalidOperationException e)
                            {
                                Update(id, o => { o["voiceState"] = "failed"; o["error"] = e.Message; });
                                return;
                            }
                            catch { said = WhatsAppChat.Unreadable; } // this one recording can't be decoded; go on
                        }
                        else
                        {
                            var (segments, timed, _) = await CloudTranscribe(s, tmp, via, id);
                            said = NoteMedia.Text(NoteMedia.Align(segments, timed)).Trim();
                            Update(id, o => { o.Remove("resumeAt"); o.Remove("waitWhy"); });
                        }
                    }
                    catch (HttpFail e) when (e.Code == 429)
                    {
                        var wait = Math.Clamp(e.RetryAfter ?? 60, 20, 6 * 3600);
                        Update(id, o => { o["resumeAt"] = DateTimeOffset.Now.AddSeconds(wait).ToUnixTimeMilliseconds(); o["waitWhy"] = "limit"; });
                    }
                    catch (HttpFail e) when (e.Code is 401 or 402 or 403)
                    {
                        Update(id, o => { o["voiceState"] = "failed"; o["error"] = "The transcription service refused your key: " + e.Message; });
                        return;
                    }
                    catch (HttpFail e) when (e.Code is >= 400 and < 500)
                    {
                        turnedDown.Add(f);
                        if (turnedDown.Count >= TurnedDownStop || ModelGone(e))
                        {
                            Update(id, o =>
                            {
                                if (o["voice"] is JsonObject v) foreach (var t in turnedDown) v.Remove(t);
                                o["voiceState"] = "failed";
                                o["error"] = $"The service turned down {(turnedDown.Count > 1 ? $"{turnedDown.Count} voice messages in a row" : "a voice message")} ({e.Message}). Stopped so it doesn't skip the rest of the chat.";
                            });
                            return;
                        }
                        said = WhatsAppChat.Unreadable; // this one recording can't be read; go on to the next
                    }
                    catch (Exception e) when (e.Message.StartsWith("Add a "))
                    {
                        Update(id, o => { o["voiceState"] = "failed"; o["error"] = e.Message; });
                        return;
                    }
                    catch
                    {
                        // No internet, or the service is down: try again in a minute.
                        Update(id, o => { o["resumeAt"] = DateTimeOffset.Now.AddSeconds(60).ToUnixTimeMilliseconds(); o["waitWhy"] = "offline"; });
                    }
                    finally { try { File.Delete(tmp); } catch { } }
                    Changed?.Invoke();
                    if (said == null) continue;
                    if (said != WhatsAppChat.Unreadable && said != WhatsAppChat.Missing) turnedDown.Clear();
                    Update(id, o =>
                    {
                        if (o["voice"] is not JsonObject v) o["voice"] = v = new JsonObject();
                        v[f] = said;
                    });
                    sinceFlush++;
                    break;
                }
                // The note is rewritten every couple of minutes, not after every message: a big chat is a big note to sync.
                if (sinceFlush > 0 && DateTime.UtcNow - flushed > TimeSpan.FromMinutes(2)) { FlushChat(id); sinceFlush = 0; flushed = DateTime.UtcNow; }
            }
            Update(id, o => { o["voiceState"] = "done"; o.Remove("resumeAt"); o.Remove("waitWhy"); o.Remove("error"); });
            FlushChat(id);
        }
        catch (Exception e)
        {
            Update(id, o => { o["voiceState"] = "failed"; o["error"] = e.Message; });
            FlushChat(id);
        }
        finally
        {
            lock (Running) Running.Remove(id);
            Changed?.Invoke();
        }
    }

    /**
     * What a big chat's voice messages would take, for the card that asks before starting: how much audio, roughly how
     * long on a free Groq key, and what a paid key would cost (see [GroqPerHour], [OpenAiPerMinute]).
     */
    public static string Advice(Settings s, Info i)
    {
        var sb = new StringBuilder($"{i.VoiceCount:N0} voice messages, about {Hours(i.VoiceSeconds)} of audio. ");
        var (groq, openai) = CloudKeys(s);
        var groqCost = Money(i.VoiceBilled / 3600 * GroqPerHour(GroqModel(s)));
        var openaiCost = Money(i.VoiceSeconds / 60 * OpenAiPerMinute());
        var days = GroqDays(i.VoiceBilled, i.VoiceCount);
        if (!groq && !openai)
        {
            var kept = DictationService(s) is { } d && Catalog.SttById(d).Service is { } svc && s.Key(svc).Length > 0 ? d : null;
            if (kept != null) sb.Append($"Your {Catalog.SttById(kept).Label} key is kept for dictation (pick it under Voice notes and WhatsApp chats in Settings › Speech & AI to use it here). ");
            if (kept != "OPENAI") sb.Append($"An OpenAI API key does them in minutes for about {openaiCost}. ");
        }
        else if (openai && (!groq || First(s) == "OPENAI"))
            sb.Append($"With your OpenAI key that's done in minutes and costs about {openaiCost}. ");
        else
        {
            sb.Append($"A free Groq key only allows so much audio an hour and a day, so with it Tokalot works through them a bit at a time, for about {days} day{(days == 1 ? "" : "s")} (longer if your account's caps are lower). ");
            sb.Append(openai
                ? $"When Groq says stop, your OpenAI key takes over, so it's done in minutes for at most about {openaiCost}. "
                : $"To have it all in minutes: Groq's paid Developer plan (about {groqCost} for this chat), or an OpenAI API key (about {openaiCost}). A ChatGPT subscription doesn't include the API: it's set up and billed separately at platform.openai.com. ");
        }
        sb.Append("On this computer: free and private with no limits, but slower");
        sb.Append(ModelManager.IsReady ? "." : $" (it downloads the {ModelManager.Of(s.LocalModel).Label} on-device model first).");
        return sb.ToString();
    }

    /**
     * Prices checked 1 January 2027. Groq bills at least 10 s per recording: whisper-large-v3-turbo $0.04 an hour,
     * whisper-large-v3 $0.111. OpenAI: whisper-1 $0.006 a minute until it shuts down on 26 February 2027, then
     * gpt-transcribe at $0.0045. Same as Android's NoteImport.groqPerHour / openAiPerMinute.
     */
    public static double GroqPerHour(string model) => model.Contains("turbo") ? 0.04 : 0.111;
    public static double OpenAiPerMinute() => Gone.ContainsKey("OPENAI/" + OpenAiTimed) ? 0.0045 : 0.006;

    /** Days a free Groq key takes, from its published free caps (28,800 s of audio and 2,000 recordings a day). */
    public static int GroqDays(double billedSeconds, int count) => Math.Max(1, (int)Math.Ceiling(Math.Max(billedSeconds / 28_800, count / 2000.0)));

    private static string GroqModel(Settings s)
    {
        var groq = Catalog.Stt.First(o => o.Id == "GROQ");
        return s.SttModel(groq).StartsWith("whisper") ? s.SttModel(groq) : groq.Model;
    }

    public static string Hours(double seconds) =>
        seconds >= 5400 ? $"{seconds / 3600:0.#} hours" : seconds >= 3600 ? "an hour" : $"{Math.Max(1, Math.Round(seconds / 60))} minutes";

    public static string Money(double dollars) => dollars < 0.01 ? "$0.01" : dollars < 10 ? $"${dollars:0.00}" : $"${dollars:N0}";

    /** The line under a chat that's transcribing: how far it got, and why it's paused if it is. */
    public static string VoiceStatus(Info i)
    {
        var done = i.Voice.Values.Count(v => v != WhatsAppChat.Missing);
        var line = $"{done:N0} of {i.VoiceCount:N0} voice messages transcribed";
        if (i.VoiceState == "paused") line += " · paused";
        if (i.WaitWhy == "model") return $"{line} · downloading the on-device model, {(int?)i.O["modelPct"] ?? 0}%";
        if (SpentText(i) is { } spent) line += " · " + spent;
        if (KeyTrouble is { } trouble) line += " · " + trouble;
        if (i.ResumeAt is { } at && at > DateTimeOffset.Now)
            line += i.WaitWhy == "limit"
                ? $" · paused at Groq's limit, carries on at {at.ToLocalTime():h:mm tt}"
                : " · waiting for the internet";
        return line;
    }

    // ---------- the pop-up before a big import ----------

    /**
     * One way to do a big import, as a row in the pop-up: [Via] "local", "GROQ", "OPENAI", "keys" (open Settings) or
     * "off" (leave the voice out), its cost in dollars (null when free or unknown) and roughly how many minutes.
     */
    public sealed record Way(string Via, string Title, string Detail, double? Cost, double? Minutes);

    /** Every way to do import [i] that can be used now, with cost and time. Same rows as Android's NoteImport.ways. */
    public static List<Way> Ways(Settings s, Info i)
    {
        var secs = i.VoiceSeconds > 0 ? i.VoiceSeconds : i.Duration;
        var billed = i.VoiceBilled > 0 ? i.VoiceBilled : Math.Max(10, secs);
        var count = Math.Max(1, i.VoiceCount);
        var chat = i.ChatFile != null;
        var (groq, openai) = CloudKeys(s);
        var list = new List<Way>();
        if (ModelManager.Supported)
        {
            var localMin = secs * LocalRate(s) / 60000;
            var learned = s.LocalRates.ContainsKey(s.LocalModel);
            var model = ModelManager.IsReady ? "" : $", after a {ModelManager.Of(s.LocalModel).Label} download";
            list.Add(new Way("local", "On this computer", $"Free and private · {(learned ? "about" : "roughly")} {Duration(localMin)}{model}", null, localMin));
        }
        var cloudMin = (count * 1.5 + secs / 60) / 60;
        if (groq)
        {
            var days = GroqDays(billed, count);
            var cost = billed / 3600 * GroqPerHour(GroqModel(s));
            var free = days > 1 ? $"Free key: about {days} days, a bit at a time" : $"Free key: about {Duration(cloudMin)}";
            list.Add(new Way("GROQ", "Groq", $"{free} · paid plan {Money(cost)} · a time for every word", cost, cloudMin));
        }
        if (openai) list.Add(new Way("OPENAI", "OpenAI", $"About {Duration(cloudMin)}", secs / 60 * OpenAiPerMinute(), cloudMin));
        if (!groq && !openai && DictationService(s) is { } d && Catalog.SttById(d).Service is { } svc && s.Key(svc).Length > 0)
            list.Add(new Way("keys", Catalog.SttById(d).Label + " is kept for dictation", "Pick it for voice notes and WhatsApp chats in Settings › Speech & AI to use it here, or add another key", null, null));
        list.Add(chat ? new Way("off", "Leave the voice out", "Text only. Transcribe them later from Imports.", null, null)
            : new Way("off", "Not now", "It waits on the Imports page.", null, null));
        return list;
    }

    /** The row the pop-up starts on: the last pick if it's still there, else this computer (or the first row). */
    public static string StartWay(Settings s, List<Way> ways) =>
        ways.Any(w => w.Via == s.ImportLastPick) ? s.ImportLastPick : ways.Any(w => w.Via == "local") ? "local" : ways[0].Via;

    /** Whether picking [w] needs a second yes: a paid way estimated above the limit on the Imports page. */
    public static bool OverCap(Settings s, Way w) => s.ImportCap > 0 && (w.Cost ?? 0) > s.ImportCap;

    /** The person's pick in the pop-up for import [id]. Chats and single recordings alike. */
    public static void Choose(Settings s, long id, string via)
    {
        if (Get(id) is not { } i) return;
        if (via != "off") { s.ImportLastPick = via; s.Save(); }
        if (i.ChatFile != null) { ChooseVoice(s, id, via != "off", via == "off" ? null : via); return; }
        if (via == "off") return; // stays on the Imports page, waiting
        Update(id, o => o["voiceVia"] = via);
        _ = Transcribe(s, id);
    }

    public static string Duration(double minutes) =>
        minutes < 1.5 ? "a minute"
        : minutes < 90 ? $"{Math.Round(minutes)} minutes"
        : minutes < 36 * 60 ? $"{Math.Round(minutes / 60, 1)} hours"
        : $"{Math.Round(minutes / 60 / 24)} days";

    /** How long this computer's model takes per second of audio (ms), learned from past jobs; a guess until then. */
    public static double LocalRate(Settings s) => s.LocalRates.TryGetValue(s.LocalModel, out var r) ? r : 150;

    private static readonly object RateLock = new();
    private static void LearnLocalRate(Settings s, double msPerSecond)
    {
        lock (RateLock)
        {
            s.LocalRates[s.LocalModel] = s.LocalRates.TryGetValue(s.LocalModel, out var old) ? old * 0.6 + msPerSecond * 0.4 : msPerSecond;
            s.Save();
        }
    }

    // ---------- what's been spent ----------

    /** Adds what a cloud upload of [seconds] cost (an estimate from the prices above) to import [id] and the month. */
    private static void Spent(Settings s, long? id, string service, string model, double seconds)
    {
        var cost = service switch
        {
            "GROQ" => Math.Max(10, seconds) / 3600 * GroqPerHour(model),
            "OPENAI" => seconds / 60 * (model == OpenAiTimed ? 0.006 : 0.0045),
            _ => 0,
        };
        if (cost <= 0) return;
        if (id is { } nid) Update(nid, o =>
        {
            o["spent"] = ((double?)o["spent"] ?? 0) + cost;
            var on = ((string?)o["spentOn"] ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries).Append(service).Distinct();
            o["spentOn"] = string.Join(",", on);
        });
        lock (RateLock)
        {
            var month = DateTime.Now.ToString("yyyy-MM");
            if (!s.ImportSpend.TryGetValue(month, out var m)) s.ImportSpend[month] = m = new();
            m[service] = (m.TryGetValue(service, out var v) ? v : 0) + cost;
            s.Save();
        }
    }

    /** "about $1.68 used" for an import's status line, or null when nothing paid was used. */
    public static string? SpentText(Info i)
    {
        var spent = (double?)i.O["spent"] ?? 0;
        if (spent < 0.005) return null;
        return $"about {Money(spent)} used" + ((string?)i.O["spentOn"] == "GROQ" ? " (free on a free Groq key)" : "");
    }

    /** This month's estimated import spend by service, for the Imports page. */
    public static string? MonthSpend(Settings s)
    {
        if (!s.ImportSpend.TryGetValue(DateTime.Now.ToString("yyyy-MM"), out var m)) return null;
        var parts = new[] { ("OPENAI", "OpenAI"), ("GROQ", "Groq") }.Where(p => m.TryGetValue(p.Item1, out var v) && v >= 0.005)
            .Select(p => $"{p.Item2} about {Money(m[p.Item1])}").ToList();
        return parts.Count > 0 ? string.Join(" · ", parts) : null;
    }

    /** Text dropped or pasted in (a message copied from WhatsApp, say): a note on Home. Copied WhatsApp messages are tidied. */
    public static Note? AddText(string text)
    {
        text = WhatsAppChat.TidyPasted(text);
        return text.Length == 0 ? null : Notes.Add(text, 0, home: true);
    }

    /** Transcribes a waiting recording; on success it becomes a note. Also the Try again button. */
    public static async Task Transcribe(Settings s, long id)
    {
        lock (Running) if (!Running.Add(id)) return;
        Update(id, o => { o["status"] = "pending"; o.Remove("error"); });
        Changed?.Invoke();
        try
        {
            if (Get(id) is { ChatFile: not null })
            {
                // A chat read in by 1.35.0 that hadn't finished: make its note now and transcribe the rest the new way.
                Update(id, o => { o["status"] = "done"; o.Remove("error"); o["voiceState"] = "run"; if ((string?)o["title"] is not { Length: > 0 }) o["title"] = (string?)o["name"] ?? ""; });
                FlushChat(id);
                lock (Running) Running.Remove(id);
                await RunVoice(s, id);
                return;
            }
            var file = AudioFile(id) ?? throw new IOException("The recording is missing");
            var (segments, timed, duration) = await CloudTranscribe(s, file, (string?)Get(id)?.O["voiceVia"], id);
            var words = NoteMedia.Align(segments, timed);
            var text = NoteMedia.Text(words);
            if (text.Trim().Length == 0) throw new IOException("No speech in this recording");
            Update(id, o =>
            {
                o["status"] = "done";
                o.Remove("error");
                o.Remove("silence"); // found again from the new word times
                o["words"] = new JsonArray(words.Select(w => (JsonNode)new JsonArray(w.Text, w.Start, w.End)).ToArray());
                o["segments"] = new JsonArray(segments.Select(g => (JsonNode)new JsonArray(g.Start, g.End, g.Text.Trim())).ToArray());
                o["duration"] = duration > 0 ? duration : words.Count > 0 ? words[^1].End : 0;
            });
            Notes.Add(text, id, home: Get(id)?.Home ?? false);
            _ = MakeTitle(s, id, text).ContinueWith(t => { if (t.Result != null) Changed?.Invoke(); }, TaskScheduler.Default);
        }
        catch (Exception e)
        {
            Update(id, o => { o["status"] = "failed"; o["error"] = e.Message; });
        }
        finally
        {
            lock (Running) Running.Remove(id);
            Changed?.Invoke();
        }
    }

    /**
     * The service the person dictates with ("GROQ" or "OPENAI"), which imports leave alone unless it's picked for them:
     * a big chat would use up its allowance (or credit) and leave nothing for dictation. Null when dictation runs here.
     */
    public static string? DictationService(Settings s) => s.Stt is "GROQ" or "OPENAI" ? s.Stt : null;

    /** The import's own pick ([via] "GROQ", "OPENAI" or "local"), else the one picked for imports in Settings, else null (Automatic). */
    private static string? Picked(Settings s, string? via) => via switch
    {
        "local" => "LOCAL",
        "GROQ" or "OPENAI" => via,
        _ => s.ImportStt is { Length: > 0 } i ? i : null,
    };

    private static bool Usable(Settings s, string id, string? spare) =>
        id != spare && Catalog.SttById(id).Service is { } svc && s.Key(svc).Length > 0;

    /** Automatic's order: Groq first (about 7 times cheaper, and a time for every word), then OpenAI. Shelby's pick, January 2027. */
    public static readonly string[] AutoOrder = { "GROQ", "OPENAI" };

    /** The service an import starts with: its pick, else (Automatic) the first key that isn't the dictation service, Groq before OpenAI, else this computer. */
    private static string First(Settings s, string? via = null)
    {
        var picked = Picked(s, via);
        var spare = DictationService(s) is { } d && d != picked ? d : null;
        return picked ?? AutoOrder.FirstOrDefault(id => Usable(s, id, spare)) ?? "LOCAL";
    }

    /** Whether a Groq and an OpenAI key can be used for imports (the dictation service only when it's picked for them). */
    public static (bool Groq, bool OpenAi) CloudKeys(Settings s)
    {
        var spare = DictationService(s) is { } d && d != s.ImportStt ? d : null;
        return (Usable(s, "GROQ", spare), Usable(s, "OPENAI", spare));
    }

    /**
     * Where a recording is transcribed: [First], then the other keys as backup, then this computer. The service used
     * for dictation is never used unless it's the one picked (for imports, or for this one), so it stays free for
     * dictation. On-device uses only this computer, never the cloud.
     */
    public static List<string> Order(Settings s, string? via)
    {
        var picked = Picked(s, via);
        var spare = DictationService(s) is { } d && d != picked ? d : null;
        var first = First(s, via);
        if (first == "LOCAL") return ModelManager.Supported ? new() { "LOCAL" } : new();
        // Picked in the pop-up or on the Imports page: only that service, so nothing is spent on one that wasn't chosen.
        if (via is "GROQ" or "OPENAI")
        {
            var only = Usable(s, via, spare) ? new List<string> { via } : new List<string>();
            if (only.Count == 0 && ModelManager.Supported) only.Add("LOCAL");
            return only;
        }
        var cloud = new[] { first }.Concat(AutoOrder).Distinct().Where(id => Usable(s, id, spare)).ToList();
        if (cloud.Count == 0 && ModelManager.Supported) cloud.Add("LOCAL");
        return cloud;
    }

    /** Set when a key was refused or failed on the last recording, for the card under a chat ("Groq key refused, used OpenAI"). */
    public static volatile string? KeyTrouble;

    private static readonly LocalWhisper Local = new();

    /** Whisper's timed segments from the on-device model. Throws InvalidOperationException when the model can't run. */
    private static async Task<List<(double Start, double End, string Text)>> LocalSegments(string file)
    {
        var samples = await Task.Run(() => LocalAudio.Decode16k(file));
        if (samples.Length == 0) return new();
        var t0 = DateTime.UtcNow;
        var segs = await Local.TranscribeSegments(samples, "", !Settings.Current.AutoLanguage);
        // Learn this computer's speed for the pop-up's time estimate. Short messages are mostly start-up time.
        var secs = samples.Length / 16000.0;
        if (secs >= 20) LearnLocalRate(Settings.Current, (DateTime.UtcNow - t0).TotalMilliseconds / secs);
        return segs;
    }

    /**
     * The words of [file], with times: Whisper with a time for every word from Groq or OpenAI's whisper-1 (its newer
     * models don't give word times), in the order of [Order], or the on-device model's segments (no word times, so
     * each segment's time is shared out over its words). A refused key, an account out of credit, no internet or a
     * service that's down moves on to the next one, and last to the on-device model if it's downloaded.
     */
    private static async Task<(List<NoteMedia.Segment>, List<NoteMedia.Word>, double)> CloudTranscribe(Settings s, string file, string? via, long? id = null)
    {
        var choices = Order(s, via);
        if (choices is ["LOCAL"])
        {
            if (!ModelManager.IsReady && await ModelManager.Download(new Progress<int>()) is { } err)
                throw new IOException("Couldn't download the on-device model: " + err);
            return FromLocal(await LocalSegments(file));
        }
        var order = choices.Where(id => id != "LOCAL").Select(Catalog.SttById).ToList();
        if (order.Count == 0)
            throw new IOException(s.ImportStt is "OPENAI" ? "Add a key for OpenAI in Settings, or pick another service for voice notes and chats"
                : "Choose Groq for voice notes and chats and add its key in Settings to transcribe recordings");
        // Groq and OpenAI take at most 25 MB at a time: a longer recording goes up in pieces.
        if (new FileInfo(file).Length > CloudMaxBytes) return await InPieces(s, file, order, id);
        return await Cloud(s, file, null, order, await File.ReadAllBytesAsync(file), Path.GetFileName(file), GuessSeconds(file), id);
    }

    /** What Groq and OpenAI take in one upload is 25 MB; a little under, for the form around it. */
    public const long CloudMaxBytes = 24L << 20;

    /** Ten minutes of audio a piece: as 16 kHz mono FLAC that's about 10 MB. */
    public const int PieceSeconds = 600;

    /**
     * Transcribes a recording too big to upload at once: decoded, cut into [PieceSeconds] pieces at quiet moments,
     * each sent as FLAC, with its times moved along by where it starts.
     */
    private static async Task<(List<NoteMedia.Segment>, List<NoteMedia.Word>, double)> InPieces(Settings s, string file, List<SttOption> order, long? id)
    {
        float[] samples;
        try { samples = await Task.Run(() => LocalAudio.Decode16k(file)); }
        catch (Exception e) { throw new IOException("That recording is over 25 MB, more than Groq or OpenAI take at once, and Tokalot couldn't read it to split it up (" + e.Message + "). Transcribe it on this computer, or save it as a smaller file.", e); }
        var segments = new List<NoteMedia.Segment>();
        var words = new List<NoteMedia.Word>();
        foreach (var (from, to) in Pieces(samples, PieceSeconds * 16000))
        {
            var at = from / 16000.0;
            var piece = samples[from..to];
            var (s1, w1, _) = await Cloud(s, null, piece, order, Flac.Encode(piece), "piece.flac", (to - from) / 16000.0, id);
            segments.AddRange(s1.Select(g => new NoteMedia.Segment(g.Start + at, g.End + at, g.Text)));
            words.AddRange(w1.Select(w => new NoteMedia.Word(w.Text, w.Start + at, w.End + at)));
        }
        return (segments, words, samples.Length / 16000.0);
    }

    /** Where to cut [a] into pieces of about [window] samples: each at the quietest 0.1 s in its last 3 seconds. */
    public static List<(int From, int To)> Pieces(float[] a, int window)
    {
        var list = new List<(int, int)>();
        var start = 0;
        while (a.Length - start > window)
        {
            var end = start + window;
            int frame = 1600, best = end;
            var bestE = double.MaxValue;
            for (var i = Math.Max(start + 1, end - 48000); i + frame <= end; i += frame / 2)
            {
                double e = 0;
                for (var k = i; k < i + frame; k++) e += a[k] * a[k];
                if (e < bestE) { bestE = e; best = i + frame / 2; }
            }
            list.Add((start, best));
            start = best;
        }
        if (start < a.Length) list.Add((start, a.Length));
        return list;
    }

    /** Models a service has said are gone (retired or unknown), so they aren't tried again until the app restarts. */
    private static readonly System.Collections.Concurrent.ConcurrentDictionary<string, bool> Gone = new();

    /** OpenAI's model with a time for every word. Retired 26 February 2027; after that the dictation model is used. */
    public const string OpenAiTimed = "whisper-1";

    private static List<string> Models(Settings s, SttOption c) => (c.Id == "GROQ"
        ? new[] { GroqModel(s), c.Model, "whisper-large-v3" }
        : new[] { OpenAiTimed, s.SttModel(c) is { Length: > 0 } m ? m : c.Model, c.Model }).Distinct().Where(m => !Gone.ContainsKey(c.Id + "/" + m)).ToList();

    /**
     * Whether a reply means the model itself is retired or unknown, not that the recording was bad. Services word it
     * several ways ("model_not_found", "does not exist", "has been deprecated", "decommissioned").
     */
    public static bool ModelGone(HttpFail e)
    {
        if (e.Code is not (400 or 404)) return false;
        var m = e.Message.ToLowerInvariant();
        return m.Contains("model") && new[] { "not found", "not_found", "does not exist", "deprecat", "decommission", "retired", "no longer", "not supported", "unknown", "invalid model" }.Any(m.Contains);
    }

    /** One upload's worth, through the keys in [order] and then the on-device model. A piece has no [file], only its [samples]. */
    private static async Task<(List<NoteMedia.Segment>, List<NoteMedia.Word>, double)> Cloud(Settings s, string? file, float[]? samples, List<SttOption> order, byte[] bytes, string name, double length, long? id = null)
    {
        Exception? last = null;
        HttpFail? limit = null;
        var refused = new List<string>();
        foreach (var c in order)
        {
            // A retired model moves on to the service's next one, so an OpenAI import keeps working after whisper-1 goes.
            foreach (var model in Models(s, c))
            {
                try
                {
                    var got = Parse(await Send(c.BaseUrl, s.Key(c.Service!), model, bytes, name, !s.AutoLanguage), length);
                    Spent(s, id, c.Id, model, got.Item3 > 0 ? got.Item3 : length);
                    KeyTrouble = refused.Count == 0 ? null : $"{string.Join(" and ", refused)} key refused, used {c.Label}";
                    return got;
                }
                catch (HttpFail e) when (e.Code == 429) { if (limit == null) limit = e; else last = e; break; }
                catch (HttpFail e) when (ModelGone(e)) { last = e; Gone[c.Id + "/" + model] = true; }
                catch (Exception e)
                {
                    last = e;
                    if (e is HttpFail { Code: 401 or 402 or 403 }) refused.Add(c.Label);
                    break;
                }
            }
        }
        // Groq's limit counts for more than why the other service failed: waiting it out will work. The card still
        // says why the backup didn't take over (an OpenAI key with no credit, say), so it isn't a silent wait.
        if (limit != null)
        {
            if (refused.Count > 0) KeyTrouble = $"{string.Join(" and ", refused)} key refused";
            else if (last != null) KeyTrouble = "backup failed: " + (last.Message.Length > 80 ? last.Message[..80] : last.Message);
            throw limit;
        }
        // Every key failed: the on-device model. When the keys were refused or out of credit, waiting won't help, so the
        // model is downloaded if it isn't here yet rather than leaving the recording stuck; otherwise only if downloaded.
        if (ModelManager.IsReady || refused.Count == order.Count)
        {
            List<(double, double, string)> segs;
            try
            {
                if (!ModelManager.IsReady && await ModelManager.Download(new Progress<int>()) is { } err)
                    throw new IOException("Couldn't download the on-device model: " + err);
                segs = file != null ? await LocalSegments(file) : await Local.TranscribeSegments(samples!, "", !s.AutoLanguage);
            }
            catch (Exception e) { throw last ?? e; }
            KeyTrouble = refused.Count > 0 ? $"{string.Join(" and ", refused)} key refused, used the on-device model" : null;
            return FromLocal(segs);
        }
        if (refused.Count == order.Count) KeyTrouble = $"{string.Join(" and ", refused)} key refused";
        throw last ?? new IOException("Couldn't transcribe it");
    }

    /**
     * Whether a 429 means the account is out of credit rather than busy for a moment. OpenAI has worded it several
     * ways ("insufficient_quota", "exceeded your current quota", "You have no credits remaining"), so any mention of
     * credit, quota or billing counts. Same as Android's NoteImport.outOfCredit.
     */
    public static bool OutOfCredit(string msg)
    {
        var m = msg.ToLowerInvariant();
        return m.Contains("quota") || m.Contains("credit") || m.Contains("billing");
    }

    /** A stored error in plain words for a card: an out-of-credit reply says so, not the raw HTTP text. */
    public static string PlainError(string error) =>
        error.Length == 0 ? "unknown error"
        : (error.StartsWith("Out of credit") || error.Contains("HTTP 429") || error.Contains("HTTP 402")) && OutOfCredit(error)
            ? "the OpenAI key is out of credit. Add credit at platform.openai.com, or transcribe it on this computer."
        : error.Contains("HTTP 401") || error.Contains("HTTP 403") ? "the key was refused. Check it in Settings, or transcribe it on this computer."
        : error;

    private static (List<NoteMedia.Segment>, List<NoteMedia.Word>, double) FromLocal(List<(double Start, double End, string Text)> segs)
    {
        var list = segs.Where(g => g.Text.Trim().Length > 0).Select(g => new NoteMedia.Segment(g.Start, g.End, g.Text)).ToList();
        return (list, new List<NoteMedia.Word>(), list.Count > 0 ? list[^1].End : 0);
    }

    /** A transcription service said no: its HTTP code, and how long it asked to wait (429) if it said. */
    public sealed class HttpFail : IOException
    {
        public int Code { get; }
        public double? RetryAfter { get; }
        public HttpFail(int code, string message, double? retryAfter) : base(message) { Code = code; RetryAfter = retryAfter; }
    }

    private static async Task<JsonNode> Send(string baseUrl, string key, string model, byte[] audio, string name, bool english)
    {
        using var form = new MultipartFormDataContent();
        form.Add(new StringContent(model), "model");
        if (model.StartsWith("whisper"))
        {
            if (english) form.Add(new StringContent("en"), "language");
            form.Add(new StringContent("verbose_json"), "response_format");
            form.Add(new StringContent("word"), "timestamp_granularities[]");
            form.Add(new StringContent("segment"), "timestamp_granularities[]");
        }
        // gpt-transcribe and the like: text only, no word times (the player shares the time out over the words), and
        // the language left to the model, since they take it as a list rather than one code.
        else form.Add(new StringContent("json"), "response_format");
        var content = new ByteArrayContent(audio);
        content.Headers.ContentType = new MediaTypeHeaderValue(Mime(Path.GetExtension(name).TrimStart('.')));
        form.Add(content, "file", name);
        using var req = new HttpRequestMessage(HttpMethod.Post, baseUrl + "/audio/transcriptions") { Content = form };
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", key);
        using var cts = new CancellationTokenSource(TimeSpan.FromMinutes(3));
        using var res = await Net.Http.SendAsync(req, cts.Token);
        var body = await res.Content.ReadAsStringAsync(cts.Token);
        if (!res.IsSuccessStatusCode)
        {
            double? wait = res.Headers.RetryAfter?.Delta?.TotalSeconds
                ?? (res.Headers.RetryAfter?.Date is { } d ? (d - DateTimeOffset.UtcNow).TotalSeconds : null);
            var code = (int)res.StatusCode;
            // OpenAI says 429 for an account out of credit too; waiting won't fix that, so it's treated like a refused key.
            if (code == 429 && OutOfCredit(body)) code = 402;
            throw new HttpFail(code, $"HTTP {(int)res.StatusCode}: {Net.ErrorMessage(body)}", wait);
        }
        return JsonNode.Parse(body) ?? throw new IOException("Empty response");
    }

    /**
     * The segments, timed words and length of a verbose_json reply. With no segments (a plain json reply), the whole
     * text is one, lasting the reply's duration or, when it gives none, [length].
     */
    public static (List<NoteMedia.Segment>, List<NoteMedia.Word>, double) Parse(JsonNode reply, double length = 0)
    {
        var duration = (double?)reply["duration"] is double d && d > 0 ? d : length;
        var segments = (reply["segments"] as JsonArray)?.Select(x => new NoteMedia.Segment(
            (double?)x?["start"] ?? 0, (double?)x?["end"] ?? 0, (string?)x?["text"] ?? "")).ToList() ?? new();
        if (segments.Count == 0) segments.Add(new NoteMedia.Segment(0, duration, (string?)reply["text"] ?? ""));
        var words = (reply["words"] as JsonArray)?.Select(x => new NoteMedia.Word(
            ((string?)x?["word"] ?? "").Trim(), (double?)x?["start"] ?? 0, (double?)x?["end"] ?? 0)).ToList() ?? new();
        return (segments.Where(g => g.Text.Trim().Length > 0).ToList(), words, duration);
    }

    /** Asks the cleanup AI for a summary or index: the provider picked for cleanup first, then one other with a key. */
    public static async Task<string> Ask(Settings s, string system, string user, int maxTokens)
    {
        var order = new[] { s.CleanupOption }.Concat(Catalog.Cleanup.Where(o => o.Id != s.Cleanup))
            .Where(o => o.Id != "OFF" && s.Key(o.Service).Length > 0).Take(2).ToList();
        if (order.Count == 0) throw new IOException("Add a Groq key in Settings to summarize notes");
        Exception? last = null;
        foreach (var c in order)
        {
            try
            {
                var text = (await Chat(s, c, system, user, maxTokens)).Trim();
                if (text.Length > 0) return text;
                last = new IOException("The AI sent back nothing");
            }
            catch (Exception e) { last = e; }
        }
        throw last ?? new IOException("Couldn't reach the AI");
    }

    private static async Task<string> Chat(Settings s, CleanupOption c, string system, string user, int maxTokens)
    {
        var key = s.Key(c.Service);
        var model = s.CleanupModel(c);
        if (c.Id == "CLAUDE")
        {
            var body = new JsonObject
            {
                ["model"] = model, ["max_tokens"] = maxTokens, ["system"] = system,
                ["messages"] = new JsonArray(new JsonObject { ["role"] = "user", ["content"] = user }),
            };
            var res = await Net.PostJson(c.BaseUrl + "/messages",
                new Dictionary<string, string> { ["x-api-key"] = key, ["anthropic-version"] = "2023-06-01" }, body, 60_000);
            var sb = new StringBuilder();
            foreach (var part in res["content"]!.AsArray())
                if (part?["type"]?.ToString() == "text") sb.Append(part["text"]?.ToString());
            return sb.ToString();
        }
        var chat = new JsonObject
        {
            ["model"] = model,
            ["messages"] = new JsonArray(
                new JsonObject { ["role"] = "system", ["content"] = system },
                new JsonObject { ["role"] = "user", ["content"] = user }),
        };
        // Gemini's OpenAI-style endpoint only knows the older max_tokens. GPT-OSS thinks first, and that counts against the cap.
        var cap = c.Id == "GEMINI" ? "max_tokens" : "max_completion_tokens";
        if (AutoModels.ReasoningEffort(model) is { } effort) { chat["reasoning_effort"] = effort; chat[cap] = maxTokens + 2000; }
        else chat[cap] = maxTokens;
        var r = await AutoModels.PostChat(c.BaseUrl + "/chat/completions", new Dictionary<string, string> { ["Authorization"] = "Bearer " + key }, chat, 60_000);
        return r["choices"]?[0]?["message"]?["content"]?.ToString() ?? "";
    }

    /** Asks for and saves a summary at [level]. */
    public static async Task<string> Summarize(Settings s, long id, string text, int level, bool voice)
    {
        var summary = await Ask(s, NoteMedia.SummarySystem(level, voice), NoteMedia.SummaryUser(text), NoteMedia.SummaryMaxTokens(level));
        Update(id, o =>
        {
            if (o["summaries"] is not JsonObject sums) o["summaries"] = sums = new JsonObject();
            sums[level.ToString()] = summary;
        });
        return summary;
    }

    /** Makes and saves a title for a note that has none (and wasn't cleared by hand). Null if not made; never throws. */
    public static async Task<string?> MakeTitle(Settings s, long id, string text)
    {
        try
        {
            if (Get(id) is { } i && (i.Title != null || i.TitleOff) || text.Trim().Length < 40) return null;
            if (NoteMedia.CleanTitle(await Ask(s, NoteMedia.TitleSystem(), NoteMedia.TitleUser(text), 30)) is not { } title) return null;
            Update(id, o => { if ((string?)o["title"] is not { Length: > 0 } && (bool?)o["titleOff"] != true) o["title"] = title; });
            Sync.Queue();
            return Get(id)?.Title;
        }
        catch { return null; }
    }

    /** The title as sync carries it: null for none, "" for one cleared on purpose. */
    public static string? SyncTitle(long id) => Get(id) is { } i ? i.TitleOff ? "" : i.Title : null;

    /** Rename: a new title, or none (empty), which also stops the AI making one for this note. */
    public static void SetTitle(long id, string? title)
    {
        title = title?.Trim() ?? "";
        Update(id, o =>
        {
            if (title.Length == 0) { o.Remove("title"); o["titleOff"] = true; }
            else { o["title"] = title; o.Remove("titleOff"); }
        });
        Sync.Queue();
    }

    /** Asks for and saves the index of a recording. */
    public static async Task<List<NoteMedia.Point>> MakeIndex(Settings s, long id, List<NoteMedia.Segment> segments)
    {
        var points = NoteMedia.ParseIndex(await Ask(s, NoteMedia.IndexSystem, NoteMedia.IndexUser(segments), 2400), segments);
        Update(id, o => o["index"] = new JsonArray(points.Select(p => (JsonNode)new JsonArray(p.Time, p.Topic, p.Text)).ToArray()));
        return points;
    }
}
