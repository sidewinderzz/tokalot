using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;

namespace Tokalot.Desktop.Core;

/**
 * Reads a WhatsApp chat: the phone's Export chat (a .zip holding the chat's .txt and its media, or the .txt alone), or
 * messages copied from WhatsApp on a computer ("[3:45 PM, 12/19/2026] Sam: hi"). The same rules as the Android app's
 * WhatsAppChat.kt: change both together.
 */
public static class WhatsAppChat
{
    /** One message. [Attachment]: the media file it carries, as the zip names it. [Sender] null for WhatsApp's own lines. */
    public sealed record Message(DateTime? Time, string? Sender, string Text, string? Attachment);

    public sealed record Chat(string Name, List<Message> Messages);

    private const string Space = @"[ \u00A0\u202F]";
    private const string Date = @"\d{1,4}[./-]\d{1,2}[./-]\d{1,4}";
    private const string Clock = @"\d{1,2}[:.]\d{2}(?:[:.]\d{2})?(?:" + Space + @"?(?:[AaPp]\.?" + Space + @"?[Mm]\.?))?";
    private static readonly string Marks = "[\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF]";

    // Android export: "12/19/26, 3:45 PM - Sam: hi". iPhone export: "[12/19/26, 3:45:12 PM] Sam: hi".
    private static readonly Regex DateFirst = new(@"^\[?(?<d>" + Date + @"),?" + Space + @"+(?<t>" + Clock + @")\]?(?:" + Space + @"[-–]" + Space + @"|" + Space + @")(?<rest>.*)$");
    // Copied on a computer: "[3:45 PM, 12/19/2026] Sam: hi".
    private static readonly Regex TimeFirst = new(@"^\[(?<t>" + Clock + @"),?" + Space + @"+(?<d>" + Date + @")\]" + Space + @"(?<rest>.*)$");
    // "<attached: 00000012-AUDIO-2026-12-19-15-45-12.opus>" (iPhone) and "PTT-20261219-WA0001.opus (file attached)" (Android).
    private static readonly Regex Attached = new(@"<[^<>:]+:" + Space + @"?(?<f>[^<>]+\.\w{2,5})>|^(?<f>\S+\.\w{2,5})" + Space + @"\([^()]+\)$");

    /** Kept in place of a transcript: the recording couldn't be transcribed, or the export doesn't have it. */
    public const string Unreadable = "\u0001", Missing = "\u0002";

    /** Audio a voice message (or a sent recording) comes in. */
    public static readonly string[] AudioExtensions = { ".opus", ".ogg", ".oga", ".m4a", ".aac", ".mp3", ".wav", ".amr" };

    public static bool IsAudio(string? file) => file != null && AudioExtensions.Contains(Path.GetExtension(file).ToLowerInvariant());

    /** True if [path] looks like an exported chat Tokalot can read: a .txt, or a .zip with a .txt in it. */
    public static bool IsChatFile(string path)
    {
        var ext = Path.GetExtension(path).ToLowerInvariant();
        if (ext == ".txt") return true;
        if (ext != ".zip") return false;
        try { using var z = ZipFile.OpenRead(path); return ChatEntry(z) != null; }
        catch { return false; }
    }

    /** The chat's name from the export's file name: "WhatsApp Chat with Sam.zip" and "WhatsApp Chat - Sam.zip" give "Sam". */
    public static string NameFromFile(string path)
    {
        var name = Path.GetFileNameWithoutExtension(path).Trim();
        var m = Regex.Match(name, @"^WhatsApp\s+Chat\s*(?:with|-|–)\s*(?<n>.+)$", RegexOptions.IgnoreCase);
        name = m.Success ? m.Groups["n"].Value.Trim() : name;
        // Saving the same export twice makes "Sam (1)".
        name = Regex.Replace(name, @"\s*\(\d+\)$", "");
        return name.Length == 0 || name.Equals("_chat", StringComparison.OrdinalIgnoreCase) ? "" : name;
    }

    private static ZipArchiveEntry? ChatEntry(ZipArchive z)
    {
        var txts = z.Entries.Where(e => e.FullName.EndsWith(".txt", StringComparison.OrdinalIgnoreCase) && !e.FullName.Contains("__MACOSX")).ToList();
        return txts.FirstOrDefault(e => e.Name.Equals("_chat.txt", StringComparison.OrdinalIgnoreCase))
            ?? txts.FirstOrDefault(e => e.Name.Contains("WhatsApp", StringComparison.OrdinalIgnoreCase))
            ?? txts.OrderByDescending(e => e.Length).FirstOrDefault();
    }

