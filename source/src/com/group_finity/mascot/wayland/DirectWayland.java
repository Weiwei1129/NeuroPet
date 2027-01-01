package com.group_finity.mascot.wayland;

import com.group_finity.mascot.linux.GLib;
import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;

import java.awt.Rectangle;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Direct Wayland connection using protocol descriptions adapted from Shimeji-Desktop. */
final class DirectWayland implements AutoCloseable {
    static final int DESTROY = 1;
    static final int AGAIN = 11;
    private static final NativeLibrary SYMBOLS = NativeLibrary.getInstance("wayland-client");

    interface Events {
        void ready();
        void outputsChanged();
        void failure(Throwable error);
        void enter(Pointer surface, double x, double y);
        void leave();
        void motion(double x, double y);
        void button(int serial, int button, boolean down);
        void scroll(int steps);
        void escape();
    }

    private final Client lib = GLib.open("wayland-client", Client.class);
    final SystemCalls system = GLib.open("c", SystemCalls.class);
    final WaylandLoop loop;
    private final Events events;
    private final WaylandFileTransfer.Handler fileDrop;
    private final Pointer display, registry;
    private final Memory arguments = new Memory(6L * Native.POINTER_SIZE);
    private final Map<Pointer, Listener> listeners = new HashMap<>();
    private final Map<Integer, GlobalInfo> globals = new LinkedHashMap<>();
    final Map<Pointer, Output> outputs = new LinkedHashMap<>();
    private WaylandLoop.Source readSource, writeSource, flushTask;
    private Pointer compositor, layerShell, xdgShell, xdgOutputManager, dataManager, alphaModifier, viewporter, seat, pointer, keyboard;
    private int seatId, seatVersion;
    private double scrollDelta, axisDelta;
    private int axisSteps;
    private boolean initialized, closed;
    private WaylandSubsurfaces buffers;
    WaylandFileTransfer transfer;

    DirectWayland(WaylandLoop loop, Events events, WaylandFileTransfer.Handler fileDrop) {
        this.loop = loop;
        this.events = events;
        this.fileDrop = fileDrop;
        display = lib.wl_display_connect(null);
        if (display == null) {
            arguments.close();
            throw new IllegalStateException("Could not connect to the Wayland compositor");
        }
        registry = create(display, 1, protocolSymbol("wl_registry_interface"), 1, (Object) null);
    }

    void start() {
        listen(registry, (Global) (data, registry, id, name, version) -> {
            globals.put(id, new GlobalInfo(id, name, version));
            if (initialized && name.equals("wl_output")) addOutput(globals.get(id));
            if (initialized && name.equals("wl_seat") && seat == null) bindSeat();
        }, (NumberEvent) (data, registry, id) -> {
            globals.remove(id);
            for (Output output : outputs.values().toArray(new Output[0])) {
                if (output.id == id) {
                    outputs.remove(output.proxy);
                    output.close();
                    events.outputsChanged();
                    break;
                }
            }
            if (seat != null && seatId == id) {
                closeSeat();
                bindSeat();
            }
        });
        readSource = loop.watch(lib.wl_display_get_fd(display), WaylandLoop.IN, this::socketReady);
        sync(this::bindGlobals);
        flush();
    }

    static Pointer protocolSymbol(String name) { return SYMBOLS.getGlobalVariableAddress(name); }

    private void sync(Runnable action) {
        Pointer callback = create(display, 0, protocolSymbol("wl_callback_interface"), 1, (Object) null);
        listen(callback, (NumberEvent) (data, object, serial) -> {
            destroyProxy(object);
            guard(action);
        });
    }

