// SPDX-License-Identifier: MIT
#define _GNU_SOURCE
#include <cairo/cairo.h>
#include <ctype.h>
#include <gdk/gdkwayland.h>
#include <gtk/gtk.h>
#include <gtk-layer-shell.h>
#include <errno.h>
#include <fcntl.h>
#include <glib-unix.h>
#include <linux/input-event-codes.h>
#include <math.h>
#include <pango/pangocairo.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <xkbcommon/xkbcommon.h>
#include "input-method-unstable-v2-client.h"
#include "virtual-keyboard-unstable-v1-client.h"
#include "words.h"

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

enum {
    LOGICAL_W = 360,
    LOGICAL_H = 316,
    MAX_KEYS = 96,
    LONG_PRESS_MS = 380,
    REPEAT_DELAY_MS = 450,
    REPEAT_INTERVAL_MS = 70,
};

enum {
    MIC = 1,
    MIC_CANCEL,
    PASTE,
    GRID,
    EMOJI,
    HIDE,
    LANGUAGE,
    SHIFT,
    SYMBOLS,
    BACK,
    ENTER,
    SPACE,
    TAB,
    CTRL,
    ALT,
    ESC,
    LEFT,
    UP,
    DOWN,
    RIGHT,
    SYM_PIPE,
    SYM_SLASH,
    SYM_MINUS,
    SYM_TILDE,
    SUGGEST0,
    SUGGEST1,
    SUGGEST2,
    DISMISS_SAY,
};

enum {
    ROLE_NORMAL = 0,
    ROLE_SPECIAL,
    ROLE_PILL_SPECIAL,
    ROLE_ACCENT_PILL,
    ROLE_STRIP_ICON,
    ROLE_STRIP_KEY,
    ROLE_SUGGEST,
    ROLE_MIC_DISC,
    ROLE_FOOTER_ICON,
};

enum {
    ICON_NONE = 0,
    ICON_GRID,
    ICON_CLIPBOARD,
    ICON_EMOJI,
    ICON_MIC,
    ICON_CLOSE,
    ICON_CHECK,
    ICON_SHIFT,
    ICON_BACK,
    ICON_ENTER,
    ICON_HIDE,
    ICON_GLOBE,
};

enum {
    DICT_IDLE = 0,
    DICT_STARTING,
    DICT_LISTENING,
    DICT_WORKING,
    DICT_SAY,
};

enum { LEVEL_BARS = 18 };

typedef struct {
    double x, width;
    double y, height;
    unsigned code, action, role, icon, level;
    gboolean raw_px; // TRUE when x/width are logical dp in 0..360 rather than 0..10 key units
    gboolean latched;
    gboolean disabled;
    gboolean bold;
    char label[32];
    char hint[8];
} Key;

typedef struct {
    GdkRGBA bg;
    GdkRGBA key;
    GdkRGBA special;
    GdkRGBA pressed;
    GdkRGBA latched;
    GdkRGBA accent;
    GdkRGBA on_accent;
    GdkRGBA ink;
    GdkRGBA muted;
    GdkRGBA divider;
    GdkRGBA popup;
    GdkRGBA shadow;
    GdkRGBA highlight;
    char font[64];
} Theme;

static GtkWidget *window, *canvas;
static struct wl_seat *seat;
static struct zwp_input_method_manager_v2 *im_manager;
static struct zwp_virtual_keyboard_manager_v1 *vk_manager;
static struct zwp_virtual_keyboard_v1 *vk;
static struct zwp_input_method_v2 *im;
static struct xkb_context *xkb;
static struct xkb_keymap *map;
static xkb_mod_mask_t shift_mask, ctrl_mask, alt_mask;

static Key keys[MAX_KEYS];
static unsigned key_count;
static Point centers[26], path[256];
static unsigned path_count;
static unsigned serial, pending_cursor, pending_anchor, cursor, anchor;
static char *pending_text, *surrounding;
static gboolean pending_active, active, pending_plain, plain;
static gboolean pending_private, private_field, pending_terminal, terminal_field;
static gboolean probed_terminal;
static unsigned focus_gen;
static gboolean pending_no_auto, no_auto_field;
static gboolean fixed, english = TRUE, dictionary, has_sources, has_emoji;
static gboolean hidden, manual, shifted, symbols, control, alt_mod, utility_bar, mic_busy, swipe, mouse_down;
static gboolean grid_manual;
static double term_scroll, term_drag_x, term_drag_start;
static gboolean term_dragging, term_scrolled;
static gboolean term_probe_busy;
static gboolean long_fired;
static gboolean render_mode;
static int pressed = -1;
static guint repeat, long_timer, anim_timer, say_timer, watch_source, watch_retry_timer, css_timer;
static GdkEventSequence *finger;
static GSettings *sources, *osk_settings;
static GFileMonitor *css_monitor;
static GDBusConnection *osk_bus;
static Theme theme;

static unsigned dict_state;
static double dict_level, anim_phase;
static double level_hist[LEVEL_BARS];
static char dict_text[256];
static gboolean cancel_pending;
static gint64 mic_start_lock_until_us;
static GIOChannel *watch_chan;
static char watch_buf[1024];
static size_t watch_buf_len;
static unsigned watch_backoff_ms = 1200;
static gboolean watch_connected;

static const char *suggest_words[3];
static unsigned suggest_count;
static gboolean suggest_is_corr;
static unsigned suggest_replace_len;
static gboolean suggest_cap;
static gboolean suggest_from_buffer;

// Local word buffer for apps that send no surrounding text (e.g. XWayland, terminals).
enum { TYPED_MAX = 30, TYPED_TIMEOUT_US = 5000000 };
static char typed_buf[TYPED_MAX + 1];
static unsigned typed_len;
static gint64 typed_last_us;

static const char osk_name[] = "sm.puri.OSK0";
static const char osk_path[] = "/sm/puri/OSK0";
static const char paste_interface[] = "org.tokalot.Keyboard";

static void send_key(unsigned code, xkb_mod_mask_t mods);
static void layout_keys(double w, double h);
static void draw_surface(cairo_t *cr, double w, double h);

static GdkRGBA rgba_hex(const char *s)
{
    GdkRGBA c = {0, 0, 0, 1};
    gdk_rgba_parse(&c, s);
    return c;
}

static GdkRGBA mix(GdkRGBA a, GdkRGBA b, double t)
{
    return (GdkRGBA){
        .red = a.red + (b.red - a.red) * t,
        .green = a.green + (b.green - a.green) * t,
        .blue = a.blue + (b.blue - a.blue) * t,
        .alpha = a.alpha + (b.alpha - a.alpha) * t,
    };
}

static double luminance(GdkRGBA c)
{
    return 0.2126 * c.red + 0.7152 * c.green + 0.0722 * c.blue;
}

static GdkRGBA contrast_fg(GdkRGBA bg)
{
    return luminance(bg) > 0.55 ? rgba_hex("#101b14") : rgba_hex("#ffffff");
}

static void derive_theme_roles(gboolean has_special, gboolean has_pressed, gboolean has_latched)
{
    gboolean dark = luminance(theme.bg) < 0.45;
    if (!has_special) {
        theme.special = dark ? mix(theme.key, theme.bg, 0.55) : mix(theme.key, theme.bg, 0.45);
    }
    if (!has_pressed) {
        theme.pressed = dark ? mix(theme.key, theme.ink, 0.22) : mix(theme.key, rgba_hex("#000000"), 0.14);
    }
    if (!has_latched) {
        theme.latched = mix(theme.key, theme.accent, dark ? 0.35 : 0.28);
    }
    theme.on_accent = luminance(theme.accent) > 0.72 ? rgba_hex("#101b14") : rgba_hex("#ffffff");
    theme.muted = mix(theme.ink, theme.key, 0.42);
    theme.divider = mix(theme.bg, theme.ink, dark ? 0.20 : 0.16);
    theme.popup = dark ? mix(theme.key, theme.ink, 0.12) : rgba_hex("#ffffff");
    theme.shadow = (GdkRGBA){ 0, 0, 0, dark ? 0.36 : 0.14 };
    theme.highlight = (GdkRGBA){ 1, 1, 1, dark ? 0.055 : 0.45 };
}

static char *strip_css_comments(const char *src)
{
    size_t n = strlen(src);
    char *out = g_malloc(n + 1);
    size_t j = 0;
    for (size_t i = 0; i < n; i++) {
        if (src[i] == '/' && i + 1 < n && src[i + 1] == '*') {
            i += 2;
            while (i + 1 < n && !(src[i] == '*' && src[i + 1] == '/')) i++;
            i++;
            continue;
        }
        out[j++] = src[i];
    }
    out[j] = '\0';
    return out;
}

static gboolean selector_matches(const char *selector_list, const char *target)
{
    char **parts = g_strsplit(selector_list, ",", -1);
    gboolean found = FALSE;
    for (int i = 0; parts[i]; i++) {
        char *s = g_strstrip(parts[i]);
        if (!g_ascii_strcasecmp(s, target)) {
            found = TRUE;
            break;
        }
    }
    g_strfreev(parts);
    return found;
}

static gboolean parse_font_family(const char *val, char *out, size_t out_size)
{
    char *copy = g_strdup(val);
    char *comma = strchr(copy, ',');
    if (comma) *comma = '\0';
    char *s = g_strstrip(copy);
    size_t len = strlen(s);
    if (len >= 2 && ((s[0] == '"' && s[len - 1] == '"') || (s[0] == '\'' && s[len - 1] == '\''))) {
        s[len - 1] = '\0';
        s++;
    }
    gboolean ok = *s != '\0' && g_ascii_strcasecmp(s, "inherit") && g_ascii_strcasecmp(s, "initial");
    if (ok) g_strlcpy(out, s, out_size);
    g_free(copy);
    return ok;
}

static gboolean parse_css_color(const char *val, GdkRGBA *out)
{
    char *copy = g_strdup(val);
    char *s = g_strstrip(copy);
    // Strip trailing !important if present.
    char *bang = strchr(s, '!');
    if (bang) {
        *bang = '\0';
        s = g_strstrip(s);
    }
    gboolean ok = *s && !strstr(s, "gradient") && !strstr(s, "url(") && gdk_rgba_parse(out, s);
    g_free(copy);
    return ok;
}

static void apply_css_rule(const char *sel, const char *body,
                           gboolean *has_special, gboolean *has_pressed, gboolean *has_latched)
{
    gboolean is_view = selector_matches(sel, "sq_view") || selector_matches(sel, "view") || selector_matches(sel, "window");
    gboolean is_btn = selector_matches(sel, "sq_button") || selector_matches(sel, "button");
    gboolean is_special = selector_matches(sel, "sq_button.special") || selector_matches(sel, "sq_button.wide") ||
                          selector_matches(sel, "sq_button.alt") || selector_matches(sel, "#shift");
    gboolean is_pressed = selector_matches(sel, "sq_button:active") || selector_matches(sel, "sq_button:pressed") ||
                          selector_matches(sel, "button:active");
    gboolean is_latched = selector_matches(sel, "sq_button:checked") || selector_matches(sel, "sq_button.locked") ||
                          selector_matches(sel, "sq_button.latched");
    gboolean is_return = selector_matches(sel, "#Return") || selector_matches(sel, "#return") ||
                         selector_matches(sel, "sq_button.submit") || selector_matches(sel, "sq_button.accent");
    if (!is_view && !is_btn && !is_special && !is_pressed && !is_latched && !is_return) return;

    char **decls = g_strsplit(body, ";", -1);
    for (int i = 0; decls[i]; i++) {
        char *colon = strchr(decls[i], ':');
        if (!colon) continue;
        *colon = '\0';
        char *prop = g_strstrip(decls[i]);
        char *val = g_strstrip(colon + 1);
        if (!*prop || !*val) continue;

        gboolean is_bg = !g_ascii_strcasecmp(prop, "background") || !g_ascii_strcasecmp(prop, "background-color");
        gboolean is_fg = !g_ascii_strcasecmp(prop, "color");
        gboolean is_font = !g_ascii_strcasecmp(prop, "font-family");

        GdkRGBA parsed;
        if (is_bg && parse_css_color(val, &parsed)) {
            if (is_return) theme.accent = parsed;
            else if (is_pressed) { theme.pressed = parsed; *has_pressed = TRUE; }
            else if (is_latched) { theme.latched = parsed; *has_latched = TRUE; }
            else if (is_special) { theme.special = parsed; *has_special = TRUE; }
            else if (is_btn) theme.key = parsed;
            else if (is_view) theme.bg = parsed;
        } else if (is_fg && is_btn && parse_css_color(val, &parsed)) {
            theme.ink = parsed;
        } else if (is_font && (is_btn || is_view)) {
            parse_font_family(val, theme.font, sizeof theme.font);
        }
    }
    g_strfreev(decls);
}

static void load_colors(const char *override_css)
{
    theme = (Theme){
        .bg = rgba_hex("#1f1f21"),
        .key = rgba_hex("#3c3b40"),
        .special = rgba_hex("#2c2b30"),
        .accent = rgba_hex("#34c67b"),
        .ink = rgba_hex("#f2f3f5"),
    };
    g_strlcpy(theme.font, "Sans", sizeof theme.font);

    gboolean has_special = FALSE, has_pressed = FALSE, has_latched = FALSE;
    char *file = NULL;
    if (override_css) {
        file = g_strdup(override_css);
    } else {
        const char *state = g_getenv("XDG_STATE_HOME");
        file = state && *state
            ? g_build_filename(state, "omamobile", "keyboard.css", NULL)
            : g_build_filename(g_get_home_dir(), ".local", "state", "omamobile", "keyboard.css", NULL);
    }

    char *raw = NULL;
    if (g_file_get_contents(file, &raw, NULL, NULL)) {
        char *css = strip_css_comments(raw);
        char *p = css;
        while (*p) {
            char *open = strchr(p, '{');
            if (!open) break;
            char *close = strchr(open + 1, '}');
            if (!close) break;
            *open = '\0';
            *close = '\0';
            char *sel = g_strstrip(p);
            if (*sel && sel[0] != '@')
                apply_css_rule(sel, open + 1, &has_special, &has_pressed, &has_latched);
            p = close + 1;
        }
        g_free(css);
        // When a custom CSS sets key color without an explicit special role, derive it cleanly.
        if (!override_css && !has_special) has_special = FALSE;
    } else {
        // Fallback reference palette already sets exact special shade.
        has_special = TRUE;
    }
    g_free(raw);
    g_free(file);
    derive_theme_roles(has_special, has_pressed, has_latched);
}

