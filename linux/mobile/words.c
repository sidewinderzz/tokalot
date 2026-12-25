// SPDX-License-Identifier: MIT
#include "words.h"
#include <math.h>
#include <string.h>
#include <zlib.h>

enum { SAMPLES = 20, MAX_WORD = 31 };
typedef struct { char text[MAX_WORD + 1]; unsigned char rank; } Word;
typedef struct { const char *text; int rank; } RankedWord;
static GHashTable *vocabulary, *shortcuts;
static GArray *ends[26][26];
static GArray *ranked;

static int compare_ranked(gconstpointer a, gconstpointer b)
{
    const RankedWord *wa = a, *wb = b;
    if (wa->rank != wb->rank) return wb->rank - wa->rank;
    return strcmp(wa->text, wb->text);
}

static void load(gzFile file)
{
    char line[256];
    enum { WORD_LIST, SHORTCUTS, SKIP } section = WORD_LIST;
    while (gzgets(file, line, sizeof line)) {
        g_strchomp(line);
        if (line[0] == '#') continue;
        if (line[0] == '=') {
            section = !strcmp(line, "=shortcuts") ? SHORTCUTS : SKIP;
            continue;
        }
        if (section == SKIP) continue;
        char **fields = g_strsplit(line, "\t", 3);
        if (g_strv_length(fields) < 2) {
            g_strfreev(fields);
            continue;
        }
        char *word = g_ascii_strdown(fields[0], -1);
        if (section == SHORTCUTS) {
            if (fields[2] && atoi(fields[2]) >= 14)
                g_hash_table_replace(shortcuts, g_strdup(word), g_strdup(fields[1]));
        } else {
            int rank = atoi(fields[1]) + 1;
            gpointer previous = g_hash_table_lookup(vocabulary, word);
            int old = GPOINTER_TO_INT(previous);
            if (fields[2] && (strchr(fields[2], 'x') || strchr(fields[2], 's'))) rank = -1;
            else if (old < 0 && g_strcmp0(fields[2], "ok")) rank = -1;
            else rank = MAX(rank, old);
            g_hash_table_replace(vocabulary, g_strdup(word), GINT_TO_POINTER(rank));
        }
        g_free(word);
        g_strfreev(fields);
    }
}

gboolean words_load(const char *directory)
{
    vocabulary = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, NULL);
    shortcuts = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, g_free);
    for (unsigned i = 0; i < 2; i++) {
        char *name = g_build_filename(directory, i ? "en_US_extra.txt" : "en_US.txt.gz", NULL);
        gzFile file = gzopen(name, "rb");
        g_free(name);
        if (!file) return FALSE;
        load(file);
        gzclose(file);
    }

    ranked = g_array_new(FALSE, FALSE, sizeof(RankedWord));
    GHashTableIter iter;
    gpointer key, value;
    g_hash_table_iter_init(&iter, vocabulary);
    while (g_hash_table_iter_next(&iter, &key, &value)) {
        const char *text = key;
        size_t n = strlen(text);
        int rank = GPOINTER_TO_INT(value) - 1;
        if (n >= 1 && n <= MAX_WORD && rank >= 30 && strspn(text, "abcdefghijklmnopqrstuvwxyz'") == n) {
            RankedWord item = { .text = text, .rank = rank };
            g_array_append_val(ranked, item);
        }
        if (n < 2 || n > MAX_WORD || rank < 30 || strspn(text, "abcdefghijklmnopqrstuvwxyz") != n) continue;
        GArray **bucket = &ends[text[0] - 'a'][text[n - 1] - 'a'];
        if (!*bucket) *bucket = g_array_new(FALSE, FALSE, sizeof(Word));
        Word word = { .rank = MIN(rank, 255) };
        strcpy(word.text, text);
        g_array_append_val(*bucket, word);
    }
    g_array_sort(ranked, compare_ranked);
    return TRUE;
}

static void consider(const char *candidate, int *first, int *second, const char **best)
{
    gpointer key, value;
    if (!g_hash_table_lookup_extended(vocabulary, candidate, &key, &value) || key == *best) return;
    int rank = GPOINTER_TO_INT(value);
    if (rank > *first) {
        *second = *first;
        *first = rank;
        *best = key;
    } else if (rank > *second) {
        *second = rank;
    }
}