    private void bindGlobals() {
        compositor = bind("wl_compositor", protocolSymbol("wl_compositor_interface"), 4);
        Pointer subcompositor = bind("wl_subcompositor", protocolSymbol("wl_subcompositor_interface"), 1);
        Pointer shm = bind("wl_shm", protocolSymbol("wl_shm_interface"), 1);
        if (compositor == null || subcompositor == null || shm == null || version(compositor) < 3)
            throw new IllegalStateException("Wayland needs wl_compositor v3, wl_subcompositor and wl_shm");
        buffers = new WaylandSubsurfaces(compositor, subcompositor, shm);
        layerShell = bind("zwlr_layer_shell_v1", WlrLayerShellInterfaces.LAYER_SHELL, 4);
        if (layerShell == null) {
            xdgShell = bind("xdg_wm_base", XdgShellInterfaces.XDG_WM_BASE, 1);
            if (xdgShell == null) throw new IllegalStateException("No Layer Shell or xdg-shell available");
            listen(xdgShell, (NumberEvent) (data, shell, serial) -> send(shell, 3, serial));
        }
        xdgOutputManager = bind("zxdg_output_manager_v1", XdgOutputInterfaces.MANAGER, 2);
        dataManager = bind("wl_data_device_manager", protocolSymbol("wl_data_device_manager_interface"), 3);
        alphaModifier = bind("wp_alpha_modifier_v1", AlphaModifierInterfaces.MANAGER, 1);
        viewporter = bind("wp_viewporter", ViewporterInterfaces.VIEWPORTER, 1);
        bindSeat();
        initialized = true;
        for (GlobalInfo global : globals.values()) if (global.name.equals("wl_output")) addOutput(global);
        sync(events::ready);
    }

    boolean isGnome() { return layerShell == null; }
    WaylandSubsurfaces buffers() { return buffers; }

    private Pointer bind(String name, Pointer iface, int maxVersion) {
        for (GlobalInfo global : globals.values())
            if (global.name.equals(name)) return bind(global, iface, maxVersion);
        return null;
    }

    private Pointer bind(GlobalInfo global, Pointer iface, int maxVersion) {
        int version = Math.min(global.version, maxVersion);
        return create(registry, 0, iface, version, global.id, global.name, version, null);
    }

    private void addOutput(GlobalInfo global) {
        guard(() -> {
            Output output = new Output(global);
            outputs.put(output.proxy, output);
        });
    }

    Pointer surface() { return create(compositor, 0, protocolSymbol("wl_surface_interface"), version(compositor), (Object) null); }
    void destroySurface(Pointer surface) { destroy(surface, 0); }

    Pointer alphaSurface(Pointer surface) {
        if (alphaModifier == null) return null;
        return create(alphaModifier, AlphaModifierInterfaces.GET_SURFACE, AlphaModifierInterfaces.SURFACE,
                version(alphaModifier), null, surface);
    }

    void setAlphaMultiplier(Pointer alphaSurface, int opacity) {
        int clamped = Math.max(0, Math.min(255, opacity));
        send(alphaSurface, AlphaModifierInterfaces.SET_MULTIPLIER, clamped * 0x01010101);
    }

    void destroyAlphaSurface(Pointer alphaSurface) { destroy(alphaSurface, AlphaModifierInterfaces.DESTROY); }

    Pointer viewport(Pointer surface) {
        if (viewporter == null) return null;
        return create(viewporter, ViewporterInterfaces.GET_VIEWPORT, ViewporterInterfaces.VIEWPORT,
                version(viewporter), null, surface);
    }

    void setViewport(Pointer viewport, int srcXFixed, int srcYFixed, int srcWFixed, int srcHFixed, int dstW, int dstH) {
        send(viewport, ViewporterInterfaces.SET_SOURCE, srcXFixed, srcYFixed, srcWFixed, srcHFixed);
        send(viewport, ViewporterInterfaces.SET_DESTINATION, dstW, dstH);
    }

    void destroyViewport(Pointer viewport) { destroy(viewport, ViewporterInterfaces.DESTROY); }

    Parent parent(Output output, String title, Runnable configure, Runnable lost) {
        return new Parent(output, title, configure, lost);
    }

