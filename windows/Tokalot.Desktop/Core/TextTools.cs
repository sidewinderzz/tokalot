using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;

namespace Tokalot.Desktop.Core;

/** Plain-code text handling: noise stripping, the no-AI fallback cleanup, and snippets. Mirrors Android's TextTools. */
public static class TextTools
{
    /**
     * Two words run together by a missed space ("did.We", "page.Also", "verticalAlso", "sideOf"): a lower-case word
     * of 2+ letters, maybe a full stop, then a capitalised word. Never a real name (iPhone, eBay, GitHub, McKay, macOS
     * all fail it). Kept out of the speech model's hint and the cleanup's spelling list, and never learned. Same as Android.
     */
    private static readonly System.Text.RegularExpressions.Regex GluedRx = new(@"^\p{Ll}{2,}[.!?]?\p{Lu}\p{Ll}+$");
    /**
     * What to tell the user when a speech service turned a dictation down. A used-up daily limit or an account with no
     * credit is said plainly: otherwise the dictation quietly falls back to the weaker local model. Same as Android.
     */
    public static string SttTrouble(string label, string? message, string shortMessage)
    {
        var m = message ?? "";
        if (m.Contains("429") && Regex.IsMatch(m, "(?i)per day|RPD")) return $"{label}'s daily limit is used up (it resets within a day)";
        if (Regex.IsMatch(m, "(?i)no credits|insufficient_quota|exceeded your current quota")) return $"{label} has no credit left on its account";
        return $"{label} failed: {shortMessage}";
    }

    public static bool Glued(string word) => GluedRx.IsMatch(word);

    /** The dictionary as the speech model and the cleanup are given it: without Glued entries. */
    public static List<string> SpeechWords(IEnumerable<string> words) => words.Where(w => !Glued(w)).ToList();

    private static readonly Regex Noise = new(@"\[[^\]]*]|\((?:music|laughs?|applause|silence|inaudible|blank_audio|noise)[^)]*\)|\*[^*]*\*", RegexOptions.IgnoreCase);
    private static readonly Regex Fillers = new(@"(?i)\b(?:um+|uh+|erm|hmm+)\b[,.]?\s*"); // not "er"/"mm": those are real words (the ER, 5 mm)
    private static readonly Regex Spaces = new(@"\s+");
    private static readonly Regex SpaceBeforePunct = new(@"\s+([,.!?;:])");

    /** Removes Whisper's sound tags like [BLANK_AUDIO] or (music). */
    public static string StripNoise(string s) => Spaces.Replace(Noise.Replace(s, " "), " ").Trim();

    /** True when the text has no letters or digits (e.g. a lone "." returned by Whisper on silence). */
    public static bool IsPunctuationOnly(string s) => !s.Any(char.IsLetterOrDigit);

    private static readonly Regex NotLetters = new(@"[^a-z ]");
    private static readonly HashSet<string> Phantoms = new()
    {
        "thank you", "thank you very much", "thank you for watching", "thanks for watching", "you", "bye", "beep",
    };

    /** Whisper invents these for silence or a lone beep. Only trusted as "nothing said" when barely any sound was heard. */
    public static bool IsPhantom(string s) => Phantoms.Contains(Spaces.Replace(NotLetters.Replace(s.ToLowerInvariant(), " "), " ").Trim());

    private static readonly Regex Piece = new(@"[,.!?;:]+");
    private static readonly Regex NotWord = new(@"[^\p{L}\p{N} ]");
    private static string Key(string s) => Spaces.Replace(NotWord.Replace(s.ToLowerInvariant(), " "), " ").Trim();

    /**
     * Whisper is given the dictionary as its prompt. On a clip with nothing said it can hand that prompt back,
     * mixed with its stock phrases: "Thank you. Thank you. Hó, Tokalot, Marisol." True when the text is made of
     * nothing but those (plus a stray syllable or two). sparse: barely any sound was heard, so one dictionary
     * word or a stock phrase alone is enough; otherwise it takes two dictionary words and nothing else.
     */
    public static bool IsEcho(string s, IEnumerable<string> words, bool sparse)
    {
        var dict = words.Select(Key).Where(k => k.Length > 0).ToHashSet();
        var pieces = Piece.Split(s).Select(Key).Where(k => k.Length > 0).ToList();
        if (pieces.Count == 0) return false;
        int fromDict = 0, stock = 0;
        foreach (var p in pieces)
        {
            if (dict.Contains(p)) fromDict++;
            else if (Phantoms.Contains(Spaces.Replace(NotLetters.Replace(p, " "), " ").Trim())) stock++;
            else if (p.Length <= 3 && !p.Contains(' ')) { } // "Hó", "Oh"
            else return false;
        }
        return sparse ? fromDict + stock > 0 : fromDict >= 2;
    }

