"""
Builds the keyboard's casual-English additions (app/src/main/assets/keyboard/en_US_casual.txt): slang, chat words
and spoken spellings ("outta", "nothin", "coulda", "tbh") that the 2014 word list lacks or barely has, so the
keyboard takes them for words instead of typos. Run monthly by .github/workflows/casual-words.yml.

    python3 tools/keyboard/make_casual.py [--frequency en_50k.txt] [--out path]

Sources, both under CC BY-SA 4.0 (the output file is too; the rest of Tokalot stays MIT):
  - Wiktionary (https://en.wiktionary.org), the English slang, Internet slang and pronunciation-spelling
    categories: WHICH words are casual English. Kept up to date by its editors, so new slang arrives.
  - FrequencyWords by Hermit Dave (https://github.com/hermitdave/FrequencyWords), OpenSubtitles 2018 counts:
    HOW common each one is in speech.

A word goes in when Wiktionary files it as casual English AND people say it (it is in the subtitle counts). Left
out: anything Wiktionary also files as vulgar, offensive, derogatory or a slur, or that the word list marks
offensive, contains such a word, or spells one without its vowels ("fggt"); names (the list has them capitalised);
apostrophe-less contractions ("wasnt", fixed to "wasn't"); words one slip from a common word (NEAR, "teh", "thnk"),
so real typos still get fixed; words the list already has at COMMON or more; anything in en_US_extra.txt (hand-kept,
it wins) or casual_block.txt (left out by hand). Texting shorthand ("tbh", "ngl") is hand-kept in en_US_extra.txt.
"""
import argparse, gzip, json, math, os, re, sys, time, urllib.parse, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, '..', '..', 'app', 'src', 'main', 'assets', 'keyboard')
API = 'https://en.wiktionary.org/w/api.php'
FREQ_URL = 'https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_50k.txt'
UA = 'TokalotKeyboardWordlist/1.0 (https://github.com/sidewinderzz/tokalot)'

CASUAL = ['English slang', 'English Internet slang', 'English internet slang', 'English pronunciation spellings', 'English eye dialect',
          'English colloquialisms', 'English informal terms', 'English text messaging slang']
BANNED = ['English vulgarities', 'English offensive terms', 'English derogatory terms', 'English ethnic slurs',
          'English swear words', 'English sexual slang', 'English disability slurs', 'English homophobic slurs',
          'English misogynistic terms', 'English racial slurs', 'English slurs']
WORD = re.compile(r"^[a-z][a-z']{1,14}$")
COMMON = 40          # the list has it this commonly already: an ordinary word, leave it to the list
NEAR = 100           # a word one slip from a word at least this common is more likely that word mistyped
LOW, HIGH = 60, 120  # probabilities given (0-255 scale of en_US.txt.gz)


def get(url):
    req = urllib.request.Request(url, headers={'User-Agent': UA})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read().decode('utf-8')
        except Exception as e:
            if attempt == 4: raise
            time.sleep(2 + 3 * attempt)


