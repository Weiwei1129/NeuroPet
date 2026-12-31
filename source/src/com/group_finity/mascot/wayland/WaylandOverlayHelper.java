package com.group_finity.mascot.wayland;

import com.group_finity.mascot.linux.GLib;
import com.group_finity.mascot.linux.GtkNative;
import com.group_finity.mascot.linux.GtkNative.Rect;
import com.group_finity.mascot.linux.LinuxHelper;
import com.group_finity.mascot.linux.SessionBus;
import com.group_finity.mascot.linux.SessionBus.Variant;
import com.sun.jna.Callback;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.StringArray;
import com.sun.jna.ptr.DoubleByReference;
import com.sun.jna.ptr.IntByReference;

import java.awt.Point;
import java.awt.Rectangle;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static com.group_finity.mascot.linux.GtkNative.GDK;
import static com.group_finity.mascot.linux.GtkNative.GTK;
import static com.group_finity.mascot.linux.GtkNative.OBJECT;

/** GTK 3 process hosting NeuroPet's per-monitor, input-shaped overlays. */
public final class WaylandOverlayHelper implements AutoCloseable {
    private static final int MENU = 1, FILE_DROP = 2, CLICK_THROUGH = 4, DRAG_FILE = 8, BEHIND = 16;
    private static final int COPY = 2, BUTTON_PRESS = 4, BUTTON_RELEASE = 7;
    private static final int INPUT_EVENTS = (1 << 2) | (1 << 8) | (1 << 9) | (1 << 12) | (1 << 13)
            | (1 << 21) | (1 << 23);
    private static final int MAX_DROP_BYTES = 1 << 20, MAX_FRAME_BYTES = 256 << 20;
    private static final String GNOME = "org.neuropet.GnomeOverlay", GNOME_PATH = "/org/neuropet/GnomeOverlay";

    private final GLib.Sources tasks = new GLib.Sources();
    private final OverlayNative.Cairo cairo = GLib.open("cairo", OverlayNative.Cairo.class);
    private final OverlayNative.LayerShell layer = OverlayNative.layerShell();
    private final Pointer display = GDK.gdk_display_get_default();
    private final Pointer uriTarget = GDK.gdk_atom_intern("text/uri-list", 0);
    private final GtkNative.Signals displaySignals = new GtkNative.Signals();
    private final List<NativeLong> displayHandlers = new ArrayList<>();
    private final Map<Integer, Sprite> sprites = new TreeMap<>();
    private final Map<Pointer, Overlay> overlays = new LinkedHashMap<>();
    private final Map<Integer, Integer> pressed = new LinkedHashMap<>();
    private final Map<Integer, Frame> pending = new LinkedHashMap<>();
    private final SessionBus gnome;
    private GLib.Sources.Task monitorTimer;
    private int activeMenu;
    private boolean closing;

    private WaylandOverlayHelper() {
        if (layer != null) {
            gnome = null;
        } else {
            SessionBus bus = null;
            try {
                bus = new SessionBus();
                String owner = bus.owner(GNOME);
                bus.subscribe(owner, GNOME, null, GNOME_PATH, null, this::gnomeSignal);
                bus.watchOwner(GNOME, GTK::gtk_main_quit);
                gnome = bus;
            } catch (RuntimeException e) {
                if (bus != null) bus.close();
                throw new IllegalStateException("Enable the NeuroPet Overlay GNOME Shell extension, or use a compositor with zwlr_layer_shell_v1.", e);
            }
        }
    }

    public static void main(String[] args) {
        try {
            if (GTK.gtk_init_check(null, null) == 0) throw new IllegalStateException("Can't open the Wayland display");
            try (WaylandOverlayHelper helper = new WaylandOverlayHelper()) {
                helper.run();
            }
        } catch (RuntimeException | LinkageError e) {
            System.err.println("NeuroPet Wayland overlay: " + e.getMessage());
            System.exit(1);
        }
    }