    /** Reads an exported chat from a .zip or .txt. [display]: the file name it was given, for the chat's name. */
    public static Chat Read(string path, string? display = null)
    {
        string text;
        string inner = "";
        if (Path.GetExtension(path).Equals(".zip", StringComparison.OrdinalIgnoreCase))
        {
            using var z = ZipFile.OpenRead(path);
            var entry = ChatEntry(z) ?? throw new IOException("There's no chat in that .zip");
            using var r = new StreamReader(entry.Open(), Encoding.UTF8);
            text = r.ReadToEnd();
            inner = entry.Name;
        }
        else text = File.ReadAllText(path, Encoding.UTF8);
        var name = NameFromFile(display ?? path);
        if (name.Length == 0 && inner.Length > 0) name = NameFromFile(inner);
        return new Chat(name, Parse(text));
    }

    /** The messages in a chat's text. Lines that don't start a message belong to the one before. Empty if it isn't a chat. */
    public static List<Message> Parse(string text)
    {
        var raw = new List<(string Date, string Clock, string Body)>();
        foreach (var line0 in text.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n'))
        {
            var line = Regex.Replace(line0, "^" + Marks + "+", "");
            var m = DateFirst.Match(line);
            if (!m.Success) m = TimeFirst.Match(line);
            if (m.Success) raw.Add((m.Groups["d"].Value, m.Groups["t"].Value, m.Groups["rest"].Value));
            else if (raw.Count > 0) raw[^1] = (raw[^1].Date, raw[^1].Clock, raw[^1].Body + "\n" + line0);
        }
        var order = DateOrder(raw.Select(r => r.Date));
        var list = new List<Message>();
        foreach (var (d, t, rest) in raw)
        {
            string? sender = null;
            var body = rest;
            var colon = rest.IndexOf(": ", StringComparison.Ordinal);
            if (colon > 0 && colon <= 80 && !rest[..colon].Contains('\n')) { sender = Clean(rest[..colon]); body = rest[(colon + 2)..]; }
            body = Clean(body);
            string? file = null;
            var a = Attached.Match(body.Split('\n')[0].Trim());
            if (a.Success)
            {
                file = a.Groups["f"].Value.Trim();
                // A caption follows the file on the next lines.
                body = string.Join("\n", body.Split('\n').Skip(1)).Trim();
            }
            list.Add(new Message(When(d, t, order), sender, body, file));
        }
        return list;
    }

    private static string Clean(string s) => Regex.Replace(s, Marks, "").Trim();

    /** 0: month first (12/19/26), 1: day first (19/12/26), 2: year first (2026-12-19). Worked out from all the dates. */
    private static int DateOrder(IEnumerable<string> dates)
    {
        bool dayFirst = false, monthFirst = false;
        foreach (var d in dates)
        {
            var p = Regex.Split(d, "[./-]");
            if (p[0].Length == 4) return 2;
            if (int.Parse(p[0], CultureInfo.InvariantCulture) > 12) dayFirst = true;
            if (int.Parse(p[1], CultureInfo.InvariantCulture) > 12) monthFirst = true;
        }
        if (dayFirst != monthFirst) return dayFirst ? 1 : 0;
        // Can't tell: go by how this computer writes dates.
        return CultureInfo.CurrentCulture.DateTimeFormat.ShortDatePattern.TrimStart().StartsWith("d", StringComparison.OrdinalIgnoreCase) ? 1 : 0;
    }

    private static DateTime? When(string date, string clock, int order)
    {
        try
        {
            var p = Regex.Split(date, "[./-]").Select(x => int.Parse(x, CultureInfo.InvariantCulture)).ToArray();
            int y, mo, d;
            if (order == 2) (y, mo, d) = (p[0], p[1], p[2]);
            else if (order == 1) (d, mo, y) = (p[0], p[1], p[2]);
            else (mo, d, y) = (p[0], p[1], p[2]);
            if (y < 100) y += 2000;
            var c = Regex.Match(clock, @"(\d{1,2})[:.](\d{2})(?:[:.](\d{2}))?");
            var h = int.Parse(c.Groups[1].Value, CultureInfo.InvariantCulture);
            var min = int.Parse(c.Groups[2].Value, CultureInfo.InvariantCulture);
            var sec = c.Groups[3].Success ? int.Parse(c.Groups[3].Value, CultureInfo.InvariantCulture) : 0;
            var letters = Regex.Replace(clock, "[^AaPp]", "").ToLowerInvariant();
            if (letters == "p" && h < 12) h += 12;
            if (letters == "a" && h == 12) h = 0;
            return new DateTime(y, mo, d, h, min, sec);
        }
        catch { return null; }
    }

    /**
     * How long each of [files] in the export (a .zip) plays, in seconds; files that aren't there are left out. An Ogg
     * file (WhatsApp's voice messages) says so at its end; anything else is guessed from its size.
     */
    public static Dictionary<string, double> Durations(string zipPath, IEnumerable<string> files)
    {
        var d = new Dictionary<string, double>();
        if (!Path.GetExtension(zipPath).Equals(".zip", StringComparison.OrdinalIgnoreCase)) return d;
        try
        {
            using var z = ZipFile.OpenRead(zipPath);
            var byName = new Dictionary<string, ZipArchiveEntry>(StringComparer.OrdinalIgnoreCase);
            foreach (var e in z.Entries) byName.TryAdd(e.Name, e);
            foreach (var f in files)
            {
                if (!byName.TryGetValue(f, out var e)) continue;
                double secs = e.Length * 8 / 24000.0;
                try
                {
                    using var ms = new MemoryStream();
                    using (var st = e.Open()) st.CopyTo(ms);
                    var b = ms.GetBuffer();
                    var n = (int)ms.Length;
                    for (var k = n - 27; k >= 0 && k >= n - 70000; k--)
                    {
                        if (b[k] != 'O' || b[k + 1] != 'g' || b[k + 2] != 'g' || b[k + 3] != 'S') continue;
                        var granule = BitConverter.ToInt64(b, k + 6);
                        if (granule > 0) secs = granule / 48000.0; // Opus always counts at 48 kHz
                        break;
                    }
                }
                catch { }
                d[f] = secs;
            }
        }
        catch { }
        return d;
    }

    /** Copies media file [name] out of the export (a .zip) to [to]. False if it isn't there. */
    public static bool Extract(string zipPath, string name, string to)
    {
        if (!Path.GetExtension(zipPath).Equals(".zip", StringComparison.OrdinalIgnoreCase)) return false;
        using var z = ZipFile.OpenRead(zipPath);
        var e = z.Entries.FirstOrDefault(x => x.Name.Equals(name, StringComparison.OrdinalIgnoreCase));
        if (e == null) return false;
        e.ExtractToFile(to, true);
        return true;
    }

    /**
     * The chat as a note's text: a line for each day, then "Sam, 3:45 PM: hi" for each message. A voice message reads
     * "Sam, 3:45 PM (voice): what was said", from [voice] (file name to what was said; "" for no speech, missing for
     * not transcribed). WhatsApp's own lines (the encryption notice and such) are left out.
     */
    public static string Format(List<Message> messages, IReadOnlyDictionary<string, string>? voice = null, string notDone = "(voice message, not transcribed)")
    {
        var sb = new StringBuilder();
        DateTime? day = null;
        foreach (var m in messages)
        {
            if (m.Sender == null) continue;
            if (m.Time is { } t && day != t.Date)
            {
                if (sb.Length > 0) sb.Append('\n');
                sb.Append(t.ToString("dddd, MMMM d, yyyy", CultureInfo.InvariantCulture)).Append('\n');
                day = t.Date;
            }
            var who = m.Sender + (m.Time is { } tt ? ", " + tt.ToString("h:mm tt", CultureInfo.InvariantCulture) : "");
            string body;
            if (m.Attachment != null && IsAudio(m.Attachment))
            {
                var said = voice != null && voice.TryGetValue(m.Attachment, out var v)
                    ? v switch { "" => "(no speech)", Unreadable => "(voice message Tokalot couldn't read)", Missing => "(voice message, not in the export)", _ => v }
                    : notDone;
                who += " (voice)";
                body = said + (m.Text.Length > 0 ? "\n" + m.Text : "");
            }
            else if (m.Attachment != null) body = "[" + m.Attachment + "]" + (m.Text.Length > 0 ? " " + m.Text : "");
            else body = m.Text;
            sb.Append(who).Append(": ").Append(body).Append('\n');
        }
        return sb.ToString().TrimEnd();
    }

    /** Copied messages ("[3:45 PM, 12/19/2026] Sam: hi") read the same way as a chat; other text is left as it is. */
    public static string TidyPasted(string text)
    {
        var first = Regex.Replace(text.TrimStart().Split('\n')[0], "^" + Marks + "+", "");
        if (!DateFirst.IsMatch(first) && !TimeFirst.IsMatch(first)) return text.Trim();
        var messages = Parse(text);
        return messages.Any(m => m.Sender != null) ? Format(messages) : text.Trim();
    }
}