    private void bindSeat() {
        for (GlobalInfo global : globals.values()) {
            if (!global.name.equals("wl_seat")) continue;
            seat = bind(global, protocolSymbol("wl_seat_interface"), 5);
            seatId = global.id;
            seatVersion = version(seat);
            listen(seat, (NumberEvent) (data, object, caps) -> guard(() -> capabilities(caps)),
                    (TextEvent) (data, object, name) -> {});
            if (dataManager != null) {
                transfer = new WaylandFileTransfer(this, dataManager, seat);
                transfer.setHandler(fileDrop);
            }
            return;
        }
    }

    private void capabilities(int caps) {
        if ((caps & 1) != 0 && pointer == null) {
            pointer = create(seat, 0, protocolSymbol("wl_pointer_interface"), seatVersion, (Object) null);
            listen(pointer,
                    (Enter) (data, object, serial, surface, x, y) -> guard(() -> events.enter(surface, fixed(x), fixed(y))),
                    (Leave) (data, object, serial, surface) -> guard(events::leave),
                    (Motion) (data, object, time, x, y) -> guard(() -> events.motion(fixed(x), fixed(y))),
                    (Button) (data, object, serial, time, code, state) -> guard(() -> {
                        int button = code == 272 ? 1 : code == 273 ? 3 : code == 274 ? 2 : 0;
                        if (button != 0) events.button(serial, button, state != 0);
                    }),
                    (Axis) (data, object, time, axis, value) -> {
                        if (axis == 0) axisDelta += fixed(value) / 10;
                        if (seatVersion < 5) sendScroll();
                    },
                    (Empty) (data, object) -> sendScroll(),
                    (NumberEvent) (data, object, source) -> {},
                    (AxisStop) (data, object, time, axis) -> { if (axis == 0) scrollDelta = 0; },
                    (AxisStop) (data, object, axis, steps) -> { if (axis == 0) axisSteps += steps; });
        } else if ((caps & 1) == 0 && pointer != null) {
            release(pointer, 1, 3);
            pointer = null;
            events.leave();
        }
        if ((caps & 2) != 0 && keyboard == null) {
            keyboard = create(seat, 1, protocolSymbol("wl_keyboard_interface"), seatVersion, (Object) null);
            listen(keyboard,
                    (Keymap) (data, object, format, fd, size) -> system.close(fd),
                    (KeyEnter) (data, object, serial, surface, keys) -> {},
                    (Leave) (data, object, serial, surface) -> {},
                    (Button) (data, object, serial, time, key, state) -> {
                        if (key == 1 && state != 0) guard(events::escape); // Linux KEY_ESC
                    },
                    (Modifiers) (data, object, serial, depressed, latched, locked, group) -> {},
                    (SizeEvent) (data, object, rate, delay) -> {});
        } else if ((caps & 2) == 0 && keyboard != null) {
            release(keyboard, 0, 3);
            keyboard = null;
        }
    }

    private void sendScroll() {
        if (axisSteps == 0) {
            scrollDelta += axisDelta;
            axisSteps = (int) scrollDelta;
            scrollDelta -= axisSteps;
        }
        int steps = axisSteps;
        axisSteps = 0;
        axisDelta = 0;
        if (steps != 0) guard(() -> events.scroll(steps));
    }

    static double fixed(int value) { return value / 256.0; }

    void guard(Runnable action) {
        if (closed) return;
        try { action.run(); }
        catch (RuntimeException | LinkageError error) { events.failure(error); }
    }

    private int socketReady(int fd, int condition, Pointer userData) {
        if ((condition & WaylandLoop.ERROR) != 0) {
            events.failure(new IllegalStateException("Wayland compositor disconnected"));
            return 0;
        }
        guard(() -> {
            while (lib.wl_display_prepare_read(display) != 0) {
                if (lib.wl_display_dispatch_pending(display) < 0) throw connectionError();
            }
            if (lib.wl_display_read_events(display) < 0 && Native.getLastError() != AGAIN) throw connectionError();
            if (lib.wl_display_dispatch_pending(display) < 0) throw connectionError();
            flush();
        });
        return 1;
    }