static gboolean reload_css_cb(gpointer data)
{
    css_timer = 0;
    load_colors(NULL);
    if (canvas) gtk_widget_queue_draw(canvas);
    return G_SOURCE_REMOVE;
}

static void on_css_changed(GFileMonitor *monitor, GFile *file, GFile *other,
                           GFileMonitorEvent event, gpointer data)
{
    if (event != G_FILE_MONITOR_EVENT_CHANGED &&
        event != G_FILE_MONITOR_EVENT_CHANGES_DONE_HINT &&
        event != G_FILE_MONITOR_EVENT_CREATED) return;
    if (css_timer) g_source_remove(css_timer);
    css_timer = g_timeout_add(150, reload_css_cb, NULL);
}

static void watch_css(void)
{
    const char *state = g_getenv("XDG_STATE_HOME");
    char *path = state && *state
        ? g_build_filename(state, "omamobile", "keyboard.css", NULL)
        : g_build_filename(g_get_home_dir(), ".local", "state", "omamobile", "keyboard.css", NULL);
    GFile *file = g_file_new_for_path(path);
    g_free(path);
    css_monitor = g_file_monitor_file(file, G_FILE_MONITOR_NONE, NULL, NULL);
    g_object_unref(file);
    if (css_monitor)
        g_signal_connect(css_monitor, "changed", G_CALLBACK(on_css_changed), NULL);
}

static void set_visible(gboolean visible)
{
    if (render_mode || !window) return;
    if (osk_settings && !g_settings_get_boolean(osk_settings, "screen-keyboard-enabled")) visible = FALSE;
    if (visible == gtk_widget_get_visible(window)) return;
    if (visible) gtk_widget_show_all(window);
    else gtk_widget_hide(window);
    if (!osk_bus) return;
    GVariantBuilder changed;
    g_variant_builder_init(&changed, G_VARIANT_TYPE_VARDICT);
    g_variant_builder_add(&changed, "{sv}", "Visible", g_variant_new_boolean(visible));
    g_dbus_connection_emit_signal(osk_bus, NULL, osk_path,
        "org.freedesktop.DBus.Properties", "PropertiesChanged",
        g_variant_new("(sa{sv}as)", osk_name, &changed, NULL), NULL);
}

static void osk_enabled(GSettings *settings, char *key, gpointer data)
{
    set_visible(!hidden && (fixed || manual || active));
}

static void osk_method(GDBusConnection *bus, const char *sender, const char *path,
    const char *interface, const char *method, GVariant *args,
    GDBusMethodInvocation *invocation, gpointer data)
{
    if (!strcmp(interface, paste_interface)) {
        gboolean terminal;
        g_variant_get(args, "(b)", &terminal);
        gboolean accepted = !active || !private_field;
        if (accepted) send_key(KEY_V, ctrl_mask | (terminal ? shift_mask : 0));
        g_dbus_method_invocation_return_value(invocation, g_variant_new("(b)", accepted));
        return;
    }

    gboolean visible;
    g_variant_get(args, "(b)", &visible);
    manual = visible;
    hidden = !visible;
    set_visible(visible);
    g_dbus_method_invocation_return_value(invocation, NULL);
}

static GVariant *osk_property(GDBusConnection *bus, const char *sender, const char *path,
    const char *interface, const char *property, GError **error, gpointer data)
{
    return g_variant_new_boolean(window && gtk_widget_get_visible(window));
}

static void osk_acquired(GDBusConnection *bus, const char *name, gpointer data)
{
    static const GDBusInterfaceVTable methods = { .method_call = osk_method, .get_property = osk_property };
    GDBusNodeInfo *info = g_dbus_node_info_new_for_xml(
        "<node><interface name='sm.puri.OSK0'>"
        "<method name='SetVisible'><arg type='b' direction='in'/></method>"
        "<property name='Visible' type='b' access='read'/>"
        "</interface><interface name='org.tokalot.Keyboard'>"
        "<method name='Paste'><arg type='b' direction='in'/><arg type='b' direction='out'/></method>"
        "</interface></node>", NULL);
    for (unsigned i = 0; info->interfaces[i]; i++) {
        GError *error = NULL;
        if (g_dbus_connection_register_object(bus, osk_path, info->interfaces[i],
                                              &methods, NULL, NULL, &error)) {
            if (i == 0) osk_bus = g_object_ref(bus);
        } else {
            g_printerr("Tokalot Keyboard: %s\n", error->message);
            g_error_free(error);
        }
    }
    g_dbus_node_info_unref(info);
}

static double unit(void)
{
    return canvas ? gtk_widget_get_allocated_width(canvas) / 10.0 : LOGICAL_W / 10.0;
}

static void clear_typed(void)
{
    typed_len = 0;
    typed_buf[0] = '\0';
    typed_last_us = 0;
}

static gboolean typed_fresh(void)
{
    if (typed_len == 0) return FALSE;
    if (g_get_monotonic_time() - typed_last_us > TYPED_TIMEOUT_US) {
        clear_typed();
        return FALSE;
    }
    return TRUE;
}

static void typed_push_char(char c)
{
    if (private_field || !english) {
        clear_typed();
        return;
    }
    gint64 now = g_get_monotonic_time();
    if (typed_len > 0 && now - typed_last_us > TYPED_TIMEOUT_US)
        typed_len = 0;
    if (typed_len < TYPED_MAX) {
        typed_buf[typed_len++] = c;
        typed_buf[typed_len] = '\0';
        typed_last_us = now;
    } else {
        // Too long to track safely for Backspace replacement.
        clear_typed();
    }
}

static void typed_pop_char(void)
{
    if (!typed_fresh()) return;
    typed_buf[--typed_len] = '\0';
    typed_last_us = typed_len ? g_get_monotonic_time() : 0;
}

static void clear_suggestions(void)
{
    suggest_count = 0;
    suggest_is_corr = FALSE;
    suggest_replace_len = 0;
    suggest_cap = FALSE;
    suggest_from_buffer = FALSE;
}

static void update_suggestions(void)
{
    clear_suggestions();
    if (!dictionary || !english || private_field) return;

    // Prefer real surrounding text when the compositor supplies it; never fall
    // through to the local buffer if the cursor is inside a word or selecting.
    if (active && surrounding) {
        if (cursor != anchor || cursor > strlen(surrounding)) return;
        unsigned start = cursor;
        while (start > 0 && g_ascii_isalpha(surrounding[start - 1])) start--;
        unsigned n = cursor - start;
        if (n >= 1 && n <= TYPED_MAX &&
            (!start || g_ascii_isspace(surrounding[start - 1])) &&
            (!surrounding[cursor] || g_ascii_isspace(surrounding[cursor]))) {
            char *word = g_ascii_strdown(surrounding + start, n);
            suggest_count = words_suggest(word, suggest_words, &suggest_is_corr);
            g_free(word);
            if (suggest_count > 0) {
                suggest_replace_len = n;
                suggest_cap = g_ascii_isupper(surrounding[start]);
                suggest_from_buffer = FALSE;
            }
        }
        return;
    }

    // Fallback: local buffer of letters typed since the last word boundary.
    if (typed_fresh()) {
        char *word = g_ascii_strdown(typed_buf, typed_len);
        suggest_count = words_suggest(word, suggest_words, &suggest_is_corr);
        g_free(word);
        if (suggest_count > 0) {
            suggest_replace_len = typed_len;
            suggest_cap = g_ascii_isupper(typed_buf[0]);
            suggest_from_buffer = TRUE;
        }
    }
}

static void cancel_press(void)
{
    if (repeat) g_source_remove(repeat);
    if (long_timer) g_source_remove(long_timer);
    repeat = 0;
    long_timer = 0;
    pressed = -1;
    path_count = 0;
    swipe = mouse_down = long_fired = FALSE;
    finger = NULL;
}

static void reset_input(void)
{
    cancel_press();
    shifted = symbols = control = alt_mod = FALSE;
    term_dragging = term_scrolled = FALSE;
    g_clear_pointer(&surrounding, g_free);
    clear_typed();
    clear_suggestions();
}

static gboolean is_terminal_class(const char *cls)
{
    if (!cls || !*cls) return FALSE;
    static const char *names[] = {
        "foot", "footclient", "alacritty", "kitty", "ghostty", "wezterm", "konsole", NULL
    };
    char *lower = g_ascii_strdown(cls, -1);
    char **parts = g_strsplit_set(lower, ".-_ /:", -1);
    gboolean hit = FALSE;
    for (int i = 0; parts[i] && !hit; i++) {
        if (!*parts[i]) continue;
        for (int j = 0; names[j]; j++) {
            if (!strcmp(parts[i], names[j])) {
                hit = TRUE;
                break;
            }
        }
    }
    g_strfreev(parts);
    g_free(lower);
    return hit;
}

static void term_probe_done(GObject *object, GAsyncResult *result, gpointer data)
{
    term_probe_busy = FALSE;
    unsigned gen = GPOINTER_TO_UINT(data);
    char *out = NULL;
    GSubprocess *proc = G_SUBPROCESS(object);
    if (gen == focus_gen &&
        g_subprocess_communicate_utf8_finish(proc, result, &out, NULL, NULL) &&
        g_subprocess_get_successful(proc) && out) {
        const char *k = strstr(out, "\"class\"");
        const char *colon = k ? strchr(k + 7, ':') : NULL;
        const char *q1 = colon ? strchr(colon + 1, '"') : NULL;
        const char *q2 = q1 ? strchr(q1 + 1, '"') : NULL;
        if (q1 && q2 && q2 > q1 + 1) {
            char *cls = g_strndup(q1 + 1, (gsize)(q2 - q1 - 1));
            if (is_terminal_class(cls) && active && !private_field) {
                probed_terminal = TRUE;
                terminal_field = TRUE;
                no_auto_field = TRUE;
                if (!grid_manual) utility_bar = TRUE;
                if (canvas) gtk_widget_queue_draw(canvas);
            }
            g_free(cls);
        }
    }
    g_free(out);
}

static void probe_terminal_once(void)
{
    if (render_mode || term_probe_busy || terminal_field || private_field || !active) return;
    if (!g_getenv("HYPRLAND_INSTANCE_SIGNATURE")) return;
    GError *err = NULL;
    GSubprocess *proc = g_subprocess_new(G_SUBPROCESS_FLAGS_STDOUT_PIPE | G_SUBPROCESS_FLAGS_STDERR_SILENCE,
                                         &err, "hyprctl", "activewindow", "-j", NULL);
    if (!proc) { g_clear_error(&err); return; }
    term_probe_busy = TRUE;
    g_subprocess_communicate_utf8_async(proc, NULL, NULL, term_probe_done, GUINT_TO_POINTER(focus_gen));
    g_object_unref(proc);
}

static void im_activate(void *data, struct zwp_input_method_v2 *obj)
{
    focus_gen++;
    pending_active = TRUE;
    pending_plain = TRUE;
    pending_private = FALSE;
    pending_terminal = FALSE;
    pending_no_auto = FALSE;
    probed_terminal = FALSE;
    grid_manual = FALSE;
    hidden = manual = FALSE;
    reset_input();
    g_clear_pointer(&pending_text, g_free);
}

static void im_deactivate(void *data, struct zwp_input_method_v2 *obj)
{
    focus_gen++;
    pending_active = FALSE;
    probed_terminal = FALSE;
    manual = FALSE;
    reset_input();
    g_clear_pointer(&pending_text, g_free);
}

static void im_text(void *data, struct zwp_input_method_v2 *obj,
                    const char *text, uint32_t at, uint32_t selection)
{
    g_free(pending_text);
    pending_text = g_strdup(text);
    pending_cursor = at;
    pending_anchor = selection;
}

static void im_cause(void *data, struct zwp_input_method_v2 *obj, uint32_t cause) {}

static void im_content(void *data, struct zwp_input_method_v2 *obj,
                       uint32_t hint, uint32_t purpose)
{
    // text-input-v3: url=5, email=6, password=8, pin=9, terminal=13.
    pending_private = (hint & (0x40 | 0x80)) || purpose == 8 || purpose == 9;
    pending_terminal = !pending_private && purpose == 13;
    pending_no_auto = pending_private || pending_terminal || purpose == 5 || purpose == 6;
    pending_plain = !pending_private && (purpose <= 1 || purpose == 7);
}

static void im_done(void *data, struct zwp_input_method_v2 *obj)
{
    serial++;
    gboolean was_terminal = terminal_field;
    active = pending_active;
    plain = pending_plain;
    private_field = pending_private;
    terminal_field = !private_field && (pending_terminal || probed_terminal);
    no_auto_field = pending_no_auto || terminal_field;
    if (terminal_field != was_terminal && !grid_manual) utility_bar = terminal_field;
    if (private_field) {
        g_clear_pointer(&pending_text, g_free);
        g_clear_pointer(&surrounding, g_free);
        clear_typed();
        clear_suggestions();
    } else if (pending_text) {
        g_free(surrounding);
        surrounding = g_steal_pointer(&pending_text);
        cursor = pending_cursor;
        anchor = pending_anchor;
        update_suggestions();
    } else {
        g_clear_pointer(&surrounding, g_free);
        update_suggestions();
    }
    if (active && !private_field && !terminal_field && !was_terminal)
        probe_terminal_once();
    set_visible(!hidden && (fixed || manual || active));
    if (canvas) gtk_widget_queue_draw(canvas);
}

