package com.group_finity.mascot.wayland;

import com.group_finity.mascot.generic.GenericNativeImage;
import com.group_finity.mascot.Mascot;
import com.group_finity.mascot.linux.LinuxHelper;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.io.File;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/** Native layer surfaces live in a GTK Wayland renderer on a dedicated thread inside the JVM.
 *  Swing windows use WLToolkit. Sprite updates are delivered through an in-memory queue instead
 *  of a binary pipe to a subprocess. */
public final class WaylandDesktop {
    private static final Logger LOG = Logger.getLogger(WaylandDesktop.class.getName());
    private static final AtomicInteger NEXT_ID = new AtomicInteger();
    private static final Map<Integer, WaylandWindow> WINDOWS = new ConcurrentHashMap<>();
    private static final Map<Integer, SpriteUpdate> PENDING = new ConcurrentHashMap<>();
    private static final Map<String, ScreenArea> WORK_AREAS = new ConcurrentHashMap<>();
    private static volatile Point pointer;
    private static volatile int buttons;
    private static volatile boolean running;
    private static volatile boolean gnomeOverlay;
    private static volatile Runnable gnomeControls;
    private static WaylandRenderer renderer;
    private static Thread rendererThread;
    private static volatile CompletableFuture<StartResult> startupFuture;

    private WaylandDesktop() {}

    /** The result of {@link #start()}: whether the renderer is ready, whether GNOME Shell is used,
     *  and any startup error. */
    public static final class StartResult {
        final boolean ready;
        final boolean gnomeOverlay;
        final Throwable error;
        StartResult(boolean ready, boolean gnomeOverlay, Throwable error) {
            this.ready = ready;
            this.gnomeOverlay = gnomeOverlay;
            this.error = error;
        }
    }

    /** Callbacks delivered from the renderer thread. The renderer never blocks waiting for
     *  the application; UI events are dispatched on the Swing EDT. */
    private static final class DesktopCallbacks implements WaylandRenderer.Callbacks {
        @Override public void onReady(boolean gnome) {
            WaylandDesktop.gnomeOverlay = gnome;
        }

        @Override public void onError(Throwable error) {
            LOG.log(Level.WARNING, "Wayland renderer error", error);
            if (startupFuture != null && !startupFuture.isDone()) {
                startupFuture.completeExceptionally(error);
            }
        }

        @Override public void onPointer(int spriteId, String type, int localX, int localY,
                                        int globalX, int globalY, int button) {
            if (!type.equals("ESCAPE") && !type.startsWith("FILE_DRAG_")) {
                pointer = new Point(globalX, globalY);
            }
            if (type.equals("PRESS")) buttons |= 1 << button;
            if (type.equals("RELEASE")) buttons &= ~(1 << button);
            WaylandWindow window = WINDOWS.get(spriteId);
            if (window != null) {
                SwingUtilities.invokeLater(() -> window.input(type, localX, localY, globalX, globalY, button));
            }
        }

        @Override public void onWorkArea(String token, Rectangle screen, Rectangle work) {
            WORK_AREAS.put(token, new ScreenArea(screen, work));
        }

        @Override public void onWorkAreaRemoved(String token) {
            WORK_AREAS.remove(token);
        }

        @Override public void onGnomeControls() {
            Runnable open = gnomeControls;
            if (open != null) SwingUtilities.invokeLater(open);
        }

        @Override public void onFileDrop(int spriteId, String[] paths) {
            WaylandWindow window = WINDOWS.get(spriteId);
            if (window != null) {
                SwingUtilities.invokeLater(() -> window.filesDropped(String.join("\0", paths)));
            }
        }
    }

    public static boolean enabled() { return Boolean.getBoolean("neuropet.wayland"); }

    public static Point pointer() { return pointer; }

    public static boolean registerGnomeControls(Runnable open) {
        if (!gnomeOverlay) return false;
        gnomeControls = open;
        return true;
    }

    public static Rectangle workArea(Rectangle monitor) {
        for (ScreenArea area : WORK_AREAS.values()) {
            if (area.monitor.equals(monitor)) return new Rectangle(area.work);
        }
        return null;
    }

    public static boolean buttonDown(int button) { return (buttons & (1 << button)) != 0; }

    public static void setOpacity(Component component, int opacity) {
        ((WaylandWindow) component).setOpacity(opacity);
    }