    private IllegalStateException connectionError() {
        return new IllegalStateException("Wayland connection failed (" + lib.wl_display_get_error(display) + ")");
    }

    private void queueFlush() {
        if (flushTask == null && !closed) {
            flushTask = loop.later(0, () -> {
                flushTask = null;
                guard(this::flush);
            });
        }
    }

    private void flush() {
        int result = lib.wl_display_flush(display);
        if (result >= 0) {
            if (writeSource != null) writeSource.cancel();
            writeSource = null;
        } else if (Native.getLastError() == AGAIN) {
            if (writeSource == null) writeSource = loop.watch(lib.wl_display_get_fd(display), WaylandLoop.OUT,
                    (fd, condition, userData) -> {
                        writeSource = null;
                        guard(this::flush);
                        return 0;
                    });
        } else throw connectionError();
    }

    void requestFlush() { queueFlush(); }

    Pointer create(Pointer proxy, int opcode, Pointer iface, int version, Object... values) {
        Pointer result = marshal(proxy, opcode, iface, version, 0, values);
        if (result == null) throw new IllegalStateException("Could not create Wayland protocol object");
        return result;
    }

    void send(Pointer proxy, int opcode, Object... values) {
        marshal(proxy, opcode, null, version(proxy), 0, values);
    }

    int version(Pointer proxy) { return lib.wl_proxy_get_version(proxy); }