static void im_unavailable(void *data, struct zwp_input_method_v2 *obj)
{
    g_printerr("Tokalot Keyboard: another input method owns this seat.\n");
    exit(1);
}

static const struct zwp_input_method_v2_listener im_listener = {
    im_activate, im_deactivate, im_text, im_cause, im_content, im_done, im_unavailable
};

static void global(void *data, struct wl_registry *registry, uint32_t name,
                   const char *interface, uint32_t version)
{
    if (!seat && !strcmp(interface, wl_seat_interface.name))
        seat = wl_registry_bind(registry, name, &wl_seat_interface, 1);
    if (!strcmp(interface, zwp_input_method_manager_v2_interface.name))
        im_manager = wl_registry_bind(registry, name, &zwp_input_method_manager_v2_interface, 1);
    if (!strcmp(interface, zwp_virtual_keyboard_manager_v1_interface.name))
        vk_manager = wl_registry_bind(registry, name, &zwp_virtual_keyboard_manager_v1_interface, 1);
}

static void global_remove(void *data, struct wl_registry *registry, uint32_t name) {}
static const struct wl_registry_listener globals = { global, global_remove };

static gboolean load_map(const char *layout, const char *variant)
{
    struct xkb_rule_names names = { .layout = layout, .variant = variant };
    struct xkb_keymap *next = xkb_keymap_new_from_names(xkb, &names, XKB_KEYMAP_COMPILE_NO_FLAGS);
    if (!next) return FALSE;
    if (vk) {
        char *text = xkb_keymap_get_as_string(next, XKB_KEYMAP_FORMAT_TEXT_V1);
        size_t size = strlen(text) + 1;
        int fd = memfd_create("tokalot-keymap", MFD_CLOEXEC);
        gboolean ok = fd >= 0 && write(fd, text, size) == (ssize_t)size;
        if (ok) zwp_virtual_keyboard_v1_keymap(vk, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, fd, size);
        if (fd >= 0) close(fd);
        free(text);
        if (!ok) {
            xkb_keymap_unref(next);
            return FALSE;
        }
    }
    xkb_keymap_unref(map);
    map = next;
    shift_mask = 1u << xkb_keymap_mod_get_index(map, XKB_MOD_NAME_SHIFT);
    ctrl_mask = 1u << xkb_keymap_mod_get_index(map, XKB_MOD_NAME_CTRL);
    alt_mask = 1u << xkb_keymap_mod_get_index(map, XKB_MOD_NAME_ALT);
    return TRUE;
}

static void select_layout(GSettings *settings, char *key, void *data)
{
    const char *layout = "us";
    const char *kind, *name;
    GVariant *value = settings ? g_settings_get_value(settings, "sources") : NULL;
    if (value && g_variant_n_children(value)) {
        g_variant_get_child(value, 0, "(&s&s)", &kind, &name);
        if (!strcmp(kind, "xkb")) layout = name;
    }
    char **parts = g_strsplit(layout, "+", 2);
    reset_input();
    english = !strcmp(parts[0], "us") && !parts[1];
    if (!load_map(parts[0], parts[1])) {
        english = TRUE;
        if (!load_map("us", NULL)) exit(1);
    }
    g_strfreev(parts);
    if (value) g_variant_unref(value);
    if (canvas) gtk_widget_queue_draw(canvas);
}

static const char *hint_for_letter(char lower)
{
    switch (lower) {
    case 'a': return "@";
    case 's': return "#";
    case 'd': return "$";
    case 'f': return "_";
    case 'g': return "&";
    case 'h': return "-";
    case 'j': return "+";
    case 'k': return "(";
    case 'l': return ")";
    case 'z': return "*";
    case 'x': return "\"";
    case 'c': return "'";
    case 'v': return ":";
    case 'b': return ";";
    case 'n': return "!";
    case 'm': return "?";
    default: return NULL;
    }
}

static void add_key(Key k)
{
    if (key_count >= MAX_KEYS) return;
    keys[key_count++] = k;
}

static void add_char_key(double y, double h, double x, double width, const char *name,
                         unsigned level, gboolean allow_hint, double canvas_w)
{
    xkb_keycode_t code = xkb_keymap_key_by_name(map, name);
    const xkb_keysym_t *syms;
    if (code == XKB_KEYCODE_INVALID) return;
    int n = xkb_keymap_key_get_syms_by_level(map, code, 0, level, &syms);
    if (!n) n = xkb_keymap_key_get_syms_by_level(map, code, 0, 0, &syms);
    char label[32];
    if (n <= 0 || xkb_keysym_to_utf8(syms[0], label, sizeof label) <= 0) return;

    Key k = {
        .x = x,
        .width = width,
        .y = y,
        .height = h,
        .code = code - 8,
        .role = ROLE_NORMAL,
        .level = level,
    };
    g_strlcpy(k.label, label, sizeof k.label);

    char c = g_ascii_tolower(label[0]);
    if (allow_hint && english && !symbols && label[1] == '\0') {
        const char *hint = hint_for_letter(c);
        if (hint) g_strlcpy(k.hint, hint, sizeof k.hint);
    }
    if (english && !symbols && label[1] == '\0' && c >= 'a' && c <= 'z') {
        double u = canvas_w / 10.0;
        centers[c - 'a'] = (Point){ (float)(x + width * 0.5), (float)((y + h * 0.5) / u) };
    }
    add_key(k);
}

static void start_watch(void);
static void set_dict_state(unsigned next, const char *text);

static char *show_sock_path(void)
{
    const char *custom = g_getenv("TOKALOT_DATA");
    if (custom && *custom) return g_build_filename(custom, "show.sock", NULL);
    return g_build_filename(g_get_user_config_dir(), "Tokalot", "show.sock", NULL);
}

static gboolean send_sock_command(const char *cmd)
{
    char *path = show_sock_path();
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) { g_free(path); return FALSE; }
    struct sockaddr_un addr = { .sun_family = AF_UNIX };
    if (strlen(path) >= sizeof addr.sun_path) { close(fd); g_free(path); return FALSE; }
    strcpy(addr.sun_path, path);
    g_free(path);
    int rc = connect(fd, (struct sockaddr *)&addr, sizeof addr);
    if (rc < 0) {
        if (errno != EINPROGRESS) { close(fd); return FALSE; }
        struct pollfd pfd = { .fd = fd, .events = POLLOUT };
        if (poll(&pfd, 1, 150) <= 0) { close(fd); return FALSE; }
        int err = 0;
        socklen_t len = sizeof err;
        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &err, &len) < 0 || err != 0) { close(fd); return FALSE; }
    }
    char line[64];
    int total = g_snprintf(line, sizeof line, "%s\n", cmd);
    int sent = 0;
    while (sent < total) {
        ssize_t n = write(fd, line + sent, (size_t)(total - sent));
        if (n > 0) { sent += (int)n; continue; }
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            struct pollfd pfd = { .fd = fd, .events = POLLOUT };
            if (poll(&pfd, 1, 150) > 0) continue;
        }
        break;
    }
    shutdown(fd, SHUT_WR);
    close(fd);
    return sent == total;
}

static gboolean anim_tick(gpointer data)
{
    if (dict_state != DICT_STARTING && dict_state != DICT_LISTENING && dict_state != DICT_WORKING) {
        anim_timer = 0;
        return G_SOURCE_REMOVE;
    }
    anim_phase += 0.22;
    if (canvas) gtk_widget_queue_draw(canvas);
    return G_SOURCE_CONTINUE;
}

static void sync_anim_timer(void)
{
    gboolean want = (dict_state == DICT_STARTING || dict_state == DICT_LISTENING || dict_state == DICT_WORKING);
    if (want && !anim_timer && !render_mode)
        anim_timer = g_timeout_add(66, anim_tick, NULL);
    else if (!want && anim_timer) {
        g_source_remove(anim_timer);
        anim_timer = 0;
    }
}

static gboolean clear_say_cb(gpointer data)
{
    say_timer = 0;
    if (dict_state == DICT_SAY) set_dict_state(DICT_IDLE, NULL);
    return G_SOURCE_REMOVE;
}

static void set_dict_state(unsigned next, const char *text)
{
    if (say_timer) {
        g_source_remove(say_timer);
        say_timer = 0;
    }
    if (next == DICT_IDLE) {
        cancel_pending = FALSE;
        dict_level = 0;
        memset(level_hist, 0, sizeof level_hist);
    }
    dict_state = next;
    if (text && *text) g_strlcpy(dict_text, text, sizeof dict_text);
    else dict_text[0] = '\0';
    if (next == DICT_SAY && !render_mode)
        say_timer = g_timeout_add(3000, clear_say_cb, NULL);
    sync_anim_timer();
    if (canvas) gtk_widget_queue_draw(canvas);
}

static void push_level(double lvl)
{
    // Match Pill.cs Bars.Render: sqrt(clamp(level * 6, 0, 1))
    lvl = sqrt(MAX(0.0, MIN(1.0, lvl * 6.0)));
    dict_level = lvl;
    for (int i = 0; i < LEVEL_BARS - 1; i++) level_hist[i] = level_hist[i + 1];
    level_hist[LEVEL_BARS - 1] = lvl;
}

static void handle_watch_line(char *line)
{
    g_strchomp(line);
    if (!*line) return;
    if (!strcmp(line, "idle")) {
        if (dict_state != DICT_SAY) set_dict_state(DICT_IDLE, NULL);
    } else if (!strcmp(line, "starting")) {
        if (cancel_pending) {
            cancel_pending = FALSE;
            send_sock_command("cancel");
            set_dict_state(DICT_IDLE, NULL);
        } else {
            set_dict_state(DICT_STARTING, "Starting…");
        }
    } else if (g_str_has_prefix(line, "listening")) {
        if (cancel_pending) {
            cancel_pending = FALSE;
            send_sock_command("cancel");
            set_dict_state(DICT_IDLE, NULL);
            return;
        }
        double lvl = 0;
        const char *sp = strchr(line, ' ');
        if (sp) lvl = g_ascii_strtod(sp + 1, NULL);
        push_level(lvl);
        if (dict_state != DICT_LISTENING) set_dict_state(DICT_LISTENING, "Listening");
        else if (canvas) gtk_widget_queue_draw(canvas);
    } else if (!strcmp(line, "working")) {
        set_dict_state(DICT_WORKING, "Writing…");
    } else if (g_str_has_prefix(line, "say ")) {
        set_dict_state(DICT_SAY, line + 4);
    }
}

static void drop_watch(gboolean schedule_retry);

static gboolean retry_watch_cb(gpointer data)
{
    watch_retry_timer = 0;
    start_watch();
    return G_SOURCE_REMOVE;
}

static void drop_watch(gboolean schedule_retry)
{
    watch_connected = FALSE;
    watch_buf_len = 0;
    if (watch_source) { g_source_remove(watch_source); watch_source = 0; }
    if (watch_chan) { g_io_channel_unref(watch_chan); watch_chan = NULL; }
    if (dict_state == DICT_LISTENING || dict_state == DICT_WORKING ||
        (dict_state == DICT_STARTING && !mic_busy))
        set_dict_state(DICT_IDLE, NULL);
    if (schedule_retry && !watch_retry_timer && !render_mode) {
        watch_retry_timer = g_timeout_add(watch_backoff_ms, retry_watch_cb, NULL);
        watch_backoff_ms = MIN(5000, watch_backoff_ms + 800);
    }
}

static gboolean on_watch_io(GIOChannel *chan, GIOCondition cond, gpointer data)
{
    if (cond & (G_IO_HUP | G_IO_ERR | G_IO_NVAL)) {
        drop_watch(TRUE);
        return G_SOURCE_REMOVE;
    }
    int fd = g_io_channel_unix_get_fd(chan);
    while (1) {
        if (watch_buf_len >= sizeof watch_buf - 1) watch_buf_len = 0;
        ssize_t n = read(fd, watch_buf + watch_buf_len, sizeof watch_buf - 1 - watch_buf_len);
        if (n < 0) {
            if (errno == EAGAIN || errno == EWOULDBLOCK) return G_SOURCE_CONTINUE;
            drop_watch(TRUE);
            return G_SOURCE_REMOVE;
        }
        if (n == 0) {
            drop_watch(TRUE);
            return G_SOURCE_REMOVE;
        }
        watch_buf_len += (size_t)n;
        watch_buf[watch_buf_len] = '\0';
        char *start = watch_buf;
        char *nl;
        while ((nl = strchr(start, '\n')) != NULL) {
            *nl = '\0';
            handle_watch_line(start);
            start = nl + 1;
        }
        size_t rem = strlen(start);
        if (start != watch_buf && rem > 0) memmove(watch_buf, start, rem);
        watch_buf_len = rem;
    }
}