def members(category):
    """Page titles in one Wiktionary category (main namespace only)."""
    out, cont = [], {}
    while True:
        q = {'action': 'query', 'list': 'categorymembers', 'cmtitle': 'Category:' + category, 'cmnamespace': 0,
             'cmtype': 'page', 'cmlimit': 500, 'format': 'json', **cont}
        d = json.loads(get(API + '?' + urllib.parse.urlencode(q)))
        out += [m['title'] for m in d.get('query', {}).get('categorymembers', [])]
        if 'continue' not in d: return out
        cont = d['continue']
        time.sleep(0.5)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--frequency', help='FrequencyWords en_50k.txt (downloaded if left out)')
    ap.add_argument('--out', default=os.path.join(ASSETS, 'en_US_casual.txt'))
    a = ap.parse_args()

    listed, flagged, caps, apos = {}, set(), set(), set()
    for line in gzip.open(os.path.join(ASSETS, 'en_US.txt.gz'), 'rt', encoding='utf-8'):
        if line.startswith('='): break
        t = line.rstrip('\n').split('\t')
        if len(t) < 2 or not t[1].isdigit(): continue
        w = t[0]
        if len(t) > 2 and t[2] == 'x': flagged.add(w.lower())
        if w[:1].isupper(): caps.add(w.lower())
        if "'" in w: apos.add(w.lower().replace("'", ''))
        k = w.lower().replace("'", '')
        listed[k] = max(listed.get(k, 0), int(t[1]))
    hand = set()
    for line in open(os.path.join(ASSETS, 'en_US_extra.txt'), encoding='utf-8'):
        if line.startswith('='): break
        if not line.strip() or line.startswith('#'): continue
        t = line.rstrip('\n').split('\t')
        hand.add(t[0].lower())
        if len(t) > 2 and t[2] in ('x', 's'): flagged.add(t[0].lower())
    block_path = os.path.join(HERE, 'casual_block.txt')
    if os.path.exists(block_path):
        hand |= {l.strip().lower() for l in open(block_path, encoding='utf-8') if l.strip() and not l.startswith('#')}

    def skeleton(w): return re.sub(r'(.)\1+', r'\1', re.sub('[aeiou]', '', w))
    bad_stems = [w for w in flagged if len(w) >= 4]
    bad_skeletons = {skeleton(w) for w in bad_stems}
    common = {w for w, p in listed.items() if p >= NEAR}
    letters = 'abcdefghijklmnopqrstuvwxyz'

    def near(w):
        """One letter added, left out, changed or two swapped away from a common word."""
        for i in range(len(w) + 1):
            if any(w[:i] + c + w[i:] in common for c in letters): return True
        for i in range(len(w)):
            if len(w) > 3 and w[:i] + w[i + 1:] in common: return True
            if any(c != w[i] and w[:i] + c + w[i + 1:] in common for c in letters): return True
        return any(w[:i] + w[i + 1] + w[i] + w[i + 2:] in common for i in range(len(w) - 1) if w[i] != w[i + 1])

    text = open(a.frequency, encoding='utf-8').read() if a.frequency else get(FREQ_URL)
    rank = {}
    for i, line in enumerate(text.splitlines()):
        w = line.split(' ')[0]
        if w and w not in rank: rank[w] = i + 1

    casual, banned = set(), set()
    for c in CASUAL:
        got = members(c); print(f'{c}: {len(got)}', file=sys.stderr); casual.update(got)
    for c in BANNED:
        got = members(c); print(f'{c}: {len(got)}', file=sys.stderr); banned.update(got)

    out = {}
    for w in casual:
        if not WORD.match(w) or len(w) < 3 or w not in rank: continue
        k = w.replace("'", '')
        if w in banned or w in hand or w in flagged or w in caps or k in apos or listed.get(k, 0) >= COMMON: continue
        if any(s in w for s in bad_stems) or skeleton(w) in bad_skeletons or near(w): continue
        out[w] = round(min(HIGH, max(LOW, 160 - 20 * math.log10(rank[w]))))

    with open(a.out, 'w', encoding='utf-8') as f:
        f.write('# Tokalot keyboard: casual English the word list lacks or barely has (slang, chat words, spoken spellings),\n'
                '# added so the keyboard takes them for words, not typos. Made by tools/keyboard/make_casual.py; do not edit.\n'
                '# Which words: Wiktionary (https://en.wiktionary.org), its English slang, Internet slang and pronunciation-\n'
                '# spelling categories. How common: FrequencyWords by Hermit Dave (https://github.com/hermitdave/FrequencyWords),\n'
                '# OpenSubtitles 2018 counts. Both CC BY-SA 4.0, and so is this file:\n'
                '# https://creativecommons.org/licenses/by-sa/4.0/ . The rest of Tokalot is under the MIT licence.\n'
                '#   word<TAB>probability\n')
        for w in sorted(out): f.write(f'{w}\t{out[w]}\n')
    print(f'{len(out)} words -> {a.out}', file=sys.stderr)


if __name__ == '__main__':
    main()