    private Pointer marshal(Pointer proxy, int opcode, Pointer iface, int version, int flags, Object... values) {
        Memory[] strings = null;
        try {
            for (int i = 0; i < values.length; i++) {
                long offset = (long) i * Native.POINTER_SIZE;
                Object value = values[i];
                if (value instanceof Integer) arguments.setInt(offset, (Integer) value);
                else if (value instanceof String) {
                    if (strings == null) strings = new Memory[values.length];
                    byte[] encoded = ((String) value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    Memory string = strings[i] = new Memory(encoded.length + 1L);
                    string.write(0, encoded, 0, encoded.length);
                    string.setByte(encoded.length, (byte) 0);
                    arguments.setPointer(offset, string);
                } else arguments.setPointer(offset, (Pointer) value);
            }
            Pointer result = lib.wl_proxy_marshal_array_flags(proxy, opcode, iface, version, flags,
                    values.length == 0 ? null : arguments);
            queueFlush();
            return result;
        } finally {
            if (strings != null) for (Memory string : strings) if (string != null) string.close();
        }
    }

    void listen(Pointer proxy, Callback... callbacks) {
        Listener listener = new Listener(callbacks);
        if (lib.wl_proxy_add_listener(proxy, listener.memory, null) != 0) {
            listener.memory.close();
            throw new IllegalStateException("Could not listen to Wayland protocol object");
        }
        listeners.put(proxy, listener);
    }

    void destroy(Pointer proxy, int opcode) {
        marshal(proxy, opcode, null, version(proxy), DESTROY);
        forget(proxy);
    }

    void destroyProxy(Pointer proxy) {
        lib.wl_proxy_destroy(proxy);
        forget(proxy);
    }

    void release(Pointer proxy, int opcode, int since) {
        if (version(proxy) >= since) destroy(proxy, opcode);
        else destroyProxy(proxy);
    }

    private void forget(Pointer proxy) {
        Listener listener = listeners.remove(proxy);
        if (listener != null) listener.memory.close();
    }

    private void closeSeat() {
        if (transfer != null) transfer.close();
        transfer = null;
        if (pointer != null) release(pointer, 1, 3);
        if (keyboard != null) release(keyboard, 0, 3);
        if (seat != null) release(seat, 3, 5);
        pointer = keyboard = seat = null;
        if (!closed) events.leave();
    }

    @Override public void close() {
        closed = true;
        if (flushTask != null) flushTask.cancel();
        if (readSource != null) readSource.cancel();
        if (writeSource != null) writeSource.cancel();
        closeSeat();
        for (Output output : outputs.values()) output.close();
        if (alphaModifier != null) {
            destroy(alphaModifier, AlphaModifierInterfaces.DESTROY);
            alphaModifier = null;
        }
        if (viewporter != null) {
            destroy(viewporter, ViewporterInterfaces.DESTROY);
            viewporter = null;
        }
        if (buffers != null) buffers.close();
        lib.wl_display_flush(display);
        lib.wl_display_disconnect(display);
        for (Listener listener : listeners.values()) listener.memory.close();
        listeners.clear();
        arguments.close();
    }

    final class Output implements AutoCloseable {
        final int id;
        final Pointer proxy, logical;
        int x, y, width, height, scale = 1, transform;
        int lx, ly, lw, lh;
        boolean logicalReady;

        Output(GlobalInfo global) {
            id = global.id;
            proxy = bind(global, protocolSymbol("wl_output_interface"), 4);
            listen(proxy, (Geometry) (data, object, x, y, pw, ph, subpixel, make, model, transform) -> {
                this.x = x; this.y = y; this.transform = transform;
            }, (Mode) (data, object, flags, width, height, refresh) -> {
                if ((flags & 1) != 0) { this.width = width; this.height = height; }
                if (initialized && version(proxy) == 1) events.outputsChanged();
            }, (Empty) (data, object) -> events.outputsChanged(),
                    (NumberEvent) (data, object, value) -> scale = Math.max(1, value),
                    (TextEvent) (data, object, value) -> {}, (TextEvent) (data, object, value) -> {});
            logical = xdgOutputManager == null ? null : create(xdgOutputManager, 1, XdgOutputInterfaces.OUTPUT,
                    version(xdgOutputManager), null, proxy);
            if (logical != null) listen(logical, (SizeEvent) (data, object, x, y) -> { lx = x; ly = y; },
                    (SizeEvent) (data, object, w, h) -> { lw = w; lh = h; },
                    (Empty) (data, object) -> { logicalReady = true; events.outputsChanged(); },
                    (TextEvent) (data, object, name) -> {}, (TextEvent) (data, object, description) -> {});
        }

        Rectangle geometry() {
            if (logicalReady && lw > 0 && lh > 0) return new Rectangle(lx, ly, lw, lh);
            boolean rotated = (transform & 1) != 0;
            return new Rectangle(x, y, (rotated ? height : width) / scale, (rotated ? width : height) / scale);
        }

        @Override public void close() {
            if (logical != null) destroy(logical, 0);
            release(proxy, 0, 3);
        }
    }

    final class Parent implements AutoCloseable {
        final Pointer surface, role, shellSurface;
        final boolean layer;
        int width, height;
        boolean configured;

        Parent(Output output, String title, Runnable configure, Runnable lost) {
            surface = surface();
            layer = !isGnome();
            if (layer) {
                shellSurface = null;
                role = create(layerShell, 0, WlrLayerShellInterfaces.LAYER_SURFACE, version(layerShell),
                        null, surface, output.proxy, 3, "neuropet");
                listen(role, (LayerConfigure) (data, object, serial, width, height) -> guard(() -> {
                    send(role, 6, serial);
                    this.width = width; this.height = height; configured = true;
                    configure.run();
                }), (Empty) (data, object) -> guard(lost));
                send(role, 0, 0, 0);
                send(role, 1, 15);
                send(role, 2, -1);
            } else {
                shellSurface = create(xdgShell, 2, XdgShellInterfaces.XDG_SURFACE, 1, null, surface);
                role = create(shellSurface, 1, XdgShellInterfaces.XDG_TOPLEVEL, 1, (Object) null);
                listen(shellSurface, (NumberEvent) (data, object, serial) -> guard(() -> {
                    send(shellSurface, 4, serial);
                    configured = true;
                    configure.run();
                }));
                listen(role, (TopConfigure) (data, object, width, height, states) -> {},
                        (Empty) (data, object) -> guard(lost));
                send(role, 2, title);
                send(role, 3, "neuropet");
            }
            buffers.input(surface, new int[0], 0);
            buffers.commit(surface);
        }

        void keys(boolean enabled) { if (layer) send(role, 4, enabled ? 1 : 0); }

        @Override public void close() {
            destroy(role, layer ? 7 : 0);
            if (shellSurface != null) destroy(shellSurface, 0);
            destroySurface(surface);
        }
    }

    private static final class Listener {
        final Callback[] callbacks;
        final Memory memory;
        Listener(Callback[] callbacks) {
            this.callbacks = callbacks;
            memory = new Memory((long) callbacks.length * Native.POINTER_SIZE);
            for (int i = 0; i < callbacks.length; i++)
                memory.setPointer((long) i * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(callbacks[i]));
        }
    }

    private static final class GlobalInfo {
        final int id, version;
        final String name;
        GlobalInfo(int id, String name, int version) { this.id = id; this.name = name; this.version = version; }
    }

    public interface Client extends WaylandSubsurfaces.Client {
        Pointer wl_display_connect(String name);
        void wl_display_disconnect(Pointer display);
        int wl_display_get_fd(Pointer display);
        int wl_display_get_error(Pointer display);
        int wl_display_prepare_read(Pointer display);
        int wl_display_read_events(Pointer display);
        int wl_display_dispatch_pending(Pointer display);
        int wl_display_flush(Pointer display);
    }
    public interface SystemCalls extends Library {
        int pipe2(int[] fds, int flags);
        int fcntl(int fd, int command, int argument);
        NativeLong read(int fd, Pointer bytes, NativeLong count);
        NativeLong write(int fd, Pointer bytes, NativeLong count);
        int close(int fd);
    }

    public interface Global extends Callback { void invoke(Pointer data, Pointer object, int id, String name, int v); }
    public interface Empty extends Callback { void invoke(Pointer data, Pointer object); }
    public interface NumberEvent extends Callback { void invoke(Pointer data, Pointer object, int number); }
    public interface TextEvent extends Callback { void invoke(Pointer data, Pointer object, String text); }
    public interface ObjectEvent extends Callback { void invoke(Pointer data, Pointer object, Pointer related); }
    public interface SizeEvent extends Callback { void invoke(Pointer data, Pointer object, int x, int y); }
    public interface Geometry extends Callback {
        void invoke(Pointer data, Pointer object, int x, int y, int pw, int ph, int subpixel, String make, String model, int transform);
    }
    public interface Mode extends Callback { void invoke(Pointer data, Pointer object, int flags, int w, int h, int hz); }
    public interface LayerConfigure extends Callback { void invoke(Pointer data, Pointer object, int serial, int w, int h); }
    public interface TopConfigure extends Callback { void invoke(Pointer data, Pointer object, int w, int h, Pointer states); }
    public interface Enter extends Callback { void invoke(Pointer data, Pointer object, int serial, Pointer surface, int x, int y); }
    public interface Leave extends Callback { void invoke(Pointer data, Pointer object, int serial, Pointer surface); }
    public interface Motion extends Callback { void invoke(Pointer data, Pointer object, int time, int x, int y); }
    public interface Button extends Callback { void invoke(Pointer data, Pointer object, int serial, int time, int code, int state); }
    public interface Axis extends Callback { void invoke(Pointer data, Pointer object, int time, int axis, int value); }
    public interface AxisStop extends Callback { void invoke(Pointer data, Pointer object, int first, int second); }
    public interface Keymap extends Callback { void invoke(Pointer data, Pointer object, int format, int fd, int size); }
    public interface KeyEnter extends Callback { void invoke(Pointer data, Pointer object, int serial, Pointer surface, Pointer keys); }
    public interface Modifiers extends Callback {
        void invoke(Pointer data, Pointer object, int serial, int depressed, int latched, int locked, int group);
    }
}