static void start_watch(void)
{
    if (render_mode || watch_chan) return;
    char *path = show_sock_path();
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) { g_free(path); drop_watch(TRUE); return; }
    struct sockaddr_un addr = { .sun_family = AF_UNIX };
    if (strlen(path) >= sizeof addr.sun_path) { close(fd); g_free(path); drop_watch(TRUE); return; }
    strcpy(addr.sun_path, path);
    g_free(path);
    int rc = connect(fd, (struct sockaddr *)&addr, sizeof addr);
    if (rc < 0 && errno != EINPROGRESS) {
        close(fd);
        if (!watch_retry_timer) {
            watch_retry_timer = g_timeout_add(watch_backoff_ms, retry_watch_cb, NULL);
            watch_backoff_ms = MIN(5000, watch_backoff_ms + 800);
        }
        return;
    }
    const char req[] = "watch\n";
    ssize_t w = write(fd, req, sizeof req - 1);
    if (w < 0 && errno != EAGAIN && errno != EWOULDBLOCK) {
        close(fd);
        if (!watch_retry_timer) {
            watch_retry_timer = g_timeout_add(watch_backoff_ms, retry_watch_cb, NULL);
            watch_backoff_ms = MIN(5000, watch_backoff_ms + 800);
        }
        return;
    }
    watch_connected = TRUE;
    watch_backoff_ms = 1200;
    watch_chan = g_io_channel_unix_new(fd);
    g_io_channel_set_close_on_unref(watch_chan, TRUE);
    g_io_channel_set_encoding(watch_chan, NULL, NULL);
    watch_source = g_io_add_watch(watch_chan, G_IO_IN | G_IO_HUP | G_IO_ERR | G_IO_NVAL, on_watch_io, NULL);
}

static void warm_app_background(void)
{
    if (render_mode || g_getenv("TOKALOT_NO_AUTOSTART")) return;
    const char *helper = g_getenv("TOKALOT_MOBILE_LAUNCHER");
    const char *args[] = { helper ? helper : "tokalot-mobile", "--background", NULL };
    g_spawn_async(NULL, (char **)args, NULL, G_SPAWN_SEARCH_PATH | G_SPAWN_STDOUT_TO_DEV_NULL | G_SPAWN_STDERR_TO_DEV_NULL,
                  NULL, NULL, NULL, NULL);
}

static void layout_keys(double w, double h)
{
    key_count = 0;
    double sx = w / (double)LOGICAL_W;
    double sy = h / (double)LOGICAL_H;

    // Band 0: top strip (48 dp) - becomes full dictation bar while not idle
    double strip_y = 0, strip_h = 48 * sy;
    if (dict_state == DICT_SAY) {
        add_key((Key){ .x = 8 * sx, .width = (LOGICAL_W - 16) * sx, .y = strip_y + 4 * sy, .height = 40 * sy,
                       .action = DISMISS_SAY, .role = ROLE_SUGGEST, .raw_px = TRUE });
    } else if (dict_state == DICT_STARTING || dict_state == DICT_LISTENING || dict_state == DICT_WORKING) {
        double mic_d = 38 * MIN(sx, sy);
        add_key((Key){ .x = 6 * sx, .width = 38 * sx, .y = strip_y + 5 * sy, .height = 38 * sy,
                       .action = MIC_CANCEL, .role = ROLE_STRIP_ICON, .icon = ICON_CLOSE, .raw_px = TRUE });
        add_key((Key){ .x = 334 * sx - mic_d * 0.5, .width = mic_d, .y = strip_y + (strip_h - mic_d) * 0.5,
                       .height = mic_d, .action = MIC, .role = ROLE_MIC_DISC,
                       .icon = (dict_state == DICT_LISTENING) ? ICON_CHECK : ICON_MIC,
                       .raw_px = TRUE, .latched = TRUE });
    } else {
        add_key((Key){ .x = 4 * sx, .width = 36 * sx, .y = strip_y + 5 * sy, .height = 38 * sy,
                       .action = GRID, .role = ROLE_STRIP_ICON, .icon = ICON_GRID,
                       .raw_px = TRUE, .latched = utility_bar });
        add_key((Key){ .x = 44 * sx, .width = 36 * sx, .y = strip_y + 5 * sy, .height = 38 * sy,
                       .action = PASTE, .role = ROLE_STRIP_ICON, .icon = ICON_CLIPBOARD,
                       .raw_px = TRUE, .disabled = private_field });

        double mid_l = 84 * sx, mid_r = 308 * sx, mid_w = mid_r - mid_l;
        gboolean show_term = utility_bar && (grid_manual || suggest_count == 0);
        if (show_term) {
                static const struct {
                    const char *label;
                    unsigned action, code, level;
                    double width_dp;
                } term_keys[] = {
                    { "Esc",  ESC,       KEY_ESC,       0, 42 },
                    { "Tab",  TAB,       KEY_TAB,       0, 42 },
                    { "Ctrl", CTRL,      0,             0, 44 },
                    { "Alt",  ALT,       0,             0, 38 },
                    { "←",    LEFT,      KEY_LEFT,      0, 34 },
                    { "↑",    UP,        KEY_UP,        0, 34 },
                    { "↓",    DOWN,      KEY_DOWN,      0, 34 },
                    { "→",    RIGHT,     KEY_RIGHT,     0, 34 },
                    { "|",    SYM_PIPE,  KEY_BACKSLASH, 1, 34 },
                    { "/",    SYM_SLASH, KEY_SLASH,     0, 34 },
                    { "-",    SYM_MINUS, KEY_MINUS,     0, 34 },
                    { "~",    SYM_TILDE, KEY_GRAVE,     1, 34 },
                };
                double gap = 3.0 * sx;
                double total_w = 0;
                for (unsigned i = 0; i < G_N_ELEMENTS(term_keys); i++)
                    total_w += term_keys[i].width_dp * sx + gap;
                double max_scroll = MAX(0.0, total_w - mid_w);
                if (term_scroll < 0) term_scroll = 0;
                if (term_scroll > max_scroll) term_scroll = max_scroll;
                double tx = mid_l - term_scroll;
                for (unsigned i = 0; i < G_N_ELEMENTS(term_keys); i++) {
                    double bw = term_keys[i].width_dp * sx;
                    Key k = {
                        .x = tx,
                        .width = bw,
                        .y = strip_y + 8 * sy,
                        .height = 32 * sy,
                        .code = term_keys[i].code,
                        .action = term_keys[i].action,
                        .role = ROLE_STRIP_KEY,
                        .level = term_keys[i].level,
                        .raw_px = TRUE,
                        .latched = (term_keys[i].action == CTRL && control) ||
                                   (term_keys[i].action == ALT && alt_mod),
                    };
                    g_strlcpy(k.label, term_keys[i].label, sizeof k.label);
                    add_key(k);
                    tx += bw + gap;
                }
        } else if (suggest_count > 0) {
            double slot_w = mid_w / 3.0;
            for (unsigned i = 0; i < suggest_count && i < 3; i++) {
                Key k = {
                    .x = mid_l + i * slot_w,
                    .width = slot_w,
                    .y = strip_y + 4 * sy,
                    .height = 40 * sy,
                    .action = SUGGEST0 + i,
                    .role = ROLE_SUGGEST,
                    .raw_px = TRUE,
                    .bold = (i == 0 && suggest_is_corr),
                };
                g_strlcpy(k.label, suggest_words[i], sizeof k.label);
                if (suggest_cap) k.label[0] = g_ascii_toupper(k.label[0]);
                add_key(k);
            }
        }

        // Circular waveform Mic button on right
        double mic_d = 38 * MIN(sx, sy);
        add_key((Key){ .x = 334 * sx - mic_d * 0.5, .width = mic_d, .y = strip_y + (strip_h - mic_d) * 0.5,
                       .height = mic_d, .action = MIC, .role = ROLE_MIC_DISC, .icon = ICON_MIC,
                       .raw_px = TRUE, .latched = mic_busy, .disabled = private_field });
    }

    // Row vertical positions (matching 1080x1018 reference proportions, without system home pill)
    double y_num = 50 * sy, h_num = 40 * sy;
    double y_q = 97 * sy, h_q = 43 * sy;
    double y_a = 147 * sy, h_a = 43 * sy;
    double y_z = 197 * sy, h_z = 43 * sy;
    double y_bot = 247 * sy, h_bot = 46 * sy;
    double y_foot = 294 * sy, h_foot = 22 * sy;

    // Band 1: number row (1..0; shifted symbols in symbols mode)
    for (unsigned i = 0; i < 10; i++) {
        char name[8];
        g_snprintf(name, sizeof name, "AE%02u", i + 1);
        add_char_key(y_num, h_num, i, 1.0, name, symbols ? 1 : 0, FALSE, w);
    }

    // Bands 2-4: QWERTY / ASDF / ZXCV (or symbols)
    const double row_y[3] = { y_q, y_a, y_z };
    const double row_h[3] = { h_q, h_a, h_z };
    const char *rows[] = { "AD", "AC", "AB" };
    const char *symbol_rows[] = { "AE", "AD", "AB" };
    for (unsigned r = 0; r < 3; r++) {
        unsigned length = r == 0 ? 10 : (r == 1 ? 9 : 7);
        if (!english && !symbols && r < 2) length += 2;
        double step = MIN(1.0, 10.0 / length);
        double inset = (10.0 - length * step) / 2.0;
        for (unsigned i = 0; i < length; i++) {
            double x = i * step + inset;
            if (symbols) {
                if (r == 0) {
                    char name[8];
                    g_snprintf(name, sizeof name, "%s%02u", symbol_rows[r], i + 1);
                    add_char_key(row_y[r], row_h[r], x, step, name, 0, FALSE, w);
                } else if (r == 1) {
                    static const struct { const char *name; unsigned lvl; } sym_r1[9] = {
                        { "AE11", 0 }, { "AE12", 0 }, { "AD11", 0 }, { "AD12", 0 },
                        { "AD11", 1 }, { "AD12", 1 }, { "AC10", 0 }, { "AC10", 1 }, { "AC11", 0 },
                    };
                    add_char_key(row_y[r], row_h[r], x, step, sym_r1[i].name, sym_r1[i].lvl, FALSE, w);
                } else {
                    static const struct { const char *name; unsigned lvl; } sym_r2[7] = {
                        { "TLDE", 1 }, { "TLDE", 0 }, { "BKSL", 0 }, { "BKSL", 1 },
                        { "AB08", 1 }, { "AB09", 1 }, { "AB10", 0 },
                    };
                    add_char_key(row_y[r], row_h[r], x, step, sym_r2[i].name, sym_r2[i].lvl, FALSE, w);
                }
            } else {
                char name[8];
                g_snprintf(name, sizeof name, "%s%02u", rows[r], i + 1);
                add_char_key(row_y[r], row_h[r], x, step, name, shifted ? 1 : 0, r >= 1, w);
            }
        }
    }

    // Shift and Backspace (darker special keys with crisp vector icons)
    add_key((Key){ .x = 0, .width = 1.5, .y = y_z, .height = h_z,
                   .action = SHIFT, .role = ROLE_SPECIAL, .icon = ICON_SHIFT, .latched = shifted });
    add_key((Key){ .x = 8.5, .width = 1.5, .y = y_z, .height = h_z,
                   .code = KEY_BACKSPACE, .action = BACK, .role = ROLE_SPECIAL, .icon = ICON_BACK });

    // Band 5: bottom row (?123 pill, comma, wide blank space, period, accent Enter pill)
    Key sym = { .x = 0, .width = 1.5, .y = y_bot, .height = h_bot,
                .action = SYMBOLS, .role = ROLE_PILL_SPECIAL };
    g_strlcpy(sym.label, symbols ? "ABC" : "?123", sizeof sym.label);
    add_key(sym);

    unsigned before_comma = key_count;
    add_char_key(y_bot, h_bot, 1.5, 1.0, "AB08", 0, FALSE, w);
    if (key_count > before_comma) keys[before_comma].role = ROLE_SPECIAL;

    if (has_emoji || render_mode) {
        add_key((Key){ .x = 2.5, .width = 1.0, .y = y_bot, .height = h_bot,
                       .action = EMOJI, .role = ROLE_SPECIAL, .icon = ICON_EMOJI });
        add_key((Key){ .x = 3.5, .width = 4.0, .y = y_bot, .height = h_bot,
                       .code = KEY_SPACE, .action = SPACE, .role = ROLE_NORMAL });
    } else {
        add_key((Key){ .x = 2.5, .width = 5.0, .y = y_bot, .height = h_bot,
                       .code = KEY_SPACE, .action = SPACE, .role = ROLE_NORMAL });
    }

    unsigned before_dot = key_count;
    add_char_key(y_bot, h_bot, 7.5, 1.0, "AB09", 0, FALSE, w);
    if (key_count > before_dot) keys[before_dot].role = ROLE_SPECIAL;

    add_key((Key){ .x = 8.5, .width = 1.5, .y = y_bot, .height = h_bot,
                   .code = KEY_ENTER, .action = ENTER, .role = ROLE_ACCENT_PILL, .icon = ICON_ENTER });

    // Band 6: footer (Hide left, open middle for Omamobile home pill, Globe right)
    add_key((Key){ .x = 6 * sx, .width = 56 * sx, .y = y_foot, .height = h_foot,
                   .action = HIDE, .role = ROLE_FOOTER_ICON, .icon = ICON_HIDE, .raw_px = TRUE });
    if (has_sources || render_mode) {
        add_key((Key){ .x = (360 - 62) * sx, .width = 56 * sx, .y = y_foot, .height = h_foot,
                       .action = LANGUAGE, .role = ROLE_FOOTER_ICON, .icon = ICON_GLOBE, .raw_px = TRUE });
    }
}

static void key_rect(Key k, double w, double *rx, double *ry, double *rw, double *rh)
{
    double sx = w / (double)LOGICAL_W;
    if (k.raw_px) {
        *rx = k.x;
        *ry = k.y;
        *rw = k.width;
        *rh = k.height;
        return;
    }
    double pad_x = 4.6 * sx;
    double gap_x = 4.3 * sx;
    double cell_w = (w - 2 * pad_x + gap_x) / 10.0;
    *rx = pad_x + k.x * cell_w;
    *rw = k.width * cell_w - gap_x;
    *ry = k.y;
    *rh = k.height;
}

static void invalidate_text(void)
{
    // A later app update supplies fresh surrounding text. Never reuse stale offsets.
    g_clear_pointer(&surrounding, g_free);
    clear_suggestions();
}