    /** The fallback when AI cleanup is off or unreachable. */
    public static string BasicClean(string s)
    {
        var t = SpaceBeforePunct.Replace(Spaces.Replace(Fillers.Replace(s, ""), " "), "$1").Trim();
        return t.Length == 0 ? t : char.ToUpperInvariant(t[0]) + t[1..];
    }

    public static int WordCount(string s) => Spaces.Split(s).Count(w => w.Length > 0);

    /** Words that carry text: list numbers, bullets and bare punctuation don't count. */
    private static int Spoken(string s) => Spaces.Split(s).Count(w => w.Any(char.IsLetter));

    /**
     * True when a cleanup result has clearly more words than went in. Cleanup removes fillers and reformats;
     * it never adds sentences. When it does, the model has answered the dictation instead of cleaning it
     * (a request to an AI, say, got a reply written under it), and the result must not be typed.
     */
    public static bool AddedText(string input, string output) => Spoken(output) > Spoken(input) * 1.25 + 5;

    private static readonly Regex EscapedBreak = new(@"(?:\\r)?\\n");
    private static readonly Regex SaysBackslash = new(@"(?i)\\|\bback ?slash");

    /**
     * Some models write a line break as the two characters backslash and n ("options:\n1. Go to town"), which then got
     * pasted as is. Turns those into real line breaks, unless the user's own text had a backslash or said "backslash"
     * (code, a file path), where a typed \n may be meant.
     */
    public static string RealLineBreaks(string input, string output) =>
        !output.Contains("\\n") || SaysBackslash.IsMatch(input) ? output : EscapedBreak.Replace(output, "\n");

    // Things only the AI cleanup can deal with: fillers, self-corrections, spoken punctuation and formatting,
    // and a word spelled out letter by letter ("K-U-B-O-T-A").
    private static readonly Regex NeedsAi = new(@"(?i)\b(?:um+|uh+|er+m?|hmm+|you know|i mean|actually|scratch that|no wait|wait no|sorry|or rather|correction|let me rephrase|new line|new paragraph|next line|bullet|number (?:one|two|three|four|five|\d+)|first(?:ly)?|second(?:ly)?|third(?:ly)?|comma|period|full stop|question mark|exclamation (?:point|mark)|colon|semicolon|quote|unquote|open paren\w*|close paren\w*|dash|hyphen|slash|at sign|dot com|hashtag|emoji|all caps|capital|lol|spelled|spelt)\b|(?<![\p{L}\d])\p{L}(?:[\s.,-]+\p{L}(?![\p{L}\d])){2,}(?![\p{L}\d])");
    private static readonly Regex Stutter = new(@"(?i)\b(\w+)[ ,]+\1\b");
    public const int QuickWords = 20;

    /**
     * True when a short dictation came out of speech recognition already fit to type, so the AI cleanup
     * (the slower half of a short dictation) has nothing to do: no fillers, corrections, repeats or spoken
     * formatting, no snippets, a style that is just normal capitals and punctuation, and no instructions
     * of the user's own. Email is left out because its greeting and sign-off are laid out by the cleanup.
     */
    public static bool NothingToFix(string text, bool hasSnippets, string styleId, string categoryId, string custom)
    {
        if (hasSnippets || text.Length == 0 || WordCount(text) > QuickWords) return false;
        if (styleId != "FORMAL" && styleId != "CASUAL") return false;
        if (categoryId == "EMAIL") return false;
        var own = custom.Trim();
        if (own.Length > 0 && own != Catalog.DefaultInstructions) return false;
        if (text.Contains('\n')) return false;
        return !NeedsAi.IsMatch(text) && !Stutter.IsMatch(text);
    }

    private static Regex TriggerRegex(string trigger)
    {
        var parts = Spaces.Split(trigger.Trim()).Where(p => p.Length > 0).Select(Regex.Escape);
        // Whisper may add commas/periods between spoken words, so allow punctuation between them.
        return new Regex(@"(?i)(?<![\w])" + string.Join(@"[\s,.!?;:\-]*", parts) + @"(?![\w])");
    }

    /** Swaps spoken trigger phrases for {{SNIPn}} placeholders so the AI can't reword snippet text. */
    public static (string Text, Dictionary<string, string> Map) Protect(string text, IEnumerable<Snippet> snippets)
    {
        var map = new Dictionary<string, string>();
        foreach (var sn in snippets.Where(s => !string.IsNullOrWhiteSpace(s.Trigger)).OrderByDescending(s => s.Trigger.Length))
        {
            var re = TriggerRegex(sn.Trigger);
            if (!re.IsMatch(text)) continue;
            var token = "{{SNIP" + (map.Count + 1) + "}}";
            map[token] = sn.Text;
            text = re.Replace(text, token);
        }
        return (text, map);
    }

    /** Puts snippet text back. If the model dropped a placeholder, append it rather than lose it. */
    public static string Restore(string text, Dictionary<string, string> map)
    {
        foreach (var (token, value) in map)
            text = text.Contains(token) ? text.Replace(token, value) : (text + " " + value).Trim();
        return text;
    }
}
