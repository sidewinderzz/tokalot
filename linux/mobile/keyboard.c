// SPDX-License-Identifier: MIT
#define _GNU_SOURCE
#include <gdk/gdkwayland.h>
#include <gtk/gtk.h>
#include <gtk-layer-shell.h>
#include <linux/input-event-codes.h>
#include <math.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <xkbcommon/xkbcommon.h>
#include "input-method-unstable-v2-client.h"
#include "virtual-keyboard-unstable-v1-client.h"
#include "words.h"

enum { MIC = 1, PASTE, HIDE, LANGUAGE, SHIFT, SYMBOLS, BACK, ENTER, SPACE, TAB, CTRL };
typedef struct {
    double x, width;
    unsigned row, code, action;
    char label[16];
} Key;

static GtkWidget *window, *canvas;
static struct wl_seat *seat;
static struct zwp_input_method_manager_v2 *im_manager;
static struct zwp_virtual_keyboard_manager_v1 *vk_manager;
static struct zwp_virtual_keyboard_v1 *vk;
static struct zwp_input_method_v2 *im;
static struct xkb_context *xkb;
static struct xkb_keymap *map;
static xkb_mod_mask_t shift_mask, ctrl_mask;
static Key keys[60];
static unsigned key_count;
static Point centers[26], path[256];
static unsigned path_count;
static unsigned serial, pending_cursor, pending_anchor, cursor, anchor;
static char *pending_text, *surrounding;
static gboolean pending_active, active, pending_plain, plain, pending_private, private_field;
static gboolean fixed, english, dictionary;
static gboolean hidden, manual, shifted, symbols, control, mic_busy, swipe, mouse_down;
static int pressed = -1;
static guint repeat;
static GdkEventSequence *finger;
static GSettings *sources, *osk_settings;
static GDBusConnection *osk_bus;
static const char osk_name[] = "sm.puri.OSK0";
static const char osk_path[] = "/sm/puri/OSK0";
static const char paste_interface[] = "org.tokalot.Keyboard";

static void send_key(unsigned code, xkb_mod_mask_t mods);