static void send_key(unsigned code, xkb_mod_mask_t mods)
{
    if (!vk) return;
    invalidate_text();
    uint32_t now = g_get_monotonic_time() / 1000;
    if (mods) zwp_virtual_keyboard_v1_modifiers(vk, mods, 0, 0, 0);
    zwp_virtual_keyboard_v1_key(vk, now, code, WL_KEYBOARD_KEY_STATE_PRESSED);
    zwp_virtual_keyboard_v1_key(vk, now, code, WL_KEYBOARD_KEY_STATE_RELEASED);
    if (mods) zwp_virtual_keyboard_v1_modifiers(vk, 0, 0, 0, 0);
}

static void commit_text(const char *text, unsigned remove)
{
    if (!im) return;
    if (remove) zwp_input_method_v2_delete_surrounding_text(im, remove, 0);
    zwp_input_method_v2_commit_string(im, text);
    zwp_input_method_v2_commit(im, serial);
    invalidate_text();
}

static void emit_utf8(const char *text)
{
    if (active && im) {
        commit_text(text, 0);
        return;
    }
    // Fallback for virtual-keyboard-only apps: find the matching XKB keycode + level.
    gunichar cp = g_utf8_get_char(text);
    xkb_keysym_t want = xkb_utf32_to_keysym(cp);
    if (want == XKB_KEY_NoSymbol) return;
    xkb_keycode_t min_k = xkb_keymap_min_keycode(map), max_k = xkb_keymap_max_keycode(map);
    for (xkb_keycode_t kc = min_k; kc <= max_k; kc++) {
        for (xkb_level_index_t lvl = 0; lvl < 2; lvl++) {
            const xkb_keysym_t *syms;
            int n = xkb_keymap_key_get_syms_by_level(map, kc, 0, lvl, &syms);
            if (n > 0 && syms[0] == want) {
                send_key(kc - 8, lvl ? shift_mask : 0);
                return;
            }
        }
    }
}

static void send_ascii_word(const char *text)
{
    for (const char *c = text; *c; c++) {
        if (*c == ' ') {
            send_key(KEY_SPACE, 0);
            continue;
        }
        for (unsigned i = 0; i < key_count; i++) {
            if (keys[i].action || g_ascii_tolower(keys[i].label[0]) != g_ascii_tolower(*c)) continue;
            send_key(keys[i].code, g_ascii_isupper(*c) ? shift_mask : 0);
            break;
        }
    }
}

static void replace_from_buffer(const char *replacement, unsigned remove_len)
{
    if (remove_len == 0 || remove_len > typed_len) return;
    for (unsigned i = 0; i < remove_len; i++)
        send_key(KEY_BACKSPACE, 0);
    send_ascii_word(replacement);
    clear_typed();
    clear_suggestions();
}

static gboolean correct_space(void)
{
    if (!dictionary || !english || private_field || no_auto_field) return FALSE;

    // 1. Prefer surrounding text when available; never fall through if cursor is mid-word or selecting.
    if (active && surrounding) {
        if (cursor != anchor || cursor > strlen(surrounding)) return FALSE;
        unsigned start = cursor;
        while (start > 0 && g_ascii_isalpha(surrounding[start - 1])) start--;
        unsigned n = cursor - start;
        if (n >= 2 && n <= TYPED_MAX &&
            (!start || g_ascii_isspace(surrounding[start - 1])) &&
            (!surrounding[cursor] || g_ascii_isspace(surrounding[cursor]))) {
            char *word = g_ascii_strdown(surrounding + start, n);
            const char *correction = words_correct(word);
            g_free(word);
            if (!correction) return FALSE;
            char *text = g_strconcat(correction, " ", NULL);
            if (g_ascii_isupper(surrounding[start])) text[0] = g_ascii_toupper(text[0]);
            commit_text(text, n);
            g_free(text);
            clear_typed();
            return TRUE;
        }
        return FALSE;
    }

    // 2. Fallback: local word buffer for apps with no surrounding text (e.g. XWayland).
    if (typed_fresh() && typed_len >= 2) {
        char *word = g_ascii_strdown(typed_buf, typed_len);
        const char *correction = words_correct(word);
        g_free(word);
        if (!correction) return FALSE;
        char *text = g_strconcat(correction, " ", NULL);
        if (g_ascii_isupper(typed_buf[0])) text[0] = g_ascii_toupper(text[0]);
        replace_from_buffer(text, typed_len);
        g_free(text);
        return TRUE;
    }
    return FALSE;
}

static void mic_done(GObject *object, GAsyncResult *result, gpointer data)
{
    GError *error = NULL;
    char *details = NULL;
    GSubprocess *process = G_SUBPROCESS(object);
    if (!g_subprocess_communicate_utf8_finish(process, result, NULL, &details, &error) ||
        !g_subprocess_get_successful(process)) {
        const char *err = (details && *details) ? g_strstrip(details) : "Could not start dictation";
        cancel_pending = FALSE;
        set_dict_state(DICT_SAY, err);
        g_printerr("%s\n", err);
    } else if (cancel_pending) {
        cancel_pending = FALSE;
        send_sock_command("cancel");
        set_dict_state(DICT_IDLE, NULL);
    }
    g_clear_error(&error);
    g_free(details);
    mic_busy = FALSE;
    if (!watch_chan) start_watch();
    if (canvas) gtk_widget_queue_draw(canvas);
}

static void mic(void)
{
    if (active && private_field) return;
    gint64 now = g_get_monotonic_time();
    // Ignore double taps for 600 ms after starting so fast taps don't stop recording.
    if (now < mic_start_lock_until_us) return;
    // Second tap while starting must NOT cancel silently; X sends "cancel".
    if (dict_state == DICT_STARTING) return;

    if (dict_state == DICT_LISTENING) {
        set_dict_state(DICT_WORKING, "Writing…");
        if (send_sock_command("toggle")) return;
    } else if (dict_state == DICT_WORKING) {
        return;
    } else {
        cancel_pending = FALSE;
        mic_start_lock_until_us = now + 600000;
        set_dict_state(DICT_STARTING, "Starting…");
        if (watch_connected && send_sock_command("toggle")) return;
    }

    if (mic_busy) return;
    const char *helper = g_getenv("TOKALOT_MOBILE_LAUNCHER");
    GError *error = NULL;
    GSubprocess *process = g_subprocess_new(G_SUBPROCESS_FLAGS_STDERR_PIPE, &error,
                                            helper ? helper : "tokalot-mobile", "--mic", NULL);
    if (!process) {
        set_dict_state(DICT_SAY, error->message);
        g_error_free(error);
        return;
    }
    mic_busy = TRUE;
    g_subprocess_communicate_utf8_async(process, NULL, NULL, mic_done, NULL);
    g_object_unref(process);
}

static void mic_cancel(void)
{
    if (dict_state == DICT_STARTING && mic_busy) {
        cancel_pending = TRUE;
        send_sock_command("cancel");
        set_dict_state(DICT_IDLE, NULL);
        return;
    }
    cancel_pending = FALSE;
    send_sock_command("cancel");
    set_dict_state(DICT_IDLE, NULL);
}

static void tap(Key key)
{
    switch (key.action) {
    case MIC: mic(); break;
    case MIC_CANCEL: mic_cancel(); break;
    case DISMISS_SAY: set_dict_state(DICT_IDLE, NULL); break;
    case PASTE:
        clear_typed();
        if (!active || !private_field)
            send_key(KEY_V, ctrl_mask | (terminal_field ? shift_mask : 0));
        break;
    case GRID:
        utility_bar = !utility_bar;
        grid_manual = utility_bar;
        break;
    case EMOJI: {
        const char *args[] = { "omarchy-menu-emoji", NULL };
        clear_typed();
        if (has_emoji) g_spawn_async(NULL, (char **)args, NULL, G_SPAWN_SEARCH_PATH, NULL, NULL, NULL, NULL);
        break;
    }
    case LANGUAGE: {
        const char *args[] = { "omarchy-shell", "shell", "call", "omamobile.keyboard", "languages", "", NULL };
        if (sources) g_spawn_async(NULL, (char **)args, NULL, G_SPAWN_SEARCH_PATH, NULL, NULL, NULL, NULL);
        break;
    }
    case HIDE: hidden = TRUE; manual = FALSE; set_visible(FALSE); break;
    case SHIFT: shifted = !shifted; break;
    case SYMBOLS: symbols = !symbols; shifted = FALSE; clear_typed(); break;
    case CTRL: control = !control; clear_typed(); break;
    case ALT: alt_mod = !alt_mod; clear_typed(); break;
    case SUGGEST0:
    case SUGGEST1:
    case SUGGEST2: {
        unsigned idx = key.action - SUGGEST0;
        if (idx < suggest_count && !private_field) {
            char *text = g_strconcat(suggest_words[idx], " ", NULL);
            if (suggest_cap) text[0] = g_ascii_toupper(text[0]);
            if (suggest_from_buffer) {
                replace_from_buffer(text, suggest_replace_len);
            } else if (active) {
                commit_text(text, suggest_replace_len);
                clear_typed();
            }
            g_free(text);
        }
        break;
    }
    case BACK:
        send_key(KEY_BACKSPACE, 0);
        typed_pop_char();
        update_suggestions();
        break;
    default: {
        gboolean is_letter = !key.action && !symbols && !control && !alt_mod &&
                             key.label[0] && key.label[1] == '\0' && g_ascii_isalpha(key.label[0]);
        if (key.action == SPACE) {
            if (control || alt_mod || !correct_space()) {
                send_key(key.code, (control ? ctrl_mask : 0) | (alt_mod ? alt_mask : 0));
                clear_typed();
            }
        } else if (is_letter) {
            char ch = shifted ? g_ascii_toupper(key.label[0]) : g_ascii_tolower(key.label[0]);
            send_key(key.code, shifted ? shift_mask : 0);
            typed_push_char(ch);
            update_suggestions();
        } else {
            xkb_mod_mask_t mods = (control ? ctrl_mask : 0) | (alt_mod ? alt_mask : 0);
            if ((!key.action && (key.level || shifted)) || key.level) mods |= shift_mask;
            send_key(key.code, mods);
            clear_typed();
        }
        shifted = control = alt_mod = FALSE;
        break;
    }
    }
}

static gboolean repeat_back(gpointer data)
{
    if (pressed < 0) { repeat = 0; return G_SOURCE_REMOVE; }
    send_key(KEY_BACKSPACE, 0);
    typed_pop_char();
    update_suggestions();
    if (canvas) gtk_widget_queue_draw(canvas);
    return G_SOURCE_CONTINUE;
}

static gboolean start_repeat(gpointer data)
{
    repeat_back(NULL);
    repeat = g_timeout_add(REPEAT_INTERVAL_MS, repeat_back, NULL);
    return G_SOURCE_REMOVE;
}

static gboolean fire_long_press(gpointer data)
{
    long_timer = 0;
    if (pressed < 0 || swipe || !keys[pressed].hint[0]) return G_SOURCE_REMOVE;
    long_fired = TRUE;
    emit_utf8(keys[pressed].hint);
    clear_typed();
    shifted = control = FALSE;
    if (canvas) gtk_widget_queue_draw(canvas);
    return G_SOURCE_REMOVE;
}

static int at(double x, double y, double w, double h)
{
    double sx = w / (double)LOGICAL_W;
    double sy = h / (double)LOGICAL_H;
    double mid_l = 84 * sx, mid_r = 308 * sx, strip_h = 48 * sy;
    for (unsigned i = 0; i < key_count; i++) {
        double rx, ry, rw, rh;
        key_rect(keys[i], w, &rx, &ry, &rw, &rh);
        if (keys[i].role == ROLE_STRIP_KEY && (x < mid_l || x > mid_r || y > strip_h)) continue;
        if (x >= rx && x < rx + rw && y >= ry && y < ry + rh)
            return i;
    }
    // Generous gap-tolerance fallback: pick the closest key center within the same band.
    int best = -1;
    double best_d = 1e9;
    for (unsigned i = 0; i < key_count; i++) {
        if (keys[i].role == ROLE_STRIP_KEY) continue;
        double rx, ry, rw, rh;
        key_rect(keys[i], w, &rx, &ry, &rw, &rh);
        if (y < ry - 4 || y > ry + rh + 4) continue;
        double cx = rx + rw * 0.5;
        double dx = fabs(x - cx);
        if (dx <= rw * 0.65 && dx < best_d) {
            best_d = dx;
            best = (int)i;
        }
    }
    return best;
}

static void begin(double x, double y)
{
    double w = gtk_widget_get_allocated_width(canvas);
    double h = gtk_widget_get_allocated_height(canvas);
    double sx = w / (double)LOGICAL_W;
    double sy = h / (double)LOGICAL_H;
    layout_keys(w, h);
    term_dragging = term_scrolled = FALSE;
    pressed = at(x, y, w, h);
    if (utility_bar && (grid_manual || suggest_count == 0) &&
        dict_state == DICT_IDLE && y <= 48 * sy && x >= 84 * sx && x <= 308 * sx) {
        term_dragging = TRUE;
        term_drag_x = x;
        term_drag_start = term_scroll;
    }
    if (pressed < 0) return;
    long_fired = FALSE;
    if (keys[pressed].action == BACK) {
        tap(keys[pressed]);
        repeat = g_timeout_add(REPEAT_DELAY_MS, start_repeat, NULL);
    } else if (!keys[pressed].action && keys[pressed].hint[0] && !control) {
        long_timer = g_timeout_add(LONG_PRESS_MS, fire_long_press, NULL);
    }
    path[0] = (Point){ (float)(x / unit()), (float)(y / unit()) };
    path_count = 1;
    gtk_widget_queue_draw(canvas);
}

