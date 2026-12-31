"""Host pet sprites in input-shaped zwlr_layer_shell_v1 surfaces."""

import base64
import struct
import sys
import threading
from pathlib import Path

import cairo
import gi

# The distro's matching GI/Cairo module can also be installed beside the app.
local_gi = Path("lib/wayland/gi")
if local_gi.is_dir():
    gi.__path__.append(str(local_gi.resolve()))

gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
gi.require_version("GtkLayerShell", "0.1")
gi.require_foreign("cairo")
from gi.repository import Gdk, GLib, Gtk, GtkLayerShell

HEADER = struct.Struct("!8i")
MENU, FILE_DROP, CLICK_THROUGH = 1, 2, 4
URI_LIST = Gdk.Atom.intern("text/uri-list", False)
MAX_DROP_BYTES = 1024 * 1024
sprites = {}
overlays = []
pressed = {}
active_menu = None


def send(*parts):
    print(*parts, flush=True)


def ordered_sprites():
    yield from ((key, sprite) for key, sprite in sprites.items() if key != active_menu)
    if active_menu in sprites:
        yield active_menu, sprites[active_menu]


class Sprite:
    def __init__(self):
        self.surface = None
        self.rect = None
        self.mask = ()
        self.flags = 0

    def update(self, width, height, pixels):
        data = bytearray(pixels)
        self.surface = cairo.ImageSurface.create_for_data(data, cairo.FORMAT_ARGB32, width, height)
        alpha = 3 if sys.byteorder == "little" else 0
        if self.flags & CLICK_THROUGH:
            return
        rows = []
        for y in range(height):
            row = data[y * width * 4 + alpha:(y + 1) * width * 4:4]
            start = None
            for x, value in enumerate(row):
                if value and start is None:
                    start = x
                elif not value and start is not None:
                    rows.append((start, y, x, y + 1))
                    start = None
            if start is not None:
                rows.append((start, y, width, y + 1))
        self.mask = rows

    def input_at(self, x, y):
        rx, ry, rw, rh = self.rect
        if not (rx <= x < rx + rw and ry <= y < ry + rh):
            return False
        sx = (x - rx) * self.surface.get_width() // rw
        sy = (y - ry) * self.surface.get_height() // rh
        offset = sy * self.surface.get_stride() + sx * 4
        return bool(self.surface.get_data()[offset + (3 if sys.byteorder == "little" else 0)])