    public static void placeBehind(Component component) { ((WaylandWindow) component).setBehind(); }

    public static void setFileDrag(Component component, File file, Rectangle area, Consumer<Boolean> state) {
        LinuxHelper.FileDrag drag = file != null && !area.isEmpty()
                ? new LinuxHelper.FileDrag(area, file.toURI().toASCIIString()) : null;
        ((WaylandWindow) component).setFileDrag(drag, state);
    }

    public static boolean registerFileDrop(Component component, Mascot mascot) {
        if (!(component instanceof WaylandWindow)) return false;
        ((WaylandWindow) component).setDropTargetMascot(mascot);
        return true;
    }

    public static void refreshFileDropTargets() {
        for (WaylandWindow window : WINDOWS.values()) window.refreshFileDrop();
    }

    static int add(WaylandWindow window) {
        int id = NEXT_ID.incrementAndGet();
        WINDOWS.put(id, window);
        return id;
    }

    /** Queue a sprite update. Only the latest update per sprite ID is kept. Thread-safe. */
    static void update(int id, Rectangle bounds, GenericNativeImage image, int flags, LinuxHelper.FileDrag drag) {
        if (!running) return;
        PENDING.put(id, new SpriteUpdate(id, bounds, image, flags, drag));
        renderer.update(id, bounds, image, flags, drag);
    }

    /** Hide or dispose a sprite. Thread-safe. */
    static void remove(int id) {
        WINDOWS.remove(id);
        if (!running) return;
        PENDING.put(id, new SpriteUpdate(id, new Rectangle(0, 0, -1, 0), null, 0, null));
        renderer.remove(id);
    }

    /** Start the Wayland renderer on a dedicated platform thread. The returned future completes
     *  when GTK and the initial monitor overlays are ready, or fails with a startup error.
     *  Must be called before any {@link #update} or {@link #remove}. */
    public static CompletableFuture<StartResult> start() {
        if (!enabled()) {
            StartResult result = new StartResult(false, false, null);
            startupFuture = CompletableFuture.completedFuture(result);
            return startupFuture;
        }
        if (!java.awt.Toolkit.getDefaultToolkit().getClass().getName().equals("sun.awt.wl.WLToolkit")) {
            Throwable err = new IllegalStateException("Native Wayland requires a JetBrains Runtime with WLToolkit");
            StartResult result = new StartResult(false, false, err);
            startupFuture = CompletableFuture.completedFuture(result);
            return startupFuture;
        }
        startupFuture = new CompletableFuture<>();
        DesktopCallbacks callbacks = new DesktopCallbacks();
        try {
            renderer = WaylandRenderer.start(callbacks);
            rendererThread = renderer.thread();
            running = true;
            StartResult result = new StartResult(true, gnomeOverlay, null);
            startupFuture.complete(result);
            return startupFuture;
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not start NeuroPet's Wayland renderer", e);
            running = false;
            StartResult result = new StartResult(false, false, e);
            startupFuture.completeExceptionally(e);
            return startupFuture;
        }
    }

    /** Shut down the renderer: stop accepting frames, quit the GTK loop, and wait for the
     *  renderer thread to exit. Called from {@link com.group_finity.mascot.Main#exit()}. */
    public static void shutdown() {
        if (!running) return;
        running = false;
        if (renderer != null) renderer.shutdown();
        PENDING.clear();
        WINDOWS.clear();
        WORK_AREAS.clear();
        pointer = null;
        buttons = 0;
        gnomeOverlay = false;
        gnomeControls = null;
        renderer = null;
        rendererThread = null;
    }

    public static boolean isRunning() { return running; }

    static final class SpriteUpdate {
        final int id;
        final Rectangle bounds;
        final GenericNativeImage image;
        final int flags;
        final LinuxHelper.FileDrag drag;

        SpriteUpdate(int id, Rectangle bounds, GenericNativeImage image, int flags, LinuxHelper.FileDrag drag) {
            this.id = id;
            this.bounds = bounds;
            this.image = image;
            this.flags = flags;
            this.drag = drag;
        }
    }

    private static final class ScreenArea {
        final Rectangle monitor;
        final Rectangle work;

        ScreenArea(Rectangle monitor, Rectangle work) {
            this.monitor = monitor;
            this.work = work;
        }
    }
}