static void move(double x, double y)
{
    if (term_dragging) {
        double w = gtk_widget_get_allocated_width(canvas);
        double sx = w / (double)LOGICAL_W;
        double dx = x - term_drag_x;
        if (fabs(dx) >= 6 * sx) term_scrolled = TRUE;
        if (term_scrolled) {
            term_scroll = term_drag_start - dx;
            pressed = -1;
            gtk_widget_queue_draw(canvas);
        }
        return;
    }
    if (pressed < 0 || keys[pressed].action || !english || symbols || control || alt_mod ||
        !dictionary || private_field || long_fired) return;
    Point point = { (float)(x / unit()), (float)(y / unit()) };
    Point previous = path[path_count - 1];
    if (hypotf(point.x - previous.x, point.y - previous.y) < .12f) return;
    if (path_count < G_N_ELEMENTS(path)) path[path_count++] = point;
    else path[path_count - 1] = point;
    gboolean started = hypotf(point.x - path[0].x, point.y - path[0].y) >= .65f;
    if (started && long_timer) {
        g_source_remove(long_timer);
        long_timer = 0;
    }
    swipe |= started;
    if (swipe) gtk_widget_queue_draw(canvas);
}

static void end(double x, double y)
{
    double w = gtk_widget_get_allocated_width(canvas);
    double h = gtk_widget_get_allocated_height(canvas);
    move(x, y);
    if (pressed >= 0 && swipe) {
        const char *word = words_swipe(path, path_count, centers);
        if (word) {
            char *text = g_strconcat(word, " ", NULL);
            if (shifted) text[0] = g_ascii_toupper(text[0]);
            if (active && plain) commit_text(text, 0);
            else send_ascii_word(text);
            clear_typed();
            g_free(text);
            shifted = FALSE;
        }
    } else if (pressed >= 0 && !term_scrolled && !long_fired && pressed == at(x, y, w, h) && keys[pressed].action != BACK) {
        tap(keys[pressed]);
    }
    term_dragging = term_scrolled = FALSE;
    cancel_press();
    gtk_widget_queue_draw(canvas);
}

static gboolean touch(GtkWidget *widget, GdkEventTouch *event, gpointer data)
{
    if (event->type == GDK_TOUCH_BEGIN && !finger && !mouse_down) {
        finger = event->sequence;
        begin(event->x, event->y);
    } else if (finger == event->sequence) {
        switch (event->type) {
        case GDK_TOUCH_UPDATE: move(event->x, event->y); break;
        case GDK_TOUCH_END: end(event->x, event->y); break;
        case GDK_TOUCH_CANCEL: cancel_press(); gtk_widget_queue_draw(canvas); break;
        default: break;
        }
    }
    return TRUE;
}

static gboolean mouse(GtkWidget *widget, GdkEventButton *event, gpointer data)
{
    if (finger || gdk_event_get_pointer_emulated((GdkEvent *)event) || event->button != 1) return TRUE;
    if (event->type == GDK_BUTTON_PRESS && !mouse_down) {
        mouse_down = TRUE;
        begin(event->x, event->y);
    } else if (event->type == GDK_BUTTON_RELEASE && mouse_down) end(event->x, event->y);
    return TRUE;
}

static gboolean motion(GtkWidget *widget, GdkEventMotion *event, gpointer data)
{
    if (mouse_down) move(event->x, event->y);
    return TRUE;
}

static void rounded_rect(cairo_t *cr, double x, double y, double w, double h, double r)
{
    r = MIN(r, MIN(w, h) * 0.5);
    if (r < 0.1) {
        cairo_rectangle(cr, x, y, w, h);
        return;
    }
    cairo_new_sub_path(cr);
    cairo_arc(cr, x + w - r, y + r, r, -M_PI * 0.5, 0);
    cairo_arc(cr, x + w - r, y + h - r, r, 0, M_PI * 0.5);
    cairo_arc(cr, x + r, y + h - r, r, M_PI * 0.5, M_PI);
    cairo_arc(cr, x + r, y + r, r, M_PI, M_PI * 1.5);
    cairo_close_path(cr);
}

static void set_color(cairo_t *cr, GdkRGBA c, double alpha_mul)
{
    cairo_set_source_rgba(cr, c.red, c.green, c.blue, c.alpha * alpha_mul);
}

static void draw_raised(cairo_t *cr, double x, double y, double w, double h, double r,
                        GdkRGBA base, gboolean is_pressed, double s)
{
    double dy = is_pressed ? 0.8 * s : 0;
    if (!is_pressed) {
        rounded_rect(cr, x, y + 1.4 * s, w, h, r);
        set_color(cr, theme.shadow, 1.0);
        cairo_fill(cr);
    }
    rounded_rect(cr, x, y + dy, w, h, r);
    cairo_pattern_t *grad = cairo_pattern_create_linear(0, y + dy, 0, y + dy + h);
    GdkRGBA top = mix(base, rgba_hex("#ffffff"), is_pressed ? 0.0 : 0.045);
    GdkRGBA bot = mix(base, rgba_hex("#000000"), is_pressed ? 0.0 : 0.045);
    cairo_pattern_add_color_stop_rgba(grad, 0, top.red, top.green, top.blue, top.alpha);
    cairo_pattern_add_color_stop_rgba(grad, 1, bot.red, bot.green, bot.blue, bot.alpha);
    cairo_set_source(cr, grad);
    cairo_fill_preserve(cr);
    cairo_pattern_destroy(grad);

    if (!is_pressed) {
        cairo_save(cr);
        cairo_clip(cr);
        // Subtle top-edge sheen only (avoids a wireframe border around matte keys).
        double inset = MIN(r, w * 0.25);
        cairo_move_to(cr, x + inset, y + 0.6 * s);
        cairo_line_to(cr, x + w - inset, y + 0.6 * s);
        set_color(cr, theme.highlight, 1.0);
        cairo_set_line_width(cr, 1.0 * s);
        cairo_set_line_cap(cr, CAIRO_LINE_CAP_ROUND);
        cairo_stroke(cr);
        cairo_restore(cr);
    } else {
        cairo_new_path(cr);
    }
}

static void draw_icon(cairo_t *cr, unsigned icon, double cx, double cy, double sz,
                      GdkRGBA color, gboolean filled, double alpha_mul, double s)
{
    cairo_save(cr);
    cairo_set_line_cap(cr, CAIRO_LINE_CAP_ROUND);
    cairo_set_line_join(cr, CAIRO_LINE_JOIN_ROUND);
    double lw = MAX(1.2, 1.65 * s);
    cairo_set_line_width(cr, lw);
    set_color(cr, color, alpha_mul);

    switch (icon) {
    case ICON_GRID: {
        double g = sz * 0.14;
        double b = (sz - g) * 0.5;
        double x0 = cx - sz * 0.5, y0 = cy - sz * 0.5;
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 2; c++) {
                rounded_rect(cr, x0 + c * (b + g), y0 + r * (b + g), b, b, 1.2 * s);
                cairo_fill(cr);
            }
        }
        break;
    }
    case ICON_CLIPBOARD: {
        double bw = sz * 0.72, bh = sz * 0.84;
        double x0 = cx - bw * 0.5, y0 = cy - bh * 0.44;
        rounded_rect(cr, x0, y0, bw, bh, 2.0 * s);
        cairo_stroke(cr);
        double cw = bw * 0.48, ch = bh * 0.22;
        rounded_rect(cr, cx - cw * 0.5, y0 - ch * 0.45, cw, ch, 1.1 * s);
        set_color(cr, theme.bg, 1.0);
        cairo_fill_preserve(cr);
        set_color(cr, color, alpha_mul);
        cairo_stroke(cr);
        break;
    }
    case ICON_EMOJI: {
        double r = sz * 0.45;
        cairo_arc(cr, cx, cy, r, 0, 2 * M_PI);
        cairo_stroke(cr);
        double er = MAX(1.0, sz * 0.068);
        cairo_arc(cr, cx - r * 0.34, cy - r * 0.16, er, 0, 2 * M_PI);
        cairo_fill(cr);
        cairo_arc(cr, cx + r * 0.34, cy - r * 0.16, er, 0, 2 * M_PI);
        cairo_fill(cr);
        cairo_arc(cr, cx, cy + r * 0.04, r * 0.48, M_PI * 0.20, M_PI * 0.80);
        cairo_stroke(cr);
        break;
    }
    case ICON_MIC: {
        // Tokalot 5-bar waveform; 4th bar highlighted in accent when idle (matches reference).
        static const double heights[5] = { 0.34, 0.72, 1.00, 0.66, 0.34 };
        double bw = MAX(1.6, 2.15 * s);
        double gap = (sz * 0.96 - 5 * bw) / 4.0;
        double x0 = cx - (5 * bw + 4 * gap) * 0.5;
        for (int i = 0; i < 5; i++) {
            double bh = sz * 0.86 * heights[i];
            if (filled) set_color(cr, theme.on_accent, alpha_mul);
            else if (i == 3 && alpha_mul > 0.6) set_color(cr, theme.accent, alpha_mul);
            else set_color(cr, color, alpha_mul);
            rounded_rect(cr, x0 + i * (bw + gap), cy - bh * 0.5, bw, bh, bw * 0.5);
            cairo_fill(cr);
        }
        break;
    }
    case ICON_CHECK: {
        double r = sz * 0.42;
        cairo_move_to(cr, cx - r * 0.85, cy + r * 0.05);
        cairo_line_to(cr, cx - r * 0.20, cy + r * 0.68);
        cairo_line_to(cr, cx + r * 0.90, cy - r * 0.58);
        cairo_set_line_width(cr, MAX(1.8, 2.2 * s));
        cairo_stroke(cr);
        break;
    }
    case ICON_CLOSE: {
        double r = sz * 0.34;
        cairo_move_to(cr, cx - r, cy - r);
        cairo_line_to(cr, cx + r, cy + r);
        cairo_move_to(cr, cx + r, cy - r);
        cairo_line_to(cr, cx - r, cy + r);
        cairo_stroke(cr);
        break;
    }
    case ICON_SHIFT: {
        double hw = sz * 0.48, stem = sz * 0.22, top = cy - sz * 0.44, mid = cy + sz * 0.06, bot = cy + sz * 0.42;
        cairo_move_to(cr, cx, top);
        cairo_line_to(cr, cx + hw, mid);
        cairo_line_to(cr, cx + stem, mid);
        cairo_line_to(cr, cx + stem, bot);
        cairo_line_to(cr, cx - stem, bot);
        cairo_line_to(cr, cx - stem, mid);
        cairo_line_to(cr, cx - hw, mid);
        cairo_close_path(cr);
        if (filled) cairo_fill(cr);
        else cairo_stroke(cr);
        break;
    }
    case ICON_BACK: {
        double rw = sz * 0.96, rh = sz * 0.66;
        double x0 = cx - rw * 0.5, y0 = cy - rh * 0.5, tip = x0 + rw * 0.27;
        cairo_move_to(cr, x0, cy);
        cairo_line_to(cr, tip, y0);
        cairo_line_to(cr, x0 + rw, y0);
        cairo_line_to(cr, x0 + rw, y0 + rh);
        cairo_line_to(cr, tip, y0 + rh);
        cairo_close_path(cr);
        cairo_stroke(cr);
        double xc = tip + (x0 + rw - tip) * 0.48, xr = rh * 0.22;
        cairo_move_to(cr, xc - xr, cy - xr);
        cairo_line_to(cr, xc + xr, cy + xr);
        cairo_move_to(cr, xc + xr, cy - xr);
        cairo_line_to(cr, xc - xr, cy + xr);
        cairo_stroke(cr);
        break;
    }
    case ICON_ENTER: {
        double hw = sz * 0.42;
        cairo_move_to(cr, cx - hw, cy);
        cairo_line_to(cr, cx + hw, cy);
        cairo_move_to(cr, cx + hw * 0.20, cy - hw * 0.72);
        cairo_line_to(cr, cx + hw, cy);
        cairo_line_to(cr, cx + hw * 0.20, cy + hw * 0.72);
        cairo_stroke(cr);
        break;
    }
    case ICON_HIDE: {
        double hw = sz * 0.36, hh = sz * 0.20;
        cairo_move_to(cr, cx - hw, cy - hh * 0.7);
        cairo_line_to(cr, cx, cy + hh * 0.9);
        cairo_line_to(cr, cx + hw, cy - hh * 0.7);
        cairo_stroke(cr);
        break;
    }
    case ICON_GLOBE: {
        double r = sz * 0.46;
        cairo_arc(cr, cx, cy, r, 0, 2 * M_PI);
        cairo_stroke(cr);
        cairo_save(cr);
        cairo_translate(cr, cx, cy);
        cairo_scale(cr, 0.48, 1.0);
        cairo_arc(cr, 0, 0, r, 0, 2 * M_PI);
        cairo_restore(cr);
        cairo_stroke(cr);
        cairo_move_to(cr, cx - r, cy);
        cairo_line_to(cr, cx + r, cy);
        cairo_move_to(cr, cx - r * 0.85, cy - r * 0.46);
        cairo_line_to(cr, cx + r * 0.85, cy - r * 0.46);
        cairo_move_to(cr, cx - r * 0.85, cy + r * 0.46);
        cairo_line_to(cr, cx + r * 0.85, cy + r * 0.46);
        cairo_set_line_width(cr, MAX(1.0, lw * 0.78));
        cairo_stroke(cr);
        break;
    }
    default: break;
    }
    cairo_restore(cr);
}

static PangoFontDescription *make_font(double px_size, PangoWeight weight)
{
    PangoFontDescription *font = pango_font_description_new();
    pango_font_description_set_family(font, theme.font);
    pango_font_description_set_weight(font, weight);
    pango_font_description_set_absolute_size(font, px_size * PANGO_SCALE);
    return font;
}

