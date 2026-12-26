#pragma once
#include <glib.h>

typedef struct { float x, y; } Point;
gboolean words_load(const char *directory);
const char *words_correct(const char *word);
unsigned words_suggest(const char *prefix, const char *out[3], gboolean *first_is_correction);
const char *words_swipe(const Point *path, unsigned count, const Point keys[26]);