static void set_visible(gboolean visible)
{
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
    return g_variant_new_boolean(gtk_widget_get_visible(window));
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
static char *message;
static GdkRGBA background, key_color, ink, accent;

static double unit(void) { return gtk_widget_get_allocated_width(canvas) / 10.0; }
static double height(void) { return gtk_widget_get_allocated_height(canvas) / 5.0; }

static void cancel_press(void)
{
    if (repeat) g_source_remove(repeat);
    repeat = 0;
    pressed = -1;
    path_count = 0;
    swipe = mouse_down = FALSE;
    finger = NULL;
}

static void reset_input(void)
{
    cancel_press();
    shifted = symbols = control = FALSE;
    g_clear_pointer(&surrounding, g_free);
}

static void im_activate(void *data, struct zwp_input_method_v2 *obj)
{
    pending_active = TRUE;
    pending_plain = TRUE;
    pending_private = FALSE;
    hidden = manual = FALSE;
    reset_input();
    g_clear_pointer(&pending_text, g_free);
}

static void im_deactivate(void *data, struct zwp_input_method_v2 *obj)
{
    pending_active = FALSE;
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
    // text-input-v3: normal, alpha or name input only, and never a private field.
    pending_private = (hint & (0x40 | 0x80)) || purpose == 8 || purpose == 9;
    pending_plain = !pending_private && (purpose <= 1 || purpose == 7);
}

static void im_done(void *data, struct zwp_input_method_v2 *obj)
{
    serial++;
    active = pending_active;
    plain = pending_plain;
    private_field = pending_private;
    if (!plain) {
        g_clear_pointer(&pending_text, g_free);
        g_clear_pointer(&surrounding, g_free);
    } else if (pending_text) {
        g_free(surrounding);
        surrounding = g_steal_pointer(&pending_text);
        cursor = pending_cursor;
        anchor = pending_anchor;
    }
    set_visible(!hidden && (fixed || manual || active));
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
    xkb_keymap_unref(map);
    map = next;
    shift_mask = 1u << xkb_keymap_mod_get_index(map, XKB_MOD_NAME_SHIFT);
    ctrl_mask = 1u << xkb_keymap_mod_get_index(map, XKB_MOD_NAME_CTRL);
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
    gtk_widget_queue_draw(canvas);
}

static void add(unsigned row, double x, double width, unsigned action, unsigned code, const char *label)
{
    Key *key = &keys[key_count++];
    *key = (Key){ .x = x, .width = width, .row = row, .code = code, .action = action };
    g_strlcpy(key->label, label, sizeof key->label);
}

static void character(unsigned row, double x, const char *name)
{
    xkb_keycode_t code = xkb_keymap_key_by_name(map, name);
    const xkb_keysym_t *syms;
    if (code == XKB_KEYCODE_INVALID) return;
    int n = xkb_keymap_key_get_syms_by_level(map, code, 0, shifted, &syms);
    if (!n) n = xkb_keymap_key_get_syms_by_level(map, code, 0, 0, &syms);
    char label[16];
    if (n <= 0 || xkb_keysym_to_utf8(syms[0], label, sizeof label) <= 0) return;
    add(row, x, 1, 0, code - 8, label);
    char c = g_ascii_tolower(label[0]);
    if (english && !symbols && c >= 'a' && c <= 'z')
        centers[c - 'a'] = (Point){ x + .5f, (row + .5f) * height() / unit() };
}

static void layout_keys(void)
{
    key_count = 0;
    add(0, 0, 2, MIC, 0, mic_busy ? "…" : "Mic");
    add(0, 2, 2, PASTE, 0, "Paste");
    add(0, 4, 2, LANGUAGE, 0, "Globe");
    add(0, 6, 2, TAB, KEY_TAB, "Tab");
    add(0, 8, 2, HIDE, 0, "Hide");
    const char *rows[] = { "AD", "AC", "AB" };
    const char *symbol_rows[] = { "AE", "AD", "AB" };
    for (unsigned r = 0; r < 3; r++) {
        unsigned length = r == 0 ? 10 : (r == 1 ? 9 : 7);
        if (!english && !symbols && r < 2) length += 2;
        double step = MIN(1.0, 10.0 / length);
        double inset = (10 - length * step) / 2.0;
        for (unsigned i = 0; i < length; i++) {
            char name[8];
            unsigned index = i + 1;
            const char *prefix = rows[r];
            if (symbols) {
                prefix = symbol_rows[r];
                if (r == 1) {
                    const char *punct[] = { "AE11", "AE12", "AD11", "AD12", "AC10", "AC11", "AB08", "AB09", "AB10" };
                    character(r + 1, i + inset, punct[i]);
                    continue;
                }
                if (r == 2) {
                    const char *punct[] = { "TLDE", "BKSL", "AB08", "AB09", "AB10" };
                    if (i < G_N_ELEMENTS(punct)) character(r + 1, i + inset, punct[i]);
                    continue;
                }
            }
            g_snprintf(name, sizeof name, "%s%02u", prefix, index);
            unsigned before = key_count;
            character(r + 1, i * step + inset, name);
            if (key_count > before) keys[before].width = step;
        }
    }
    add(3, 0, 1.5, SHIFT, 0, shifted ? "⇧●" : "⇧");
    add(3, 8.5, 1.5, BACK, KEY_BACKSPACE, "⌫");
    add(4, 0, 1.5, SYMBOLS, 0, symbols ? "ABC" : "123");
    add(4, 1.5, 1.5, CTRL, 0, control ? "Ctrl●" : "Ctrl");
    character(4, 3, "AB08");
    add(4, 4, 3, SPACE, KEY_SPACE, "Space");
    character(4, 7, "AB09");
    add(4, 8, 2, ENTER, KEY_ENTER, "↵");
}

static void invalidate_text(void)
{
    // A later app update supplies fresh surrounding text. Never reuse stale offsets.
    g_clear_pointer(&surrounding, g_free);
}

static void send_key(unsigned code, xkb_mod_mask_t mods)
{
    invalidate_text();
    uint32_t now = g_get_monotonic_time() / 1000;
    if (mods) zwp_virtual_keyboard_v1_modifiers(vk, mods, 0, 0, 0);
    zwp_virtual_keyboard_v1_key(vk, now, code, WL_KEYBOARD_KEY_STATE_PRESSED);
    zwp_virtual_keyboard_v1_key(vk, now, code, WL_KEYBOARD_KEY_STATE_RELEASED);
    if (mods) zwp_virtual_keyboard_v1_modifiers(vk, 0, 0, 0, 0);
}

static void commit(const char *text, unsigned remove)
{
    if (remove) zwp_input_method_v2_delete_surrounding_text(im, remove, 0);
    zwp_input_method_v2_commit_string(im, text);
    zwp_input_method_v2_commit(im, serial);
    invalidate_text();
}

static gboolean correct_space(void)
{
    if (!dictionary || !english || !active || !plain || !surrounding ||
        cursor != anchor || cursor > strlen(surrounding)) return FALSE;
    unsigned start = cursor;
    while (start > 0 && g_ascii_isalpha(surrounding[start - 1])) start--;
    unsigned n = cursor - start;
    if (n < 2 || n > 30 || (start && !g_ascii_isspace(surrounding[start - 1]))) return FALSE;
    if (surrounding[cursor] && !g_ascii_isspace(surrounding[cursor])) return FALSE;
    char *word = g_ascii_strdown(surrounding + start, n);
    const char *correction = words_correct(word);
    g_free(word);
    if (!correction) return FALSE;
    char *text = g_strconcat(correction, " ", NULL);
    if (g_ascii_isupper(surrounding[start])) text[0] = g_ascii_toupper(text[0]);
    commit(text, n);
    g_free(text);
    return TRUE;
}

static void mic_done(GObject *object, GAsyncResult *result, gpointer data)
{
    GError *error = NULL;
    char *details = NULL;
    GSubprocess *process = G_SUBPROCESS(object);
    if (!g_subprocess_communicate_utf8_finish(process, result, NULL, &details, &error) ||
        !g_subprocess_get_successful(process)) {
        g_free(message);
        message = g_strdup(details && *details ? g_strstrip(details) : "Could not start dictation");
        g_printerr("%s\n", message);
    }
    g_clear_error(&error);
    g_free(details);
    mic_busy = FALSE;
    gtk_widget_queue_draw(canvas);
}

static void mic(void)
{
    if (mic_busy || (active && private_field)) return;
    const char *helper = g_getenv("TOKALOT_MOBILE_LAUNCHER");
    GError *error = NULL;
    GSubprocess *process = g_subprocess_new(G_SUBPROCESS_FLAGS_STDERR_PIPE, &error,
                                            helper ? helper : "tokalot-mobile", "--mic", NULL);
    if (!process) {
        g_free(message);
        message = g_strdup(error->message);
        g_error_free(error);
        return;
    }
    mic_busy = TRUE;
    g_subprocess_communicate_utf8_async(process, NULL, NULL, mic_done, NULL);
    g_object_unref(process);
}

static void tap(Key key)
{
    switch (key.action) {
    case MIC: mic(); break;
    case PASTE: if (!active || !private_field) send_key(KEY_V, ctrl_mask); break;
    case LANGUAGE: {
        const char *args[] = { "omarchy-shell", "shell", "call", "omamobile.keyboard", "languages", "", NULL };
        if (sources) g_spawn_async(NULL, (char **)args, NULL, G_SPAWN_SEARCH_PATH, NULL, NULL, NULL, NULL);
        break;
    }
    case HIDE: hidden = TRUE; manual = FALSE; set_visible(FALSE); break;
    case SHIFT: shifted = !shifted; break;
    case SYMBOLS: symbols = !symbols; shifted = FALSE; break;
    case CTRL: control = !control; break;
    default:
        if (key.action != SPACE || control || !correct_space())
            send_key(key.code, (shifted && !key.action ? shift_mask : 0) | (control ? ctrl_mask : 0));
        shifted = control = FALSE;
    }
}

static gboolean repeat_back(gpointer data)
{
    if (pressed < 0) { repeat = 0; return G_SOURCE_REMOVE; }
    send_key(KEY_BACKSPACE, 0);
    return G_SOURCE_CONTINUE;
}

static gboolean start_repeat(gpointer data)
{
    repeat_back(NULL);
    repeat = g_timeout_add(70, repeat_back, NULL);
    return G_SOURCE_REMOVE;
}

static int at(double x, double y)
{
    x /= unit();
    y /= height();
    for (unsigned i = 0; i < key_count; i++)
        if (x >= keys[i].x && x < keys[i].x + keys[i].width && y >= keys[i].row && y < keys[i].row + 1)
            return i;
    return -1;
}

static void begin(double x, double y)
{
    layout_keys();
    g_clear_pointer(&message, g_free);
    pressed = at(x, y);
    if (pressed < 0) return;
    if (keys[pressed].action == BACK) {
        tap(keys[pressed]);
        repeat = g_timeout_add(450, start_repeat, NULL);
    }
    path[0] = (Point){x / unit(), y / unit()};
    path_count = 1;
    gtk_widget_queue_draw(canvas);
}

static void move(double x, double y)
{
    if (pressed < 0 || keys[pressed].action || !english || symbols || control ||
        !dictionary || (active && !plain)) return;
    Point point = {x / unit(), y / unit()};
    Point previous = path[path_count - 1];
    if (hypotf(point.x - previous.x, point.y - previous.y) < .12f) return;
    if (path_count < G_N_ELEMENTS(path)) path[path_count++] = point;
    else path[path_count - 1] = point;
    swipe |= hypotf(point.x - path[0].x, point.y - path[0].y) >= .65f;
    if (swipe) gtk_widget_queue_draw(canvas);
}

static void end(double x, double y)
{
    move(x, y);
    if (pressed >= 0 && swipe) {
        const char *word = words_swipe(path, path_count, centers);
        if (word) {
            char *text = g_strconcat(word, " ", NULL);
            if (shifted) text[0] = g_ascii_toupper(text[0]);
            if (active) commit(text, 0);
            else {
                for (char *c = text; *c; c++) {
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
            g_free(text);
            shifted = FALSE;
        }
    } else if (pressed >= 0 && pressed == at(x, y) && keys[pressed].action != BACK) {
        tap(keys[pressed]);
    }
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

static void colors(void)
{
    gdk_rgba_parse(&background, "#17181d");
    gdk_rgba_parse(&key_color, "#343640");
    gdk_rgba_parse(&ink, "#f6f6fa");
    gdk_rgba_parse(&accent, "#81a9ff");
    const char *state = g_getenv("XDG_STATE_HOME");
    char *file = state && *state
        ? g_build_filename(state, "omamobile", "keyboard.css", NULL)
        : g_build_filename(g_get_home_dir(), ".local", "state", "omamobile", "keyboard.css", NULL);
    char *css = NULL;
    if (g_file_get_contents(file, &css, NULL, NULL)) {
        const char *selectors[] = {"sq_view", "sq_button", "#Return", "sq_button"};
        const char *properties[] = {"background:", "background:", "background:", "color:"};
        GdkRGBA *values[] = {&background, &key_color, &accent, &ink};
        for (unsigned i = 0; i < G_N_ELEMENTS(values); i++) {
            char *rule = strstr(css, selectors[i]);
            char *value = rule ? strstr(rule, properties[i]) : NULL;
            char *close_rule = rule ? strchr(rule, '}') : NULL;
            if (!value || !close_rule || value > close_rule) continue;
            value += strlen(properties[i]);
            char *semi = strchr(value, ';');
            if (!semi || semi > close_rule) continue;
            char *color = g_strndup(value, semi - value);
            GdkRGBA parsed;
            if (gdk_rgba_parse(&parsed, g_strstrip(color))) *values[i] = parsed;
            g_free(color);
        }
    }
    g_free(css);
    g_free(file);
}

static void label(cairo_t *cr, PangoLayout *text, const char *value, double x, double y, int max)
{
    pango_layout_set_width(text, MAX(0, max) * PANGO_SCALE);
    pango_layout_set_alignment(text, PANGO_ALIGN_CENTER);
    pango_layout_set_text(text, value, -1);
    int h;
    pango_layout_get_pixel_size(text, NULL, &h);
    cairo_move_to(cr, x, y - h * .5);
    pango_cairo_show_layout(cr, text);
}

static gboolean draw(GtkWidget *widget, cairo_t *cr, gpointer data)
{
    layout_keys();
    double w = unit(), h = height();
    gdk_cairo_set_source_rgba(cr, &background);
    cairo_paint(cr);
    PangoLayout *text = pango_cairo_create_layout(cr);
    PangoFontDescription *font = pango_font_description_from_string("Sans 15");
    pango_layout_set_font_description(text, font);
    pango_layout_set_ellipsize(text, PANGO_ELLIPSIZE_END);
    for (unsigned i = 0; i < key_count; i++) {
        Key k = keys[i];
        if (message && k.row == 0) continue;
        double x = k.x * w, y = k.row * h;
        cairo_rectangle(cr, x + 2, y + 2, k.width * w - 4, h - 4);
        gdk_cairo_set_source_rgba(cr, pressed == (int)i ? &accent : &key_color);
        cairo_fill(cr);
        gdk_cairo_set_source_rgba(cr, pressed == (int)i ? &background : &ink);
        label(cr, text, k.label, x, y + h * .5, k.width * w);
    }
    if (message) {
        gdk_cairo_set_source_rgba(cr, &ink);
        label(cr, text, message, 0, h * .5, w * 10);
    }
    if (swipe && path_count > 1) {
        gdk_cairo_set_source_rgba(cr, &accent);
        cairo_set_line_width(cr, 3);
        cairo_set_line_cap(cr, CAIRO_LINE_CAP_ROUND);
        cairo_set_line_join(cr, CAIRO_LINE_JOIN_ROUND);
        cairo_move_to(cr, path[0].x * w, path[0].y * w);
        for (unsigned i = 1; i < path_count; i++) cairo_line_to(cr, path[i].x * w, path[i].y * w);
        cairo_stroke(cr);
    }
    pango_font_description_free(font);
    g_object_unref(text);
    return FALSE;
}

int main(int argc, char **argv)
{
    if (argc == 2 && !strcmp(argv[1], "--always")) fixed = TRUE;
    else if (argc != 1) {
        g_printerr("Usage: tokalot-keyboard [--always]\n");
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
    colors();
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
    gtk_widget_set_size_request(canvas, 100, 245);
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
    if (fixed) set_visible(TRUE);
    gtk_main();
    return 0;
}