static void draw_centered_text(cairo_t *cr, PangoLayout *text, const char *value,
                               double x, double cy, double max_w, PangoFontDescription *font)
{
    pango_layout_set_font_description(text, font);
    pango_layout_set_width(text, MAX(0, (int)max_w) * PANGO_SCALE);
    pango_layout_set_alignment(text, PANGO_ALIGN_CENTER);
    pango_layout_set_text(text, value, -1);
    int th = 0;
    pango_layout_get_pixel_size(text, NULL, &th);
    cairo_move_to(cr, x, cy - th * 0.5);
    pango_cairo_show_layout(cr, text);
}

static void draw_fitted_text(cairo_t *cr, PangoLayout *text, const char *value,
                             double x, double cy, double max_w,
                             double base_px, double min_px, PangoWeight weight)
{
    PangoFontDescription *font = make_font(base_px, weight);
    pango_layout_set_font_description(text, font);
    pango_layout_set_width(text, -1);
    pango_layout_set_alignment(text, PANGO_ALIGN_LEFT);
    pango_layout_set_text(text, value, -1);
    int tw = 0;
    pango_layout_get_pixel_size(text, &tw, NULL);
    if (tw > max_w && max_w > 0) {
        double px = MAX(min_px, base_px * (max_w / (double)tw) * 0.96);
        pango_font_description_free(font);
        font = make_font(px, weight);
    }
    draw_centered_text(cr, text, value, x, cy, max_w, font);
    pango_font_description_free(font);
}

static void draw_dictation_strip(cairo_t *cr, PangoLayout *text, double w, double h, double s, double sy)
{
    double cy = 24 * sy;
    if (dict_state == DICT_SAY) {
        set_color(cr, theme.ink, 0.96);
        draw_fitted_text(cr, text, dict_text, 12 * s, cy, (LOGICAL_W - 24) * s,
                         13.5 * s, 10.5 * s, PANGO_WEIGHT_NORMAL);
        return;
    }
    if (dict_state == DICT_STARTING) {
        set_color(cr, theme.ink, 0.92);
        draw_fitted_text(cr, text, dict_text[0] ? dict_text : "Starting…",
                         52 * s, cy, (304 - 52) * s, 14.0 * s, 11.0 * s, PANGO_WEIGHT_MEDIUM);
        return;
    }
    if (dict_state == DICT_WORKING) {
        set_color(cr, theme.ink, 0.92);
        draw_fitted_text(cr, text, dict_text[0] ? dict_text : "Writing…",
                         56 * s, cy, 120 * s, 14.0 * s, 11.0 * s, PANGO_WEIGHT_MEDIUM);
        // Gentle moving bar animation
        double bx0 = 186 * s, bw = 3.2 * s, gap = 6.0 * s;
        for (int i = 0; i < 5; i++) {
            double wave = 0.5 + 0.5 * sin(anim_phase * 1.4 - i * 0.85);
            double bh = (6.0 + 11.0 * wave) * sy;
            set_color(cr, theme.accent, 0.45 + 0.55 * wave);
            rounded_rect(cr, bx0 + i * (bw + gap), cy - bh * 0.5, bw, bh, bw * 0.5);
            cairo_fill(cr);
        }
        return;
    }
    if (dict_state == DICT_LISTENING) {
        set_color(cr, theme.ink, 0.95);
        PangoFontDescription *lbl_f = make_font(13.5 * s, PANGO_WEIGHT_MEDIUM);
        pango_layout_set_font_description(text, lbl_f);
        pango_layout_set_width(text, -1);
        pango_layout_set_alignment(text, PANGO_ALIGN_LEFT);
        pango_layout_set_text(text, "Listening", -1);
        int th = 0;
        pango_layout_get_pixel_size(text, NULL, &th);
        cairo_move_to(cr, 52 * s, cy - th * 0.5);
        pango_cairo_show_layout(cr, text);
        pango_font_description_free(lbl_f);

        // Wide live waveform driven by level_hist[LEVEL_BARS]
        double wx0 = 128 * s, wx1 = 300 * s, span = wx1 - wx0;
        double step = span / (double)LEVEL_BARS;
        double bw = MAX(2.0, step * 0.46);
        for (int i = 0; i < LEVEL_BARS; i++) {
            double v = level_hist[i];
            double gentle = 0.08 + 0.06 * sin(anim_phase + i * 0.55);
            double amp = MAX(gentle, MIN(1.0, v));
            double bh = (4.0 + 24.0 * amp) * sy;
            set_color(cr, theme.accent, 0.50 + 0.50 * amp);
            rounded_rect(cr, wx0 + i * step + (step - bw) * 0.5, cy - bh * 0.5, bw, bh, bw * 0.5);
            cairo_fill(cr);
        }
    }
}

static void draw_surface(cairo_t *cr, double w, double h)
{
    double s = w / (double)LOGICAL_W;
    double sy = h / (double)LOGICAL_H;
    layout_keys(w, h);

    set_color(cr, theme.bg, 1.0);
    cairo_paint(cr);

    PangoLayout *text = pango_cairo_create_layout(cr);
    pango_layout_set_ellipsize(text, PANGO_ELLIPSIZE_END);
    PangoFontDescription *font_letter = make_font(21.0 * s, PANGO_WEIGHT_NORMAL);
    PangoFontDescription *font_num = make_font(19.5 * s, PANGO_WEIGHT_NORMAL);
    PangoFontDescription *font_fn = make_font(13.5 * s, PANGO_WEIGHT_MEDIUM);
    PangoFontDescription *font_hint = make_font(9.0 * s, PANGO_WEIGHT_NORMAL);
    PangoFontDescription *font_popup = make_font(27.0 * s, PANGO_WEIGHT_NORMAL);

    // Draw thin vertical dividers between suggestion slots when suggestions are visible.
    if (dict_state == DICT_IDLE && (!utility_bar || (!grid_manual && suggest_count > 0)) && suggest_count > 1) {
        double mid_l = 84 * s, mid_w = (308 - 84) * s, slot_w = mid_w / 3.0;
        set_color(cr, theme.divider, 1.0);
        cairo_set_line_width(cr, MAX(1.0, 0.9 * s));
        for (unsigned i = 1; i < suggest_count && i < 3; i++) {
            double dx = mid_l + i * slot_w;
            cairo_move_to(cr, dx, 15 * sy);
            cairo_line_to(cr, dx, 33 * sy);
            cairo_stroke(cr);
        }
    }

    for (unsigned i = 0; i < key_count; i++) {
        Key k = keys[i];
        double rx, ry, rw, rh;
        key_rect(k, w, &rx, &ry, &rw, &rh);
        gboolean is_pressed = (pressed == (int)i && !swipe && !long_fired);
        double cx = rx + rw * 0.5, cy = ry + rh * 0.5;
        double dy = is_pressed ? 0.8 * s : 0;

        switch (k.role) {
        case ROLE_NORMAL:
            draw_raised(cr, rx, ry, rw, rh, 6.0 * s, is_pressed ? theme.pressed : theme.key, is_pressed, s);
            if (k.action == SPACE && (control || alt_mod)) {
                rounded_rect(cr, cx - 12 * s, cy + dy + rh * 0.28, 24 * s, 2.2 * s, 1.1 * s);
                set_color(cr, theme.accent, 0.9);
                cairo_fill(cr);
            }
            if (k.label[0]) {
                set_color(cr, theme.ink, 1.0);
                PangoFontDescription *f = (k.y < 92 * sy) ? font_num : font_letter;
                draw_centered_text(cr, text, k.label, rx, cy + dy, rw, f);
            }
            if (k.hint[0]) {
                pango_layout_set_font_description(text, font_hint);
                pango_layout_set_width(text, -1);
                pango_layout_set_alignment(text, PANGO_ALIGN_RIGHT);
                pango_layout_set_text(text, k.hint, -1);
                int hw = 0;
                pango_layout_get_pixel_size(text, &hw, NULL);
                set_color(cr, theme.muted, 0.88);
                cairo_move_to(cr, rx + rw - hw - 3.2 * s, ry + dy + 2.0 * sy);
                pango_cairo_show_layout(cr, text);
            }
            break;

        case ROLE_SPECIAL: {
            GdkRGBA bg = is_pressed ? theme.pressed : (k.latched ? theme.latched : theme.special);
            draw_raised(cr, rx, ry, rw, rh, 6.0 * s, bg, is_pressed, s);
            GdkRGBA fg = k.latched ? contrast_fg(bg) : theme.ink;
            if (k.icon) {
                draw_icon(cr, k.icon, cx, cy + dy, 19.0 * s, fg, k.latched, 0.95, s);
                if (k.action == SHIFT && shifted) {
                    rounded_rect(cr, cx - 5 * s, cy + dy + 11.5 * sy, 10 * s, 2.0 * s, 1.0 * s);
                    set_color(cr, fg, 1.0);
                    cairo_fill(cr);
                }
            } else if (k.label[0]) {
                set_color(cr, fg, 1.0);
                draw_centered_text(cr, text, k.label, rx, cy + dy, rw, font_letter);
            }
            break;
        }

        case ROLE_PILL_SPECIAL: {
            GdkRGBA bg = is_pressed ? theme.pressed : (k.latched ? theme.latched : theme.special);
            draw_raised(cr, rx, ry, rw, rh, rh * 0.5, bg, is_pressed, s);
            set_color(cr, theme.ink, 0.96);
            draw_centered_text(cr, text, k.label, rx, cy + dy, rw, font_fn);
            break;
        }

        case ROLE_ACCENT_PILL: {
            GdkRGBA bg = is_pressed ? mix(theme.accent, rgba_hex("#000000"), 0.14) : theme.accent;
            draw_raised(cr, rx, ry, rw, rh, rh * 0.5, bg, is_pressed, s);
            draw_icon(cr, k.icon, cx, cy + dy, 19.5 * s, theme.on_accent, FALSE, 1.0, s);
            break;
        }

        case ROLE_STRIP_ICON:
            if (is_pressed || k.latched) {
                GdkRGBA bg = k.latched ? theme.latched : theme.special;
                rounded_rect(cr, rx + 2 * s, ry + 2 * s, rw - 4 * s, rh - 4 * s, 8 * s);
                set_color(cr, bg, k.latched ? 1.0 : 0.75);
                cairo_fill(cr);
                draw_icon(cr, k.icon, cx, cy, 17.5 * s,
                          k.latched ? contrast_fg(bg) : theme.ink, FALSE, k.disabled ? 0.32 : 0.95, s);
            } else {
                draw_icon(cr, k.icon, cx, cy, 17.5 * s, theme.ink, FALSE, k.disabled ? 0.32 : 0.88, s);
            }
            break;

        case ROLE_STRIP_KEY: {
            cairo_save(cr);
            cairo_rectangle(cr, 84 * s, 0, (308 - 84) * s, 48 * sy);
            cairo_clip(cr);
            GdkRGBA bg = is_pressed ? theme.pressed : (k.latched ? theme.latched : theme.special);
            rounded_rect(cr, rx, ry, rw, rh, rh * 0.45);
            set_color(cr, bg, 1.0);
            cairo_fill(cr);
            set_color(cr, k.latched ? contrast_fg(bg) : theme.ink, 0.98);
            draw_centered_text(cr, text, k.label, rx, cy, rw, font_fn);
            cairo_restore(cr);
            break;
        }

        case ROLE_SUGGEST:
            if (is_pressed) {
                rounded_rect(cr, rx + 2 * s, ry + 3 * s, rw - 4 * s, rh - 6 * s, 6 * s);
                set_color(cr, theme.special, 0.85);
                cairo_fill(cr);
            }
            set_color(cr, theme.ink, k.bold ? 1.0 : 0.86);
            draw_fitted_text(cr, text, k.label, rx + 3 * s, cy, rw - 6 * s,
                             14.0 * s, 10.0 * s,
                             k.bold ? PANGO_WEIGHT_SEMIBOLD : PANGO_WEIGHT_NORMAL);
            break;

        case ROLE_MIC_DISC: {
            double pulse = (dict_state == DICT_STARTING || dict_state == DICT_WORKING)
                         ? (0.76 + 0.24 * (0.5 + 0.5 * sin(anim_phase * 1.6))) : 1.0;
            GdkRGBA disc = k.latched ? theme.accent
                         : (is_pressed ? theme.pressed : theme.special);
            double r = MIN(rw, rh) * 0.5;
            cairo_arc(cr, cx, cy, r, 0, 2 * M_PI);
            set_color(cr, disc, k.disabled ? 0.45 : pulse);
            cairo_fill(cr);
            draw_icon(cr, k.icon ? k.icon : ICON_MIC, cx, cy, r * 1.15,
                      k.latched ? theme.on_accent : theme.ink, k.latched,
                      k.disabled ? 0.30 : 0.95, s);
            break;
        }

        case ROLE_FOOTER_ICON:
            if (is_pressed) {
                rounded_rect(cr, cx - 18 * s, cy - 12 * s, 36 * s, 24 * s, 12 * s);
                set_color(cr, theme.special, 0.8);
                cairo_fill(cr);
            }
            draw_icon(cr, k.icon, cx, cy, 17.0 * s, theme.ink, FALSE, 0.88, s);
            break;
        }
    }

    if (dict_state != DICT_IDLE) {
        draw_dictation_strip(cr, text, w, h, s, sy);
    }

    // Swipe trail
    if (swipe && path_count > 1) {
        double u = w / 10.0;
        set_color(cr, theme.accent, 0.85);
        cairo_set_line_width(cr, 3.6 * s);
        cairo_set_line_cap(cr, CAIRO_LINE_CAP_ROUND);
        cairo_set_line_join(cr, CAIRO_LINE_JOIN_ROUND);
        cairo_move_to(cr, path[0].x * u, path[0].y * u);
        for (unsigned i = 1; i < path_count; i++)
            cairo_line_to(cr, path[i].x * u, path[i].y * u);
        cairo_stroke(cr);
    }

    // Key press popup above character keys
    pango_layout_set_alignment(text, PANGO_ALIGN_CENTER);
    if (pressed >= 0 && !swipe && keys[pressed].role == ROLE_NORMAL && keys[pressed].action == 0) {
        Key k = keys[pressed];
        double rx, ry, rw, rh;
        key_rect(k, w, &rx, &ry, &rw, &rh);
        double pw = MAX(rw * 1.18, 38 * s);
        double ph = rh * 1.18;
        double px = rx + (rw - pw) * 0.5;
        px = MAX(4 * s, MIN(w - pw - 4 * s, px));
        double py = MAX(2 * s, ry - ph - 5 * s);
        rounded_rect(cr, px, py + 2 * s, pw, ph, 9 * s);
        set_color(cr, theme.shadow, 1.0);
        cairo_fill(cr);
        rounded_rect(cr, px, py, pw, ph, 9 * s);
        set_color(cr, theme.popup, 1.0);
        cairo_fill(cr);
        const char *glyph = (long_fired && k.hint[0]) ? k.hint : k.label;
        set_color(cr, theme.ink, 1.0);
        draw_centered_text(cr, text, glyph, px, py + ph * 0.5, pw, font_popup);
    }

    pango_font_description_free(font_letter);
    pango_font_description_free(font_num);
    pango_font_description_free(font_fn);
    pango_font_description_free(font_hint);
    pango_font_description_free(font_popup);
    g_object_unref(text);
}

