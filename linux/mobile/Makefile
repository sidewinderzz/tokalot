# SPDX-License-Identifier: MIT
PKGS = gtk+-3.0 gtk-layer-shell-0 wayland-client xkbcommon zlib
BUILD ?= build
PROTOCOLS = input-method-unstable-v2 virtual-keyboard-unstable-v1
HEADERS = $(PROTOCOLS:%=$(BUILD)/%-client.h)
SOURCES = $(PROTOCOLS:%=$(BUILD)/%.c)

$(BUILD)/tokalot-keyboard: keyboard.c words.c words.h $(HEADERS) $(SOURCES)
	$(CC) $(CPPFLAGS) $(CFLAGS) -std=c11 -O2 -Wall -Wextra -Wno-unused-parameter -I$(BUILD) \
	  $$(pkg-config --cflags $(PKGS)) keyboard.c words.c $(SOURCES) $(LDFLAGS) \
	  $$(pkg-config --libs $(PKGS)) -lm -o $@

$(BUILD)/%-client.h: protocol/%.xml
	mkdir -p $(BUILD)
	wayland-scanner client-header $< $@

$(BUILD)/%.c: protocol/%.xml
	mkdir -p $(BUILD)
	wayland-scanner private-code $< $@