const char *words_correct(const char *word)
{
    size_t n = strlen(word);
    if (n < 2 || n >= MAX_WORD || strspn(word, "abcdefghijklmnopqrstuvwxyz") != n) return NULL;
    const char *shortcut = g_hash_table_lookup(shortcuts, word);
    if (shortcut && GPOINTER_TO_INT(g_hash_table_lookup(vocabulary, shortcut)) >= 0) return shortcut;
    if (n < 3 || g_hash_table_contains(vocabulary, word)) return NULL;

    int first = 0, second = 0;
    const char *best = NULL;
    char candidate[MAX_WORD + 1];
    // A swapped pair keeps every letter the user pressed. Prefer a clear
    // transposition such as tset → test over dropping a letter to get set.
    for (size_t i = 0; i + 1 < n; i++) {
        strcpy(candidate, word);
        candidate[i] = word[i + 1];
        candidate[i + 1] = word[i];
        consider(candidate, &first, &second, &best);
    }
    if (first >= 85 && first - second >= 17) return best;

    for (size_t i = 0; i <= n; i++) {
        memcpy(candidate, word, i);
        if (i < n) {
            strcpy(candidate + i, word + i + 1);
            consider(candidate, &first, &second, &best);
            strcpy(candidate + i, word + i);
            for (char c = 'a'; c <= 'z'; c++) {
                candidate[i] = c;
                consider(candidate, &first, &second, &best);
            }
        }
        strcpy(candidate + i + 1, word + i);
        for (char c = 'a'; c <= 'z'; c++) {
            candidate[i] = c;
            consider(candidate, &first, &second, &best);
        }
    }
    return first >= 85 && first - second >= 17 ? best : NULL;
}

unsigned words_suggest(const char *prefix, const char *out[3], gboolean *first_is_correction)
{
    if (first_is_correction) *first_is_correction = FALSE;
    if (!prefix || !ranked) return 0;
    size_t n = strlen(prefix);
    if (n < 1 || n >= MAX_WORD || strspn(prefix, "abcdefghijklmnopqrstuvwxyz") != n) return 0;

    unsigned count = 0;
    const char *corr = n >= 2 ? words_correct(prefix) : NULL;
    if (corr) {
        out[count++] = corr;
        if (first_is_correction) *first_is_correction = TRUE;
    } else {
        gpointer key, value;
        if (g_hash_table_lookup_extended(vocabulary, prefix, &key, &value) && GPOINTER_TO_INT(value) >= 0)
            out[count++] = key;
    }

    for (unsigned i = 0; i < ranked->len && count < 3; i++) {
        const char *text = g_array_index(ranked, RankedWord, i).text;
        if (strncmp(text, prefix, n) != 0) continue;
        gboolean dup = FALSE;
        for (unsigned j = 0; j < count; j++) {
            if (!strcmp(out[j], text)) { dup = TRUE; break; }
        }
        if (!dup) out[count++] = text;
    }
    return count;
}

static float distance2(Point a, Point b)
{
    float dx = a.x - b.x, dy = a.y - b.y;
    return dx * dx + dy * dy;
}

// Compare evenly spaced samples along the gesture with samples along each
// word's key centres. Scores use key widths, so the window size is irrelevant.
static float sample(const Point *path, unsigned n, Point out[SAMPLES])
{
    float lengths[256] = {0};
    for (unsigned i = 1; i < n; i++)
        lengths[i] = lengths[i - 1] + sqrtf(distance2(path[i], path[i - 1]));
    float total = lengths[n - 1];
    unsigned segment = 1;
    for (unsigned i = 0; i < SAMPLES; i++) {
        float target = total * i / (SAMPLES - 1);
        while (segment + 1 < n && lengths[segment] < target) segment++;
        float span = lengths[segment] - lengths[segment - 1];
        float f = span > 0 ? (target - lengths[segment - 1]) / span : 0;
        Point a = path[segment - 1], b = path[segment];
        out[i] = (Point){ a.x + f * (b.x - a.x), a.y + f * (b.y - a.y) };
    }
    return total;
}

const char *words_swipe(const Point *path, unsigned count, const Point keys[26])
{
    if (count < 2 || count > 256) return NULL;
    Point actual[SAMPLES];
    float length = sample(path, count, actual);
    if (length < 0.65f) return NULL;

    const char *best = NULL;
    float best_score = 1.7f;
    for (unsigned a = 0; a < 26; a++) {
        float start = distance2(path[0], keys[a]);
        if (start > 1.5f) continue;
        for (unsigned b = 0; b < 26; b++) {
            float end = distance2(path[count - 1], keys[b]);
            GArray *bucket = ends[a][b];
            if (!bucket || end > 2.2f) continue;
            for (unsigned i = 0; i < bucket->len; i++) {
                const Word *word = &g_array_index(bucket, Word, i);
                Point ideal[MAX_WORD], points[SAMPLES];
                unsigned n = 0;
                for (const char *c = word->text; *c; c++) ideal[n++] = keys[*c - 'a'];
                float delta = fabsf(sample(ideal, n, points) - length);
                if (delta > 4) continue;
                float shape = 0;
                for (unsigned j = 0; j < SAMPLES; j++) shape += distance2(points[j], actual[j]);
                float score = shape / SAMPLES + 0.12f * delta + 0.18f * (start + end) - word->rank / 800.f;
                if (score < best_score) {
                    best = word->text;
                    best_score = score;
                }
            }
        }
    }
    return best;
}