class Overlay:
    def __init__(self, monitor):
        self.monitor = monitor
        self.hover = None
        self.drop_hover = None
        self.pending_drops = {}
        self.keyboard = False
        self.leave_timer = None
        self.scroll_delta = 0.0
        self.window = Gtk.Window()
        self.window.set_app_paintable(True)
        rgba = self.window.get_screen().get_rgba_visual()
        if rgba:
            self.window.set_visual(rgba)
        GtkLayerShell.init_for_window(self.window)
        GtkLayerShell.set_namespace(self.window, "neuropet")
        GtkLayerShell.set_monitor(self.window, monitor)
        GtkLayerShell.set_layer(self.window, GtkLayerShell.Layer.OVERLAY)
        GtkLayerShell.set_exclusive_zone(self.window, -1)
        for edge in (GtkLayerShell.Edge.TOP, GtkLayerShell.Edge.RIGHT,
                     GtkLayerShell.Edge.BOTTOM, GtkLayerShell.Edge.LEFT):
            GtkLayerShell.set_anchor(self.window, edge, True)
        self.window.add_events(Gdk.EventMask.BUTTON_PRESS_MASK | Gdk.EventMask.BUTTON_RELEASE_MASK
                               | Gdk.EventMask.POINTER_MOTION_MASK | Gdk.EventMask.LEAVE_NOTIFY_MASK
                               | Gdk.EventMask.ENTER_NOTIFY_MASK | Gdk.EventMask.SCROLL_MASK
                               | Gdk.EventMask.SMOOTH_SCROLL_MASK)
        self.window.connect("draw", self.draw)
        self.window.connect("button-press-event", self.button, True)
        self.window.connect("button-release-event", self.button, False)
        self.window.connect("motion-notify-event", self.motion)
        self.window.connect("enter-notify-event", self.motion)
        self.window.connect("leave-notify-event", self.leave)
        self.window.connect("scroll-event", self.scroll)
        self.window.connect("key-press-event", self.key)
        self.window.drag_dest_set(Gtk.DestDefaults(0),
                                  [Gtk.TargetEntry.new("text/uri-list", 0, 0)], Gdk.DragAction.COPY)
        self.window.connect("drag-motion", self.drag_motion)
        self.window.connect("drag-leave", self.drag_leave)
        self.window.connect("drag-drop", self.drag_drop)
        self.window.connect("drag-data-received", self.drag_data)
        self.window.connect("realize", lambda *_: self.refresh())
        self.window.show_all()

    def draw(self, _window, context):
        context.set_operator(cairo.OPERATOR_SOURCE)
        context.set_source_rgba(0, 0, 0, 0)
        context.paint()
        context.set_operator(cairo.OPERATOR_OVER)
        monitor = self.monitor.get_geometry()
        for _, sprite in ordered_sprites():
            if not sprite.rect or not sprite.surface:
                continue
            x, y, width, height = sprite.rect
            context.save()
            context.translate(x - monitor.x, y - monitor.y)
            context.scale(width / sprite.surface.get_width(), height / sprite.surface.get_height())
            context.set_source_surface(sprite.surface)
            context.paint()
            context.restore()
        return True

    def refresh(self, dirty=None):
        native = self.window.get_window()
        if not native:
            return
        region = cairo.Region()
        monitor = self.monitor.get_geometry()
        if dirty is not None and not any(
                x < monitor.x + monitor.width and x + w > monitor.x
                and y < monitor.y + monitor.height and y + h > monitor.y for x, y, w, h in dirty):
            return
        menu_here = False
        for key, sprite in sprites.items():
            if not sprite.rect or not sprite.surface or sprite.flags & CLICK_THROUGH:
                continue
            x, y, width, height = sprite.rect
            if x >= monitor.x + monitor.width or x + width <= monitor.x or y >= monitor.y + monitor.height or y + height <= monitor.y:
                continue
            if key == active_menu:
                menu_here = True
                region.union(cairo.RectangleInt(x - monitor.x, y - monitor.y, width, height))
                continue
            sw, sh = sprite.surface.get_width(), sprite.surface.get_height()
            for x0, y0, x1, y1 in sprite.mask:
                left, top = (x0 * width + sw - 1) // sw, (y0 * height + sh - 1) // sh
                right, bottom = (x1 * width + sw - 1) // sw, (y1 * height + sh - 1) // sh
                if right > left and bottom > top:
                    region.union(cairo.RectangleInt(x - monitor.x + left, y - monitor.y + top,
                                                    right - left, bottom - top))
        native.input_shape_combine_region(region, 0, 0)
        if menu_here != self.keyboard:
            self.keyboard = menu_here
            # Match a popup's keyboard grab only while the menu is visible.
            mode = GtkLayerShell.KeyboardMode.EXCLUSIVE if menu_here else GtkLayerShell.KeyboardMode.NONE
            GtkLayerShell.set_keyboard_mode(self.window, mode)
        if dirty is None:
            self.window.queue_draw()
        else:
            for x, y, width, height in dirty:
                self.window.queue_draw_area(x - monitor.x, y - monitor.y, width, height)

    def point(self, event):
        monitor = self.monitor.get_geometry()
        return monitor.x + int(event.x), monitor.y + int(event.y)

    @staticmethod
    def at(x, y):
        return next((key for key, sprite in reversed(list(ordered_sprites()))
                     if sprite.rect and sprite.surface and not sprite.flags & CLICK_THROUGH
                     and sprite.input_at(x, y)), None)

    def drop_at(self, context, x, y):
        if URI_LIST not in context.list_targets() or not context.get_actions() & Gdk.DragAction.COPY:
            return None
        monitor = self.monitor.get_geometry()
        key = self.at(monitor.x + x, monitor.y + y)
        if key is not None and sprites[key].flags & FILE_DROP:
            return key
        return None

    def drag_motion(self, _window, context, x, y, time):
        key = self.drop_at(context, x, y)
        action = Gdk.DragAction.COPY if key is not None else Gdk.DragAction(0)
        Gdk.drag_status(context, action, time)
        if key is not None and key != self.drop_hover:
            monitor = self.monitor.get_geometry()
            self.event("DROP_ENTER", key, monitor.x + x, monitor.y + y)
        self.drop_hover = key
        return True

    def drag_leave(self, _window, _context, _time):
        self.drop_hover = None

    def drag_drop(self, window, context, x, y, time):
        key = self.drop_at(context, x, y)
        if key is None:
            return False
        self.pending_drops[context] = key
        window.drag_get_data(context, URI_LIST, time)
        return True

    def drag_data(self, _window, context, _x, _y, data, _info, time):
        key = self.pending_drops.pop(context, None)
        sprite = sprites.get(key)
        paths = []
        if sprite and sprite.rect and sprite.flags & FILE_DROP and 0 < data.get_length() <= MAX_DROP_BYTES:
            for uri in data.get_uris() or ():
                try:
                    path, hostname = GLib.filename_from_uri(uri)
                    if hostname in (None, "", "localhost") and path.startswith("/") and "\x00" not in path:
                        paths.append(path)
                except (GLib.Error, UnicodeError):
                    continue
        if paths:
            payload = base64.b64encode("\x00".join(paths).encode("utf-8")).decode("ascii")
            send("DROP", key, payload)
        Gtk.drag_finish(context, bool(paths), False, time)

    @staticmethod
    def event(kind, key, x, y, button=0):
        sprite = sprites.get(key)
        if sprite and sprite.rect:
            send("INPUT", key, kind, x - sprite.rect[0], y - sprite.rect[1], x, y, button)

    def button(self, _window, event, down):
        if event.type not in (Gdk.EventType.BUTTON_PRESS, Gdk.EventType.BUTTON_RELEASE):
            return False
        x, y = self.point(event)
        button = event.button
        if down:
            key = self.at(x, y)
            if active_menu is not None and key != active_menu:
                self.event("DISMISS", active_menu, x, y)
            if key is not None:
                pressed[button] = key
                self.event("PRESS", key, x, y, button)
        else:
            key = pressed.pop(button, None)
            self.event("RELEASE", key, x, y, button)
        return True

    def motion(self, _window, event):
        x, y = self.point(event)
        if pressed:
            button, key = next(iter(pressed.items()))
            self.event("DRAG", key, x, y, button)
        else:
            key = self.at(x, y)
            if key == active_menu and self.leave_timer is not None:
                GLib.source_remove(self.leave_timer)
                self.leave_timer = None
            elif active_menu is not None and key != active_menu:
                self.dismiss_after_leave(x, y)
            if key != self.hover:
                self.event("EXIT", self.hover, x, y)
                self.event("ENTER", key, x, y)
                self.hover = key
            self.event("MOVE", key, x, y)
        return True

    def leave(self, _window, event):
        x, y = self.point(event)
        self.event("EXIT", self.hover, x, y)
        self.hover = None
        if active_menu is not None and not pressed:
            self.dismiss_after_leave(x, y)
        return False

    def dismiss_after_leave(self, x, y):
        if self.leave_timer is not None:
            return
        key = active_menu

        def dismiss():
            self.leave_timer = None
            if active_menu == key:
                self.event("DISMISS", key, x, y)
            return False

        self.leave_timer = GLib.timeout_add(230, dismiss)

    def key(self, _window, event):
        if active_menu is None or event.keyval != Gdk.KEY_Escape:
            return False
        x, y, _, _ = sprites[active_menu].rect
        self.event("ESCAPE", active_menu, x, y)
        return True

    def scroll(self, _window, event):
        x, y = self.point(event)
        if active_menu is None or self.at(x, y) != active_menu:
            return False
        if event.direction == Gdk.ScrollDirection.SMOOTH:
            available, _, dy = event.get_scroll_deltas()
            if not available:
                return False
            self.scroll_delta += dy
            steps = int(self.scroll_delta)
            self.scroll_delta -= steps
        else:
            steps = (event.direction == Gdk.ScrollDirection.DOWN) - (event.direction == Gdk.ScrollDirection.UP)
        if steps:
            self.event("SCROLL", active_menu, x, y, steps)
        return True