static gboolean draw(GtkWidget *widget, cairo_t *cr, gpointer data)
{
    double w = gtk_widget_get_allocated_width(widget);
    double h = gtk_widget_get_allocated_height(widget);
    draw_surface(cr, w, h);
    return FALSE;
}

static int render_png(const char *out_path, const char *state, const char *css_path)
{
    render_mode = TRUE;
    xkb = xkb_context_new(XKB_CONTEXT_NO_FLAGS);
    if (!load_map("us", NULL)) {
        g_printerr("Failed to load US XKB keymap\n");
        return 1;
    }
    load_colors(css_path);
    const char *data = g_getenv("TOKALOT_KEYBOARD_DATA");
    dictionary = words_load(data ? data : "/usr/share/tokalot-mobile");

    if (!g_strcmp0(state, "shift")) {
        shifted = TRUE;
    } else if (!g_strcmp0(state, "symbols")) {
        symbols = TRUE;
    } else if (!g_strcmp0(state, "terminal")) {
        utility_bar = TRUE;
        control = TRUE;
    } else if (!g_strcmp0(state, "private")) {
        private_field = TRUE;
    } else if (!g_strcmp0(state, "busy") || !g_strcmp0(state, "listening")) {
        dict_state = DICT_LISTENING;
        g_strlcpy(dict_text, "Listening", sizeof dict_text);
        static const double sample_levels[LEVEL_BARS] = {
            0.12, 0.25, 0.55, 0.35, 0.72, 0.92, 0.48, 0.22, 0.60,
            0.84, 0.66, 0.32, 0.18, 0.45, 0.78, 0.52, 0.28, 0.14
        };
        memcpy(level_hist, sample_levels, sizeof level_hist);
    } else if (!g_strcmp0(state, "starting")) {
        dict_state = DICT_STARTING;
        g_strlcpy(dict_text, "Starting…", sizeof dict_text);
    } else if (!g_strcmp0(state, "working")) {
        dict_state = DICT_WORKING;
        g_strlcpy(dict_text, "Writing…", sizeof dict_text);
        anim_phase = 1.2;
    } else if (!g_strcmp0(state, "say")) {
        dict_state = DICT_SAY;
        g_strlcpy(dict_text, "The mic heard nothing. Check your sound settings.", sizeof dict_text);
    } else if (!g_strcmp0(state, "suggest")) {
        if (dictionary) {
            suggest_count = words_suggest("th", suggest_words, &suggest_is_corr);
            suggest_replace_len = 2;
        }
        if (suggest_count == 0) {
            suggest_words[0] = "the";
            suggest_words[1] = "and";
            suggest_words[2] = "I'm";
            suggest_count = 3;
            suggest_is_corr = TRUE;
        }
    } else if (!g_strcmp0(state, "typo")) {
        if (dictionary) {
            suggest_count = words_suggest("teh", suggest_words, &suggest_is_corr);
            suggest_replace_len = 3;
        }
    }

    int scale = 3;
    int px_w = LOGICAL_W * scale;
    int px_h = LOGICAL_H * scale;
    cairo_surface_t *surface = cairo_image_surface_create(CAIRO_FORMAT_ARGB32, px_w, px_h);
    cairo_t *cr = cairo_create(surface);

    if (!g_strcmp0(state, "popup")) {
        layout_keys(px_w, px_h);
        for (unsigned i = 0; i < key_count; i++) {
            if (!keys[i].action && !strcmp(keys[i].label, "g")) {
                pressed = (int)i;
                break;
            }
        }
    }

    draw_surface(cr, px_w, px_h);
    cairo_status_t status = cairo_surface_write_to_png(surface, out_path);
    cairo_destroy(cr);
    cairo_surface_destroy(surface);
    if (status != CAIRO_STATUS_SUCCESS) {
        g_printerr("Failed to write %s: %s\n", out_path, cairo_status_to_string(status));
        return 1;
    }
    return 0;
}

static int self_test(void)
{
    int failed = 0;
    #define CHECK(cond, msg) do { if (!(cond)) { g_printerr("FAIL: %s\n", msg); failed++; } else g_print("PASS: %s\n", msg); } while (0)

    // 1. Terminal class token matching (rejects substrings inside unrelated app names).
    CHECK(is_terminal_class("foot"), "terminal: foot");
    CHECK(is_terminal_class("org.codeberg.dnkl.foot"), "terminal: org.codeberg.dnkl.foot");
    CHECK(is_terminal_class("Alacritty"), "terminal: Alacritty");
    CHECK(is_terminal_class("com.mitchellh.ghostty"), "terminal: ghostty");
    CHECK(is_terminal_class("org.kde.konsole"), "terminal: konsole");
    CHECK(!is_terminal_class("football"), "non-terminal: football");
    CHECK(!is_terminal_class("hellokitty"), "non-terminal: hellokitty");
    CHECK(!is_terminal_class("chromium"), "non-terminal: chromium");

    // 2. Contrast helper picks readable foregrounds on both light and dark latched pills.
    CHECK(luminance(contrast_fg(rgba_hex("#3b82f6"))) > 0.9, "contrast: white on blue");
    CHECK(luminance(contrast_fg(rgba_hex("#facc15"))) < 0.2, "contrast: dark on yellow");

    // 3. im_done preserves probed_terminal until focus leaves (does not wipe on next update).
    im_activate(NULL, NULL);
    pending_private = FALSE;
    pending_terminal = FALSE;
    probed_terminal = TRUE;
    im_done(NULL, NULL);
    CHECK(terminal_field && no_auto_field && utility_bar, "probed_terminal survives im_done");
    im_activate(NULL, NULL);
    pending_terminal = FALSE;
    im_done(NULL, NULL);
    CHECK(!terminal_field && !no_auto_field, "probed_terminal resets on focus change");

    // 4. Dictionary correction & suggestions when dictionary path is provided.
    const char *data = g_getenv("TOKALOT_KEYBOARD_DATA");
    if (data && words_load(data)) {
        dictionary = TRUE;
        CHECK(!g_strcmp0(words_correct("teh"), "the"), "correct: teh -> the");
        CHECK(!g_strcmp0(words_correct("tset"), "test"), "correct: tset -> test");
        const char *sug[3] = {0};
        gboolean corr = FALSE;
        unsigned n = words_suggest("th", sug, &corr);
        CHECK(n == 3 && !corr && !g_strcmp0(sug[0], "the"), "suggest: th -> 3 words starting with the");
        n = words_suggest("teh", sug, &corr);
        CHECK(n >= 1 && corr && !g_strcmp0(sug[0], "the"), "suggest: teh -> correction the");
    }
    return failed ? 1 : 0;
}

int main(int argc, char **argv)
{
    if (argc == 2 && !strcmp(argv[1], "--self-test")) return self_test();
    if (argc >= 3 && !strcmp(argv[1], "--render")) {
        const char *state = argc >= 4 ? argv[3] : "normal";
        const char *css = NULL;
        for (int i = 4; i + 1 < argc; i++) {
            if (!strcmp(argv[i], "--css")) css = argv[i + 1];
        }
        return render_png(argv[2], state, css);
    }

    if (argc == 2 && !strcmp(argv[1], "--always")) fixed = TRUE;
    else if (argc != 1) {
        g_printerr("Usage: tokalot-keyboard [--always | --self-test | --render <out.png> [state] [--css file]]\n");
        return 2;
    }
    gdk_set_allowed_backends("wayland");
    if (!gtk_init_check(NULL, NULL) || !gtk_layer_is_supported()) {
        g_printerr("Tokalot Keyboard requires a Wayland session with layer-shell.\n");
        return 1;
    }
    struct wl_display *display = gdk_wayland_display_get_wl_display(gdk_display_get_default());
    struct wl_registry *registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &globals, NULL);
    if (wl_display_roundtrip(display) < 0 || !seat || !vk_manager || (!im_manager && !fixed)) {
        g_printerr("Tokalot Keyboard needs a Wayland seat, virtual-keyboard-v1 and input-method-v2.\n");
        return 1;
    }
    vk = zwp_virtual_keyboard_manager_v1_create_virtual_keyboard(vk_manager, seat);
    xkb = xkb_context_new(XKB_CONTEXT_NO_FLAGS);
    load_colors(NULL);
    watch_css();
    char *emoji_prog = g_find_program_in_path("omarchy-menu-emoji");
    has_emoji = emoji_prog != NULL;
    g_free(emoji_prog);
    const char *data = g_getenv("TOKALOT_KEYBOARD_DATA");
    dictionary = words_load(data ? data : "/usr/share/tokalot-mobile");
    if (!dictionary) g_printerr("Tokalot Keyboard: English dictionary unavailable.\n");

    window = gtk_window_new(GTK_WINDOW_TOPLEVEL);
    gtk_layer_init_for_window(GTK_WINDOW(window));
    gtk_layer_set_namespace(GTK_WINDOW(window), "osk");
    gtk_layer_set_layer(GTK_WINDOW(window), GTK_LAYER_SHELL_LAYER_TOP);
    gtk_layer_set_keyboard_mode(GTK_WINDOW(window), GTK_LAYER_SHELL_KEYBOARD_MODE_NONE);
    gtk_layer_set_anchor(GTK_WINDOW(window), GTK_LAYER_SHELL_EDGE_LEFT, TRUE);
    gtk_layer_set_anchor(GTK_WINDOW(window), GTK_LAYER_SHELL_EDGE_RIGHT, TRUE);
    gtk_layer_set_anchor(GTK_WINDOW(window), GTK_LAYER_SHELL_EDGE_BOTTOM, TRUE);
    gtk_layer_auto_exclusive_zone_enable(GTK_WINDOW(window));
    canvas = gtk_drawing_area_new();
    gtk_widget_set_size_request(canvas, 100, LOGICAL_H);
    gtk_widget_add_events(canvas, GDK_TOUCH_MASK | GDK_BUTTON_PRESS_MASK |
        GDK_BUTTON_RELEASE_MASK | GDK_POINTER_MOTION_MASK);
    gtk_container_add(GTK_CONTAINER(window), canvas);
    g_signal_connect(canvas, "draw", G_CALLBACK(draw), NULL);
    g_signal_connect(canvas, "touch-event", G_CALLBACK(touch), NULL);
    g_signal_connect(canvas, "button-press-event", G_CALLBACK(mouse), NULL);
    g_signal_connect(canvas, "button-release-event", G_CALLBACK(mouse), NULL);
    g_signal_connect(canvas, "motion-notify-event", G_CALLBACK(motion), NULL);
    g_signal_connect(window, "destroy", G_CALLBACK(gtk_main_quit), NULL);

    GSettingsSchemaSource *schema_source = g_settings_schema_source_get_default();
    GSettingsSchema *schema = schema_source ? g_settings_schema_source_lookup(schema_source,
        "org.gnome.desktop.input-sources", TRUE) : NULL;
    if (schema) {
        sources = g_settings_new_full(schema, NULL, NULL);
        g_settings_schema_unref(schema);
        has_sources = TRUE;
        g_signal_connect(sources, "changed::sources", G_CALLBACK(select_layout), NULL);
    }
    select_layout(sources, NULL, NULL);
    char *omamobile = g_find_program_in_path("omamobile-osk");
    if (omamobile && schema_source) {
        schema = g_settings_schema_source_lookup(schema_source, "org.gnome.desktop.a11y.applications", TRUE);
        if (schema) {
            osk_settings = g_settings_new_full(schema, NULL, NULL);
            g_settings_schema_unref(schema);
            g_signal_connect(osk_settings, "changed::screen-keyboard-enabled", G_CALLBACK(osk_enabled), NULL);
        }
    }
    g_free(omamobile);
    if (im_manager && !fixed) {
        im = zwp_input_method_manager_v2_get_input_method(im_manager, seat);
        zwp_input_method_v2_add_listener(im, &im_listener, NULL);
    }
    g_bus_own_name(G_BUS_TYPE_SESSION, osk_name, G_BUS_NAME_OWNER_FLAGS_NONE,
                   NULL, osk_acquired, NULL, NULL, NULL);
    warm_app_background();
    start_watch();
    if (fixed) set_visible(TRUE);
    gtk_main();
    return 0;
}