    private void run() {
        monitors(10);
        for (String signal : new String[]{"monitor-added", "monitor-removed"}) {
            displayHandlers.add(displaySignals.connect(display, signal, (GtkNative.SignalObject) (where, monitor, data) -> {
                if (gnome == null) monitors(0);
                else scheduleMonitors(10);
            }));
        }
        Thread reader = new Thread(this::readFrames, "NeuroWaylandFrames");
        reader.setDaemon(true);
        reader.start();
        send(gnome == null ? "READY" : "READY GNOME");
        GTK.gtk_main();
    }

    private void readFrames() {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(System.in))) {
            for (;;) {
                int id;
                try { id = in.readInt(); }
                catch (EOFException end) { break; }
                Frame frame = new Frame(in);
                synchronized (pending) {
                    Frame previous = pending.get(id);
                    if (frame.r.width >= 0 && frame.pixels == null && previous != null) {
                        frame.pixels = previous.pixels;
                        frame.width = previous.width;
                        frame.height = previous.height;
                    }
                    boolean wake = pending.isEmpty();
                    pending.put(id, frame);
                    if (wake) tasks.add(0, this::applyFrames);
                }
            }
        } catch (IOException e) {
            System.err.println("NeuroPet Wayland frame stream: " + e.getMessage());
        } finally {
            tasks.add(0, GTK::gtk_main_quit);
        }
    }

    private static final class Frame {
        final Rectangle r;
        final int flags;
        final Drag drag;
        int width, height;
        byte[] pixels;

        Frame(DataInputStream in) throws IOException {
            r = new Rectangle(in.readInt(), in.readInt(), in.readInt(), in.readInt());
            flags = in.readInt();
            width = in.readInt(); height = in.readInt();
            long bytes = (long) width * height * 4;
            if (width < 0 || height < 0 || bytes < 0 || bytes > MAX_FRAME_BYTES)
                throw new IOException("Invalid sprite dimensions");
            if (bytes != 0) {
                pixels = new byte[(int) bytes];
                in.readFully(pixels);
            }
            if ((flags & DRAG_FILE) == 0) {
                drag = null;
            } else {
                Rectangle area = new Rectangle(in.readInt(), in.readInt(), in.readInt(), in.readInt());
                int length = in.readInt();
                if (length < 0 || length > MAX_DROP_BYTES) throw new IOException("Invalid drag URI length");
                byte[] content = new byte[length];
                in.readFully(content);
                drag = new Drag(area, new String(content, StandardCharsets.UTF_8));
            }
        }
    }

    private static final class Drag {
        final Rectangle area;
        final String uri;
        Drag(Rectangle area, String uri) { this.area = area; this.uri = uri; }
    }

    private final class Sprite implements AutoCloseable {
        final int id;
        Rectangle bounds;
        int flags, width, height;
        Memory bytes;
        Pointer surface;
        Drag drag;
        final List<Rectangle> mask = new ArrayList<>();

        Sprite(int id) { this.id = id; }

        void update(Frame frame) {
            bounds = frame.r.isEmpty() ? null : frame.r;
            flags = frame.flags;
            drag = frame.drag;
            if (frame.pixels == null) return;
            close();
            width = frame.width;
            height = frame.height;
            bytes = new Memory(frame.pixels.length);
            bytes.write(0, frame.pixels, 0, frame.pixels.length);
            surface = cairo.cairo_image_surface_create_for_data(bytes, 0, width, height, width * 4);
            if (cairo.cairo_surface_status(surface) != 0) {
                close();
                return;
            }
            if ((flags & CLICK_THROUGH) != 0) return;
            ByteBuffer pixels = ByteBuffer.wrap(frame.pixels).order(ByteOrder.nativeOrder());
            for (int y = 0; y < height; y++) {
                int start = -1;
                for (int x = 0; x <= width; x++) {
                    boolean visible = x < width && (pixels.getInt(4 * (y * width + x)) >>> 24) != 0;
                    if (visible && start < 0) start = x;
                    if (!visible && start >= 0) {
                        mask.add(new Rectangle(start, y, x - start, 1));
                        start = -1;
                    }
                }
            }
        }

        boolean visible() { return bounds != null && surface != null && (flags >>> 8) != 0; }
        boolean interactive() { return (flags & CLICK_THROUGH) == 0; }

        boolean hit(Point p) {
            if (!visible() || !interactive() || !bounds.contains(p)) return false;
            long x = (long)(p.x - bounds.x) * width / bounds.width;
            long y = (long)(p.y - bounds.y) * height / bounds.height;
            return (bytes.getInt(4 * (y * width + x)) >>> 24) != 0;
        }

        @Override public void close() {
            if (surface != null) cairo.cairo_surface_destroy(surface);
            if (bytes != null) bytes.close();
            surface = null;
            bytes = null;
            mask.clear();
        }
    }

    private void applyFrames() {
        Map<Integer, Frame> batch;
        synchronized (pending) {
            batch = new LinkedHashMap<>(pending);
            pending.clear();
        }
        for (Map.Entry<Integer, Frame> entry : batch.entrySet()) {
            int id = entry.getKey();
            Frame frame = entry.getValue();
            Sprite sprite = sprites.get(id);
            Rectangle old = sprite == null ? null : sprite.bounds;
            boolean changed = old != null && sprite.interactive();
            Rectangle next = null;
            if (frame.r.width < 0) {
                if (sprite != null) sprite.close();
                sprites.remove(id);
                if (activeMenu == id) activeMenu = 0;
            } else {
                sprite = sprites.computeIfAbsent(id, Sprite::new);
                sprite.update(frame);
                next = sprite.bounds;
                changed |= next != null && sprite.interactive();
                if ((frame.flags & MENU) != 0 && next != null) activeMenu = id;
                else if (activeMenu == id) activeMenu = 0;
            }
            for (Overlay overlay : overlays.values()) overlay.refresh(old, next, changed);
        }
    }

    private List<Sprite> ordered() {
        List<Sprite> order = new ArrayList<>(sprites.size());
        for (Sprite sprite : sprites.values()) if (sprite.id != activeMenu && (sprite.flags & BEHIND) != 0) order.add(sprite);
        for (Sprite sprite : sprites.values()) if (sprite.id != activeMenu && (sprite.flags & BEHIND) == 0) order.add(sprite);
        if (activeMenu != 0) order.add(sprites.get(activeMenu));
        return order;
    }

    private int at(Point point) {
        List<Sprite> order = ordered();
        for (int i = order.size() - 1; i >= 0; i--) {
            Sprite sprite = order.get(i);
            if (sprite.hit(point)) return sprite.id;
        }
        return 0;
    }

    private static void send(Object... values) {
        StringBuilder line = new StringBuilder();
        for (Object value : values) {
            if (line.length() != 0) line.append(' ');
            line.append(value);
        }
        LinuxHelper.send(line.toString());
    }

    private void event(String type, int id, Point point, int button) {
        Sprite sprite = sprites.get(id);
        Rectangle r = sprite == null ? null : sprite.bounds;
        if (r != null) send("INPUT", id, type, point.x - r.x, point.y - r.y, point.x, point.y, button);
        else if (type.equals("PRESS") || type.equals("RELEASE") || type.equals("DRAG"))
            send("INPUT", 0, type, 0, 0, point.x, point.y, button);
    }

    private void escapeMenu() {
        Sprite menu = sprites.get(activeMenu);
        if (menu != null && menu.bounds != null) event("ESCAPE", activeMenu, menu.bounds.getLocation(), 0);
    }

    private void scheduleMonitors(int retries) {
        if (monitorTimer != null) monitorTimer.cancel();
        monitorTimer = tasks.add(150, () -> {
            monitorTimer = null;
            monitors(retries);
        });
    }

    private void monitors(int retries) {
        Map<Pointer, Boolean> current = new LinkedHashMap<>();
        for (int i = 0; i < GDK.gdk_display_get_n_monitors(display); i++) {
            Pointer monitor = GDK.gdk_display_get_monitor(display, i);
            if (monitor != null) current.put(monitor, true);
        }
        for (Pointer monitor : new ArrayList<>(overlays.keySet())) {
            if (!current.containsKey(monitor)) overlays.remove(monitor).close();
        }
        boolean retry = false;
        for (Pointer monitor : current.keySet()) {
            try {
                Overlay overlay = overlays.get(monitor);
                if (overlay == null) overlays.put(monitor, new Overlay(monitor));
                else if (gnome != null) overlay.register();
            } catch (IllegalStateException e) {
                if (retries > 0 && e.getMessage().contains(GNOME + ".InvalidOverlay")) retry = true;
                else System.err.println("Could not position NeuroPet overlay: " + e.getMessage());
            }
        }
        if (retry) scheduleMonitors(retries - 1);
        for (Overlay overlay : overlays.values()) overlay.refresh(null, null, true);
    }

    private Variant gnomeCall(String method, String parameters) {
        return gnome.call(GNOME, GNOME_PATH, GNOME, method, parameters, 2000);
    }

    private void gnomeSignal(Pointer conn, String sender, String path, String iface, String signal, Pointer args, Pointer data) {
        switch (signal) {
            case "OpenControls": send("CONTROLS"); break;
            case "MenuEscape": escapeMenu(); break;
            case "WorkArea":
                try (Variant name = Variant.child(args, 0)) {
                    for (Overlay overlay : overlays.values()) {
                        if (overlay.title.equals(name.string())) {
                            overlay.setArea(rectangle(args, 1));
                            break;
                        }
                    }
                }
                break;
            default: break;
        }
    }

    private static Rectangle rectangle(Pointer tuple, int start) {
        int[] values = new int[4];
        for (int i = 0; i < values.length; i++) {
            try (Variant value = Variant.child(tuple, start + i)) { values[i] = value.integer(); }
        }
        return new Rectangle(values[0], values[1], values[2], values[3]);
    }

    @Override public void close() {
        closing = true;
        if (monitorTimer != null) monitorTimer.cancel();
        for (NativeLong handler : displayHandlers) OBJECT.g_signal_handler_disconnect(display, handler);
        displaySignals.clear();
        for (Overlay overlay : overlays.values()) overlay.close();
        for (Sprite sprite : sprites.values()) sprite.close();
        if (gnome != null) gnome.close();
    }

    public interface DragMotion extends Callback {
        int invoke(Pointer window, Pointer context, int x, int y, int time, Pointer data);
    }
    public interface DragLeave extends Callback {
        void invoke(Pointer window, Pointer context, int time, Pointer data);
    }
    public interface DragReceived extends Callback {
        void invoke(Pointer window, Pointer context, int x, int y, Pointer selection, int info, int time, Pointer data);
    }
    public interface DragExport extends Callback {
        void invoke(Pointer window, Pointer context, Pointer selection, int info, int time, Pointer data);
    }

    private static final class DragStart {
        final int id;
        final String uri;
        final Point local;
        DragStart(int id, String uri, Point local) { this.id = id; this.uri = uri; this.local = local; }
    }

    private final class Overlay implements AutoCloseable {
        final Pointer monitor, window;
        final GtkNative.Signals signals = new GtkNative.Signals();
        final String token, title;
        final Map<Pointer, Integer> drops = new HashMap<>();
        final Map<Pointer, DragStart> exports = new HashMap<>();
        NativeLong geometryChanged;
        Rectangle area, screen;
        GLib.Sources.Task leaveTimer;
        DragStart dragStart;
        int hovered, dropHover;
        boolean keyboard;
        double scrollDelta;

        Overlay(Pointer monitor) {
            this.monitor = OBJECT.g_object_ref(monitor);
            window = GTK.gtk_window_new(0);
            token = gnome == null ? null : UUID.randomUUID().toString().replace("-", "");
            title = token == null ? null : "NeuroPet overlay " + token;
            try {
                GTK.gtk_widget_set_app_paintable(window, 1);
                Pointer rgba = GDK.gdk_screen_get_rgba_visual(GTK.gtk_widget_get_screen(window));
                if (rgba != null) GTK.gtk_widget_set_visual(window, rgba);
                if (gnome != null) {
                    GTK.gtk_window_set_title(window, title);
                    GTK.gtk_window_set_decorated(window, 0);
                    GTK.gtk_window_set_accept_focus(window, 0);
                    GTK.gtk_window_set_focus_on_map(window, 0);
                    register();
                    geometryChanged = signals.connect(monitor, "notify::geometry",
                            (GtkNative.SignalObject) (object, property, data) -> scheduleMonitors(10));
                } else {
                    layer.gtk_layer_init_for_window(window);
                    layer.gtk_layer_set_namespace(window, "neuropet");
                    layer.gtk_layer_set_monitor(window, monitor);
                    layer.gtk_layer_set_layer(window, 3);
                    layer.gtk_layer_set_exclusive_zone(window, -1);
                    for (int edge = 0; edge < 4; edge++) layer.gtk_layer_set_anchor(window, edge, 1);
                }
                connect();
                GTK.gtk_widget_show_all(window);
            } catch (RuntimeException | LinkageError e) {
                close();
                throw e;
            }
        }

        private void connect() {
            GTK.gtk_widget_add_events(window, INPUT_EVENTS);
            signals.connect(window, "draw", (GtkNative.Event) (widget, cr, data) -> draw(cr));
            signals.connect(window, "realize", (GtkNative.Notification) (widget, data) -> refresh(null, null, true));
            signals.connect(window, "button-press-event", (GtkNative.Event) (widget, event, data) -> button(event, true));
            signals.connect(window, "button-release-event", (GtkNative.Event) (widget, event, data) -> button(event, false));
            signals.connect(window, "motion-notify-event", (GtkNative.Event) (widget, event, data) -> motion(event));
            signals.connect(window, "enter-notify-event", (GtkNative.Event) (widget, event, data) -> motion(event));
            signals.connect(window, "leave-notify-event", (GtkNative.Event) (widget, event, data) -> leave(event));
            signals.connect(window, "key-press-event", (GtkNative.Event) (widget, event, data) -> {
                if (activeMenu == 0 || !GtkNative.escape(event)) return 0;
                escapeMenu();
                return 1;
            });
            signals.connect(window, "scroll-event", (GtkNative.Event) (widget, event, data) -> scroll(event));
            GTK.gtk_drag_dest_set(window, 0, null, 0, COPY);
            GTK.gtk_drag_dest_add_uri_targets(window);
            signals.connect(window, "drag-motion", (DragMotion) (widget, context, x, y, time, data) ->
                    dragMotion(context, x, y, time));
            signals.connect(window, "drag-leave", (DragLeave) (widget, context, time, data) -> dropHover = 0);
            signals.connect(window, "drag-drop", (DragMotion) (widget, context, x, y, time, data) ->
                    drop(context, x, y, time));
            signals.connect(window, "drag-data-received",
                    (DragReceived) (widget, context, x, y, selection, info, time, data) ->
                            receive(context, selection, time));
            signals.connect(window, "drag-data-get", (DragExport) (widget, context, selection, info, time, data) -> {
                DragStart export = exports.get(context);
                if (export != null) GTK.gtk_selection_data_set_uris(selection, new StringArray(new String[]{export.uri}, "UTF-8"));
            });
            signals.connect(window, "drag-end", (GtkNative.SignalObject) (widget, context, data) -> {
                DragStart export = exports.remove(context);
                if (export != null) send("INPUT", export.id, "FILE_DRAG_END", 0, 0, 0, 0, 0);
            });
        }

        Rectangle physical() {
            Rect rect = new Rect();
            GDK.gdk_monitor_get_geometry(monitor, rect);
            return rect.awt();
        }

        Rectangle geometry() { return area == null ? physical() : area; }

        void register() {
            Rectangle current = physical();
            if (current.equals(screen)) return;
            try (Variant reply = gnomeCall("Register", "(" + SessionBus.quote(title) + ", " +
                    current.x + ", " + current.y + ", " + current.width + ", " + current.height + ")")) {
                screen = current;
                setArea(new Rectangle(reply.intAt(0), reply.intAt(1), reply.intAt(2), reply.intAt(3)));
            }
        }

        void setArea(Rectangle work) {
            area = work;
            send("WORK_AREA", token, screen.x, screen.y, screen.width, screen.height,
                    work.x, work.y, work.width, work.height);
            GTK.gtk_window_set_default_size(window, work.width, work.height);
            if (GTK.gtk_widget_get_mapped(window) != 0) {
                GTK.gtk_window_resize(window, work.width, work.height);
                refresh(null, null, true);
            }
        }

        private int draw(Pointer cr) {
            cairo.cairo_set_operator(cr, 1); // SOURCE
            cairo.cairo_set_source_rgba(cr, 0, 0, 0, 0);
            cairo.cairo_paint(cr);
            cairo.cairo_set_operator(cr, 2); // OVER
            Rectangle monitorBounds = geometry();
            for (Sprite sprite : ordered()) {
                if (!sprite.visible() || !sprite.bounds.intersects(monitorBounds)) continue;
                Rectangle r = sprite.bounds;
                cairo.cairo_save(cr);
                cairo.cairo_translate(cr, r.x - monitorBounds.x, r.y - monitorBounds.y);
                cairo.cairo_scale(cr, (double) r.width / sprite.width, (double) r.height / sprite.height);
                cairo.cairo_set_source_surface(cr, sprite.surface, 0, 0);
                cairo.cairo_paint_with_alpha(cr, (sprite.flags >>> 8) / 255.0);
                cairo.cairo_restore(cr);
            }
            return 1;
        }

        private void refresh(Rectangle before, Rectangle after, boolean changed) {
            Pointer nativeWindow = GTK.gtk_widget_get_window(window);
            if (nativeWindow == null) return;
            Rectangle m = geometry();
            boolean all = before == null && after == null;
            if (!all && (before == null || !m.intersects(before)) && (after == null || !m.intersects(after))) return;
            if (changed) refreshInput(nativeWindow, m);
            if (all) GTK.gtk_widget_queue_draw(window);
            else {
                if (before != null) queue(before, m);
                if (after != null) queue(after, m);
            }
        }

        private void queue(Rectangle r, Rectangle m) {
            GTK.gtk_widget_queue_draw_area(window, r.x - m.x, r.y - m.y, r.width, r.height);
        }

        private void refreshInput(Pointer nativeWindow, Rectangle m) {
            Pointer region = cairo.cairo_region_create();
            boolean menuHere = false;
            try {
                for (Sprite sprite : sprites.values()) {
                    if (!sprite.visible() || !sprite.interactive() || !sprite.bounds.intersects(m)) continue;
                    Rectangle r = sprite.bounds;
                    int x = r.x - m.x, y = r.y - m.y;
                    if (sprite.id == activeMenu) {
                        menuHere = true;
                        cairo.cairo_region_union_rectangle(region, new Rect(x, y, r.width, r.height));
                    } else {
                        for (Rectangle run : sprite.mask) {
                            int left = scale(run.x, r.width, sprite.width);
                            int right = scale(run.x + run.width, r.width, sprite.width);
                            int top = scale(run.y, r.height, sprite.height);
                            int bottom = scale(run.y + 1, r.height, sprite.height);
                            if (left < right && top < bottom)
                                cairo.cairo_region_union_rectangle(region, new Rect(x + left, y + top, right - left, bottom - top));
                        }
                    }
                }
                GDK.gdk_window_input_shape_combine_region(nativeWindow, region, 0, 0);
            } finally {
                cairo.cairo_region_destroy(region);
            }
            if (menuHere != keyboard) {
                keyboard = menuHere;
                if (gnome == null) layer.gtk_layer_set_keyboard_mode(window, keyboard ? 1 : 0);
                else try (Variant ignored = gnomeCall("SetKeyboard", "(" + SessionBus.quote(title) + ", " + keyboard + ")")) {
                    // GNOME forwards Escape while the menu is open.
                } catch (RuntimeException e) { System.err.println(e.getMessage()); }
            }
        }

        private int scale(int pixel, int size, int imageSize) {
            return (int)(((long) pixel * size + imageSize - 1) / imageSize);
        }

        private Point local(Pointer event) {
            DoubleByReference x = new DoubleByReference(), y = new DoubleByReference();
            GDK.gdk_event_get_coords(event, x, y);
            return new Point((int)x.getValue(), (int)y.getValue());
        }

        private Point global(Point local) {
            Rectangle m = geometry();
            return new Point(m.x + local.x, m.y + local.y);
        }

        private int button(Pointer pointer, boolean down) {
            int type = GDK.gdk_event_get_event_type(pointer);
            if (type != BUTTON_PRESS && type != BUTTON_RELEASE) return 0;
            IntByReference value = new IntByReference();
            if (GDK.gdk_event_get_button(pointer, value) == 0) return 0;
            int button = value.getValue();
            Point local = local(pointer), p = global(local);
            if (down) {
                int key = at(p);
                if (activeMenu != 0 && key != activeMenu) event("DISMISS", activeMenu, p, 0);
                if (key != 0) {
                    pressed.put(button, key);
                    Sprite sprite = sprites.get(key);
                    if (button == 1 && sprite.drag != null
                            && sprite.drag.area.contains(p.x - sprite.bounds.x, p.y - sprite.bounds.y)) {
                        dragStart = new DragStart(key, sprite.drag.uri, local);
                    }
                }
                event("PRESS", key, p, button);
            } else {
                if (button == 1) dragStart = null;
                Integer id = pressed.remove(button);
                event("RELEASE", id == null ? 0 : id, p, button);
            }
            return 1;
        }

        private int motion(Pointer pointer) {
            Point local = local(pointer), p = global(local);
            if (dragStart != null && GTK.gtk_drag_check_threshold(window,
                    dragStart.local.x, dragStart.local.y, local.x, local.y) != 0) {
                DragStart start = dragStart;
                dragStart = null;
                Pointer targets = GTK.gtk_target_list_new(null, 0);
                try {
                    GTK.gtk_target_list_add_uri_targets(targets, 0);
                    Pointer context = GTK.gtk_drag_begin_with_coordinates(window, targets, COPY, 1, pointer, -1, -1);
                    if (context != null) {
                        exports.put(context, start);
                        Sprite sprite = sprites.get(start.id);
                        if (sprite != null && sprite.visible() && sprite.drag != null) setDragIcon(context, sprite);
                        pressed.remove(1);
                        event("RELEASE", start.id, p, 1);
                        send("INPUT", start.id, "FILE_DRAG_BEGIN", 0, 0, 0, 0, 0);
                        return 1;
                    }
                } finally { GTK.gtk_target_list_unref(targets); }
            }
            if (!pressed.isEmpty()) {
                Map.Entry<Integer, Integer> grab = pressed.entrySet().iterator().next();
                event("DRAG", grab.getValue(), p, grab.getKey());
            } else {
                int key = at(p);
                if (key == activeMenu && leaveTimer != null) {
                    leaveTimer.cancel();
                    leaveTimer = null;
                } else if (activeMenu != 0 && key != activeMenu) dismiss(p);
                if (key != hovered) {
                    event("EXIT", hovered, p, 0);
                    event("ENTER", key, p, 0);
                    hovered = key;
                }
                event("MOVE", key, p, 0);
            }
            return 1;
        }

        private void setDragIcon(Pointer context, Sprite sprite) {
            Rectangle crop = sprite.drag.area;
            double scale = Math.min(1, 64.0 / Math.max(crop.width, crop.height));
            int width = Math.max(1, (int) Math.ceil(crop.width * scale));
            int height = Math.max(1, (int) Math.ceil(crop.height * scale));
            // Give GTK a copy so later sprite frames cannot change the drag icon.
            Pointer icon = cairo.cairo_image_surface_create(0, width, height);
            try {
                Pointer cr = cairo.cairo_create(icon);
                try {
                    cairo.cairo_scale(cr, scale, scale);
                    cairo.cairo_translate(cr, -crop.x, -crop.y);
                    cairo.cairo_scale(cr, (double) sprite.bounds.width / sprite.width,
                            (double) sprite.bounds.height / sprite.height);
                    cairo.cairo_set_source_surface(cr, sprite.surface, 0, 0);
                    cairo.cairo_paint(cr);
                } finally {
                    cairo.cairo_destroy(cr);
                }
                cairo.cairo_surface_set_device_offset(icon, width / 2.0, height / 2.0);
                GTK.gtk_drag_set_icon_surface(context, icon);
            } finally {
                cairo.cairo_surface_destroy(icon);
            }
        }

        private int leave(Pointer pointer) {
            Point p = global(local(pointer));
            event("EXIT", hovered, p, 0);
            hovered = 0;
            if (activeMenu != 0 && pressed.isEmpty()) dismiss(p);
            return 0;
        }

        private void dismiss(Point p) {
            if (leaveTimer != null) return;
            int menu = activeMenu;
            leaveTimer = tasks.add(230, () -> {
                leaveTimer = null;
                if (activeMenu == menu) event("DISMISS", menu, p, 0);
            });
        }

        private int scroll(Pointer pointer) {
            Point p = global(local(pointer));
            if (activeMenu == 0 || at(p) != activeMenu) return 0;
            IntByReference direction = new IntByReference();
            if (GDK.gdk_event_get_scroll_direction(pointer, direction) == 0) return 0;
            int steps = direction.getValue() == 0 ? -1 : direction.getValue() == 1 ? 1 : 0;
            if (direction.getValue() == 4) {
                DoubleByReference dy = new DoubleByReference();
                if (GDK.gdk_event_get_scroll_deltas(pointer, null, dy) == 0) return 0;
                scrollDelta += dy.getValue();
                steps = (int) scrollDelta;
                scrollDelta -= steps;
            }
            if (steps != 0) event("SCROLL", activeMenu, p, steps);
            return 1;
        }

        private int dropAt(Pointer context, Point p) {
            if ((GDK.gdk_drag_context_get_actions(context) & COPY) == 0) return 0;
            Pointer match = GDK.gdk_drag_context_list_targets(context);
            // GList exposes the data and next pointers in that order.
            while (match != null && !uriTarget.equals(match.getPointer(0))) match = match.getPointer(Native.POINTER_SIZE);
            if (match == null) return 0;
            int key = at(p);
            return key != 0 && (sprites.get(key).flags & FILE_DROP) != 0 ? key : 0;
        }

        private int dragMotion(Pointer context, int x, int y, int time) {
            Point p = global(new Point(x, y));
            int key = dropAt(context, p);
            GDK.gdk_drag_status(context, key == 0 ? 0 : COPY, time);
            if (key != 0 && key != dropHover) event("DROP_ENTER", key, p, 0);
            dropHover = key;
            return 1;
        }

        private int drop(Pointer context, int x, int y, int time) {
            int key = dropAt(context, global(new Point(x, y)));
            if (key == 0) return 0;
            drops.put(context, key);
            GTK.gtk_drag_get_data(window, context, uriTarget, time);
            return 1;
        }

        private void receive(Pointer context, Pointer selection, int time) {
            Integer key = drops.remove(context);
            Sprite sprite = sprites.get(key == null ? 0 : key);
            List<String> paths = new ArrayList<>();
            int size = GTK.gtk_selection_data_get_length(selection);
            if (sprite != null && sprite.bounds != null && (sprite.flags & FILE_DROP) != 0
                    && size > 0 && size <= MAX_DROP_BYTES) {
                Pointer uris = GTK.gtk_selection_data_get_uris(selection);
                if (uris != null) {
                    try {
                        for (String value : uris.getStringArray(0, "UTF-8")) {
                            try {
                                URI uri = new URI(value);
                                String host = uri.getAuthority(), path = uri.getPath();
                                if ("file".equalsIgnoreCase(uri.getScheme()) && (host == null || host.equalsIgnoreCase("localhost"))
                                        && path != null && path.startsWith("/") && path.indexOf(0) < 0) paths.add(path);
                            } catch (java.net.URISyntaxException ignored) { }
                        }
                    } finally { GLib.LIB.g_strfreev(uris); }
                }
            }
            if (!paths.isEmpty()) send("DROP", key, Base64.getEncoder().encodeToString(
                    String.join("\0", paths).getBytes(StandardCharsets.UTF_8)));
            GTK.gtk_drag_finish(context, paths.isEmpty() ? 0 : 1, 0, time);
        }

        @Override public void close() {
            if (leaveTimer != null) leaveTimer.cancel();
            if (geometryChanged != null) OBJECT.g_signal_handler_disconnect(monitor, geometryChanged);
            if (screen != null && !closing) {
                try (Variant ignored = gnomeCall("Unregister", "(" + SessionBus.quote(title) + ",)")) {
                    send("WORK_AREA_REMOVED", token);
                } catch (RuntimeException e) { System.err.println(e.getMessage()); }
            }
            GTK.gtk_widget_destroy(window);
            OBJECT.g_object_unref(monitor);
            signals.clear();
        }
    }
}