def update(record, pixels):
    global active_menu
    key, x, y, width, height, flags, frame_width, frame_height = record
    previous = sprites.get(key)
    old = previous.rect if previous else None
    new = None
    if width < 0:
        sprites.pop(key, None)
        if active_menu == key:
            active_menu = None
        for button, target in list(pressed.items()):
            if target == key:
                del pressed[button]
    else:
        sprite = sprites.setdefault(key, Sprite())
        sprite.flags = flags
        new = sprite.rect = (x, y, width, height) if width and height else None
        if pixels:
            sprite.update(frame_width, frame_height, pixels)
        if flags & MENU and new:
            active_menu = key
    for overlay in overlays:
        overlay.refresh([area for area in (old, new) if area])
    return False


def read_updates():
    stream = sys.stdin.buffer
    try:
        while True:
            header = stream.read(HEADER.size)
            if not header:
                break
            record = HEADER.unpack(header)
            size = record[-2] * record[-1] * 4
            pixels = stream.read(size)
            if len(pixels) != size:
                break
            GLib.idle_add(update, record, pixels)
    finally:
        GLib.idle_add(Gtk.main_quit)


def monitors(display, *_):
    current = [display.get_monitor(index) for index in range(display.get_n_monitors())]
    for overlay in list(overlays):
        if overlay.monitor not in current:
            overlays.remove(overlay)
            overlay.window.destroy()
    for monitor in current:
        if not any(overlay.monitor == monitor for overlay in overlays):
            overlays.append(Overlay(monitor))
    for overlay in overlays:
        overlay.refresh()


Gtk.init([])
if not GtkLayerShell.is_supported():
    sys.exit("Give NeuroPet a compositor that advertises zwlr_layer_shell_v1.")
display = Gdk.Display.get_default()
monitors(display)
display.connect("monitor-added", monitors)
display.connect("monitor-removed", monitors)
threading.Thread(target=read_updates, daemon=True).start()
send("READY")
Gtk.main()
