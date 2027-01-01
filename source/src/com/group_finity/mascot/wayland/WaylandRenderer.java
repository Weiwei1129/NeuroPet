package com.group_finity.mascot.wayland;

import com.group_finity.mascot.generic.GenericNativeImage;
import com.group_finity.mascot.linux.GLib;
import com.group_finity.mascot.linux.LinuxHelper;
import com.group_finity.mascot.linux.SessionBus;
import com.group_finity.mascot.linux.SessionBus.Variant;
import com.sun.jna.Memory;
import com.sun.jna.Pointer;

import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Wayland renderer running on a dedicated platform thread inside the NeuroPet JVM.
 * The Wayland socket, sprite updates, and GNOME extension signals share one loop.
 * <p>
 * All native overlay calls happen on this thread. Input events are reported back to the
 * application through {@link Callbacks}, which dispatches them on the Swing EDT.
 */
public final class WaylandRenderer implements Runnable {
    private static final Logger LOG = Logger.getLogger(WaylandRenderer.class.getName());
    private static final int MENU = 1, FILE_DROP = 2, CLICK_THROUGH = 4, DRAG_FILE = 8, BEHIND = 16;
    private static final long FRAME_INTERVAL = TimeUnit.MILLISECONDS.toNanos(33);
    private static final String GNOME = "org.neuropet.GnomeOverlay", GNOME_PATH = "/org/neuropet/GnomeOverlay";

    /** Called from the renderer thread to deliver events to the application. */
    public interface Callbacks {
        void onReady(boolean gnomeOverlay);
        void onError(Throwable error);
        void onPointer(int spriteId, String type, int localX, int localY, int globalX, int globalY, int button);
        void onWorkArea(String token, Rectangle screen, Rectangle work);
        void onWorkAreaRemoved(String token);
        void onGnomeControls();
        void onFileDrop(int spriteId, String[] paths);
    }

    private final Callbacks callbacks;
    private volatile WaylandLoop directLoop;
    private DirectWayland direct;
    private boolean directFramesScheduled;
    private Overlay pointerOverlay;
    private Pointer pointerSurface;
    private Point pointerPosition;
    private final OverlayNative.Cairo cairo = GLib.open("cairo", OverlayNative.Cairo.class);
    private static final int[] EMPTY_MASK = new int[0];
    private final Map<GenericNativeImage, int[]> maskCache = new WeakHashMap<>();
    private final Map<Integer, Sprite> sprites = new TreeMap<>();
    private final Map<Pointer, Overlay> overlays = new LinkedHashMap<>();
    private final Map<Integer, Integer> pressed = new LinkedHashMap<>();
    private final Map<Integer, Frame> pending = new LinkedHashMap<>();
    private long nextFrameTime = System.nanoTime();
    private SessionBus gnome;
    private WaylandSubsurfaces subsurfaces;
    private volatile Throwable renderingFailure;
    private WaylandLoop.Source monitorTimer;
    private int activeMenu;
    private long nextRevision;
    private volatile boolean closed;
    private Thread thread;
    private volatile boolean ready;

    Thread thread() { return thread; }

    private WaylandRenderer(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    /** Start the renderer on a dedicated thread and await readiness. */
    static WaylandRenderer start(Callbacks callbacks) throws IOException {
        WaylandRenderer renderer = new WaylandRenderer(callbacks);
        renderer.thread = new Thread(renderer, "NeuroWaylandRenderer");
        renderer.thread.setDaemon(true);
        renderer.thread.start();
        // Wait for the renderer to signal readiness (or failure) on its own thread.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!renderer.ready && renderer.renderingFailure == null && renderer.thread.isAlive()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                renderer.shutdown();
                throw new IOException("Wayland renderer did not become ready in time");
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                renderer.shutdown();
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for Wayland renderer", e);
            }
        }
        if (renderer.renderingFailure != null)
            throw new IOException("Wayland renderer failed to start: " + renderer.renderingFailure.getMessage(),
                    renderer.renderingFailure);
        if (!renderer.ready) throw new IOException("Wayland renderer thread stopped before becoming ready");
        return renderer;
    }

    /** Submit a sprite update from the application thread. */
    void update(int id, Rectangle bounds, GenericNativeImage image, int flags, LinuxHelper.FileDrag drag) {
        synchronized (pending) {
            Frame previous = pending.get(id);
            if (previous != null && previous.same(bounds, image, flags, drag)) return;
            pending.put(id, new Frame(id, bounds, image, flags, drag));
        }
        wakeDirectFrames();
    }

    /** Hide or dispose a sprite from the application thread. */
    void remove(int id) {
        synchronized (pending) {
            pending.put(id, new Frame(id, new Rectangle(0, 0, -1, 0), null, 0, null));
        }
        wakeDirectFrames();
    }

    /** Stop on the renderer thread and wait for native resources to be released. */
    void shutdown() {
        closed = true;
        WaylandLoop loop = directLoop;
        if (loop != null) loop.later(0, loop::quit);
        Thread rendererThread = thread;
        if (rendererThread != null && rendererThread != Thread.currentThread()) {
            long deadline = System.currentTimeMillis() + 5000;
            while (rendererThread.isAlive() && System.currentTimeMillis() < deadline) {
                try { rendererThread.join(100); } catch (InterruptedException ignored) { }
            }
        }
    }

    private void connectGnome(Runnable ownerLost) {
        SessionBus bus = new SessionBus();
        try {
            String owner = bus.owner(GNOME);
            bus.subscribe(owner, GNOME, null, GNOME_PATH, null, this::gnomeSignal);
            bus.watchOwner(GNOME, ownerLost);
            gnome = bus;
        } catch (RuntimeException e) {
            bus.close();
            throw new IllegalStateException("Enable the NeuroPet Overlay GNOME Shell extension, or use a compositor with zwlr_layer_shell_v1.", e);
        }
    }

    private WaylandLoop.Source schedule(int delay, Runnable work) {
        WaylandLoop loop = directLoop;
        return loop == null ? null : loop.later(delay, () -> direct.guard(work));
    }

    private void fail(Throwable failure) {
        if (renderingFailure == null) renderingFailure = failure;
        if (directLoop != null) directLoop.quit();
    }

    @Override public void run() {
        try (WaylandLoop loop = new WaylandLoop()) {
            directLoop = loop;
            try {
                if (closed) return;
                direct = new DirectWayland(loop, new DirectEvents(), fileDrop);
                direct.start();
                if (!closed && renderingFailure == null) loop.run();
            } finally {
                try {
                    close();
                } finally {
                    if (direct != null) direct.close();
                    directLoop = null;
                }
            }
        } catch (RuntimeException | LinkageError e) {
            renderingFailure = e;
        } finally {
            closed = true;
            if (renderingFailure != null) callbacks.onError(renderingFailure);
        }
    }

    private void wakeDirectFrames() {
        if (!ready || closed) return;
        synchronized (pending) {
            if (!directFramesScheduled && !pending.isEmpty()) {
                directFramesScheduled = true;
                long remaining = nextFrameTime - System.nanoTime();
                int delay = remaining <= 0 ? 0 : (int) (1 + TimeUnit.NANOSECONDS.toMillis(remaining - 1));
                schedule(delay, () -> {
                    applyFrames();
                    synchronized (pending) { directFramesScheduled = false; }
                    wakeDirectFrames();
                });
            }
        }
    }

    private final class DirectEvents implements DirectWayland.Events {
        @Override public void ready() {
            subsurfaces = direct.buffers();
            if (direct.isGnome()) connectGnome(() -> fail(new IllegalStateException("GNOME overlay extension disconnected")));
            monitors(10);
        }

        @Override public void outputsChanged() {
            if (subsurfaces != null) scheduleMonitors(10);
        }

        @Override public void failure(Throwable error) { fail(error); }

        @Override public void enter(Pointer surface, double x, double y) {
            pointerSurface = surface;
            pointerOverlay = overlayAt(surface);
            motion(x, y);
        }

        @Override public void leave() {
            if (pointerOverlay != null && pointerPosition != null) {
                event("EXIT", pointerOverlay.hovered, pointerPosition, 0);
                pointerOverlay.hovered = 0;
            }
            pointerSurface = null;
            pointerOverlay = null;
        }

        @Override public void motion(double x, double y) {
            if (pointerOverlay == null) return;
            Point local = pointerOverlay.childOffset(pointerSurface, (int) Math.floor(x), (int) Math.floor(y));
            pointerPosition = pointerOverlay.global(local);
            pointerOverlay.pointerMotion(local, pointerPosition);
        }

        @Override public void button(int serial, int button, boolean down) {
            if (pointerOverlay != null && pointerPosition != null) {
                Point local = new Point(pointerPosition);
                Rectangle bounds = pointerOverlay.geometry();
                local.translate(-bounds.x, -bounds.y);
                pointerOverlay.buttonAt(local, pointerPosition, button, down, pointerSurface, serial);
            } else if (!down && pointerPosition != null) {
                Integer id = pressed.remove(button);
                event("RELEASE", id == null ? 0 : id, pointerPosition, button);
            }
        }

        @Override public void scroll(int steps) {
            if (pointerPosition != null && activeMenu != 0 && at(pointerPosition) == activeMenu)
                event("SCROLL", activeMenu, pointerPosition, steps);
        }

        @Override public void escape() { escapeMenu(); }
    }

    private Overlay overlayAt(Pointer surface) {
        if (surface == null) return null;
        for (Overlay overlay : overlays.values()) {
            if ((overlay.parent != null && surface.equals(overlay.parent.surface))
                    || overlay.eventWindows.containsKey(surface)) return overlay;
        }
        return null;
    }

    private final WaylandFileTransfer.Handler fileDrop = new WaylandFileTransfer.Handler() {
        @Override public int target(Pointer surface, double x, double y) {
            Overlay overlay = overlayAt(surface);
            if (overlay == null) return 0;
            int id = at(overlay.global(overlay.childOffset(surface, (int) Math.floor(x), (int) Math.floor(y))));
            Sprite sprite = sprites.get(id);
            return sprite != null && (sprite.flags & FILE_DROP) != 0 ? id : 0;
        }

        @Override public void enter(int id) {
            Sprite sprite = sprites.get(id);
            if (sprite != null && sprite.bounds != null) event("DROP_ENTER", id, sprite.bounds.getLocation(), 0);
        }

        @Override public boolean drop(int id, String[] paths) {
            Sprite sprite = sprites.get(id);
            if (sprite == null || sprite.bounds == null || (sprite.flags & FILE_DROP) == 0) return false;
            callbacks.onFileDrop(id, paths);
            return true;
        }

        @Override public void ended(int id) { callbacks.onPointer(id, "FILE_DRAG_END", 0, 0, 0, 0, 0); }
    };

    private void checkReady() {
        if (ready || overlays.isEmpty()) return;
        for (Overlay overlay : overlays.values()) if (!overlay.parentDrawn) return;
        ready = true;
        callbacks.onReady(gnome != null);
        wakeDirectFrames();
    }

    private void applyFrames() {
        Map<Integer, Frame> batch;
        synchronized (pending) {
            batch = new LinkedHashMap<>(pending);
            pending.clear();
            nextFrameTime = System.nanoTime() + FRAME_INTERVAL;
        }
        for (Map.Entry<Integer, Frame> entry : batch.entrySet()) {
            int id = entry.getKey();
            Frame frame = entry.getValue();
            Sprite sprite = sprites.get(id);
            if (frame.bounds.width < 0) {
                if (sprite != null) sprite.close();
                sprites.remove(id);
                if (activeMenu == id) activeMenu = 0;
            } else {
                sprite = sprites.computeIfAbsent(id, Sprite::new);
                sprite.update(frame);
                if ((frame.flags & MENU) != 0 && sprite.bounds != null) activeMenu = id;
                else if (activeMenu == id) activeMenu = 0;
            }
        }
        for (Overlay overlay : overlays.values()) overlay.presentSubsurfaces();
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

    private void event(String type, int id, Point point, int button) {
        Sprite sprite = sprites.get(id);
        Rectangle r = sprite == null ? null : sprite.bounds;
        if (r != null) {
            callbacks.onPointer(id, type, point.x - r.x, point.y - r.y, point.x, point.y, button);
        } else if (type.equals("PRESS") || type.equals("RELEASE") || type.equals("DRAG")) {
            callbacks.onPointer(0, type, 0, 0, point.x, point.y, button);
        }
    }

    private void escapeMenu() {
        Sprite menu = sprites.get(activeMenu);
        if (menu != null && menu.bounds != null) event("ESCAPE", activeMenu, menu.bounds.getLocation(), 0);
    }

    private void scheduleMonitors(int retries) {
        if (monitorTimer != null) monitorTimer.cancel();
        monitorTimer = schedule(150, () -> {
            monitorTimer = null;
            monitors(retries);
        });
    }

    private void monitors(int retries) {
        List<Pointer> current = new ArrayList<>();
        for (DirectWayland.Output output : direct.outputs.values())
            if (!output.geometry().isEmpty()) current.add(output.proxy);
        for (Pointer monitor : new ArrayList<>(overlays.keySet())) {
            if (!current.contains(monitor)) overlays.remove(monitor).close();
        }
        boolean retry = false;
        for (Pointer monitor : current) {
            try {
                Overlay overlay = overlays.get(monitor);
                if (overlay == null) overlays.put(monitor, new Overlay(monitor));
                else if (gnome != null) overlay.register();
                else if (overlay.parentDrawn) overlay.configure(false);
            } catch (IllegalStateException e) {
                if (retries > 0 && String.valueOf(e.getMessage()).contains(GNOME + ".InvalidOverlay")) retry = true;
                else if (!ready) fail(e);
                else LOG.log(Level.WARNING, "Could not position NeuroPet overlay: " + e.getMessage());
            }
        }
        if (retry) scheduleMonitors(retries - 1);
        for (Overlay overlay : overlays.values()) overlay.schedulePresent();
    }

    private Variant gnomeCall(String method, String parameters) {
        return gnome.call(GNOME, GNOME_PATH, GNOME, method, parameters, 2000);
    }

    private void gnomeSignal(Pointer conn, String sender, String path, String iface, String signal, Pointer args, Pointer data) {
        switch (signal) {
            case "OpenControls": callbacks.onGnomeControls(); break;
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

    void close() {
        closed = true;
        if (monitorTimer != null) monitorTimer.cancel();
        for (Overlay overlay : overlays.values()) overlay.close();
        overlays.clear();
        for (Sprite sprite : sprites.values()) sprite.close();
        sprites.clear();
        maskCache.clear();
        if (gnome != null) gnome.close();
    }

    private static final class Frame {
        final int id;
        final Rectangle bounds;
        final GenericNativeImage image;
        final int flags;
        final LinuxHelper.FileDrag drag;

        Frame(int id, Rectangle bounds, GenericNativeImage image, int flags, LinuxHelper.FileDrag drag) {
            this.id = id;
            this.bounds = new Rectangle(bounds);
            this.image = image;
            this.flags = flags;
            this.drag = drag;
        }

        boolean same(Rectangle bounds, GenericNativeImage image, int flags, LinuxHelper.FileDrag drag) {
            return this.bounds.equals(bounds) && this.image == image && this.flags == flags && this.drag == drag;
        }
    }

    private final class Sprite implements AutoCloseable {
        final int id;
        Rectangle bounds;
        int flags, width, height;
        long revision, maskRevision;
        private long surfaceRevision;
        Memory bytes;
        Pointer surface;
        LinuxHelper.FileDrag drag;
        int[] mask = EMPTY_MASK;
        private GenericNativeImage lastImage;
        int[] lastPixels; // pixel data last committed for this sprite
        private boolean maskValid;

        Sprite(int id) { this.id = id; }

        void update(Frame frame) {
            bounds = frame.bounds.isEmpty() ? null : frame.bounds;
            flags = frame.flags;
            drag = frame.drag;
            if (frame.image == null) return;
            boolean needsMask = (flags & (CLICK_THROUGH | MENU)) == 0;
            if (!needsMask && maskValid) {
                mask = EMPTY_MASK;
                maskValid = false;
            }
            if (frame.image == lastImage && lastPixels != null) {
                if (needsMask && !maskValid) updateMask(frame.image, lastPixels);
                return;
            }
            BufferedImage original = frame.image.getManagedImage();
            int newWidth = original.getWidth();
            int newHeight = original.getHeight();
            if (original.getType() != BufferedImage.TYPE_INT_ARGB_PRE) {
                BufferedImage converted = new BufferedImage(newWidth, newHeight, BufferedImage.TYPE_INT_ARGB_PRE);
                Graphics2D graphics = converted.createGraphics();
                try {
                    graphics.drawImage(original, 0, 0, null);
                } finally {
                    graphics.dispose();
                }
                original = converted;
            }
            int[] pixels = argbPrePixels(original, newWidth, newHeight);
            boolean dimsChanged = lastPixels == null || newWidth != width || newHeight != height;
            if (!dimsChanged && Arrays.equals(lastPixels, pixels)) {
                lastImage = frame.image;
                if (needsMask && !maskValid) updateMask(frame.image, lastPixels);
                return;
            }
            if (dimsChanged) {
                releaseSurface();
                width = newWidth;
                height = newHeight;
            }
            lastImage = frame.image;
            lastPixels = pixels;
            revision = ++nextRevision;
            if (needsMask) updateMask(frame.image, pixels);
        }

        private void updateMask(GenericNativeImage image, int[] pixels) {
            int[] next = maskCache.get(image);
            if (next == null) {
                next = buildMask(pixels, width, height);
                maskCache.put(image, next);
            }
            if (!maskValid || (mask != next && !Arrays.equals(mask, next))) {
                mask = next;
                maskRevision = ++nextRevision;
            }
            maskValid = true;
        }

        Pointer cairoSurface() {
            if (lastPixels == null) return null;
            if (surface == null) {
                bytes = new Memory((long) lastPixels.length * Integer.BYTES);
                surface = cairo.cairo_image_surface_create_for_data(bytes, 0, width, height, width * 4);
                if (cairo.cairo_surface_status(surface) != 0) {
                    releaseSurface();
                    return null;
                }
                surfaceRevision = -1;
            }
            if (surfaceRevision != revision) {
                cairo.cairo_surface_flush(surface);
                bytes.write(0, lastPixels, 0, lastPixels.length);
                cairo.cairo_surface_mark_dirty(surface);
                surfaceRevision = revision;
            }
            return surface;
        }

        boolean visible() { return bounds != null && lastPixels != null && (flags >>> 8) != 0; }
        boolean interactive() { return (flags & CLICK_THROUGH) == 0; }

        boolean hit(Point p) {
            if (!visible() || !interactive() || !bounds.contains(p)) return false;
            if (id == activeMenu) return true;
            int x = (int) ((long) (p.x - bounds.x) * width / bounds.width);
            int y = (int) ((long) (p.y - bounds.y) * height / bounds.height);
            if (x < 0 || x >= width || y < 0 || y >= height) return false;
            return (lastPixels[y * width + x] >>> 24) != 0;
        }

        private void releaseSurface() {
            if (surface != null) cairo.cairo_surface_destroy(surface);
            if (bytes != null) bytes.close();
            surface = null;
            bytes = null;
            surfaceRevision = 0;
        }

        @Override public void close() {
            releaseSurface();
            lastImage = null;
            lastPixels = null;
            mask = EMPTY_MASK;
            maskValid = false;
        }
    }

    private static int[] buildMask(int[] pixels, int width, int height) {
        int[] buf = new int[256];
        int len = 0;
        int[] prevActive = new int[16];
        int[] curActive = new int[16];
        int prevCount = 0;
        int curCount = 0;
        for (int y = 0; y < height; y++) {
            int rowOffset = y * width;
            int start = -1;
            for (int x = 0; x <= width; x++) {
                boolean visible = x < width && (pixels[rowOffset + x] >>> 24) != 0;
                if (visible && start < 0) start = x;
                if (!visible && start >= 0) {
                    int runW = x - start;
                    int idx = -1;
                    for (int p = 0; p < prevCount; p++) {
                        int cand = prevActive[p];
                        if (buf[cand] == start && buf[cand + 2] == runW) {
                            idx = cand;
                            break;
                        }
                    }
                    if (idx >= 0) {
                        buf[idx + 3]++;
                    } else {
                        if (len + 4 > buf.length) buf = Arrays.copyOf(buf, buf.length * 2);
                        idx = len;
                        buf[len++] = start;
                        buf[len++] = y;
                        buf[len++] = runW;
                        buf[len++] = 1;
                    }
                    if (curCount == curActive.length) curActive = Arrays.copyOf(curActive, curActive.length * 2);
                    curActive[curCount++] = idx;
                    start = -1;
                }
            }
            int[] tmp = prevActive;
            prevActive = curActive;
            curActive = tmp;
            prevCount = curCount;
            curCount = 0;
        }
        return len == 0 ? EMPTY_MASK : Arrays.copyOf(buf, len);
    }

    private static int[] argbPrePixels(BufferedImage image, int width, int height) {
        if (image.getType() == BufferedImage.TYPE_INT_ARGB_PRE
                && image.getRaster().getDataBuffer() instanceof DataBufferInt
                && image.getRaster().getSampleModel() instanceof SinglePixelPackedSampleModel) {
            DataBufferInt db = (DataBufferInt) image.getRaster().getDataBuffer();
            SinglePixelPackedSampleModel sm = (SinglePixelPackedSampleModel) image.getRaster().getSampleModel();
            if (sm.getScanlineStride() == width && db.getOffset() == 0 && db.getData().length == width * height) {
                return db.getData();
            }
        }
        return (int[]) image.getRaster().getDataElements(0, 0, width, height, null);
    }

    private static class Drag {
        final Rectangle area;
        final String uri;
        Drag(Rectangle area, String uri) { this.area = area; this.uri = uri; }
    }

    private final class Overlay implements AutoCloseable {
        final Pointer monitor;
        final String token, title;
        final Map<Integer, SpriteSurface> children = new HashMap<>();
        final Map<Pointer, SpriteSurface> eventWindows = new HashMap<>();
        List<Integer> stacking = new ArrayList<>();
        Rectangle area, screen;
        int[] inputRectangles = new int[256];
        int inputLength;
        private Memory inputMemory;
        boolean parentDrawn;
        WaylandLoop.Source presentTask;
        DirectWayland.Parent parent;
        final List<WaylandSubsurfaces.Buffer> hostBuffers = new ArrayList<>();
        WaylandSubsurfaces.Buffer hostBuffer;
        DragStart dragStart;
        int hovered;
        boolean keyboard;

        Overlay(Pointer monitor) {
            this.monitor = monitor;
            token = gnome == null ? null : UUID.randomUUID().toString().replace("-", "");
            title = token == null ? null : "NeuroPet overlay " + token;
            if (gnome != null) register();
            parent = direct.parent(direct.outputs.get(monitor), title, () -> configure(true), this::parentClosed);
        }

        private void parentClosed() {
            parentDrawn = false;
            schedule(0, () -> {
                if (overlays.remove(monitor, this)) close();
                if (direct.outputs.containsKey(monitor)) scheduleMonitors(10);
            });
        }

        Rectangle physical() {
            DirectWayland.Output output = direct.outputs.get(monitor);
            return output == null ? new Rectangle() : output.geometry();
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
            callbacks.onWorkArea(token, screen, work);
            if (parent != null && parent.configured) configure(false);
        }

        private void configure(boolean acked) {
            if (parent.layer) {
                Rectangle bounds = physical();
                if (parent.width > 0) bounds.width = parent.width;
                if (parent.height > 0) bounds.height = parent.height;
                area = bounds;
            }
            Rectangle bounds = geometry();
            if (bounds.isEmpty()) return;
            boolean resize = hostBuffer == null || hostBuffer.width != bounds.width || hostBuffer.height != bounds.height;
            if (resize) {
                hostBuffer = subsurfaces.buffer(bounds.width, bounds.height, this::releaseHostBuffers);
                hostBuffers.add(hostBuffer);
                subsurfaces.attach(parent.surface, hostBuffer, 1);
                releaseHostBuffers();
            }
            if (resize || acked) {
                subsurfaces.commit(parent.surface);
                direct.requestFlush();
            }
            parentDrawn = true;
            schedulePresent();
            checkReady();
        }

        private void releaseHostBuffers() {
            for (Iterator<WaylandSubsurfaces.Buffer> it = hostBuffers.iterator(); it.hasNext();) {
                WaylandSubsurfaces.Buffer old = it.next();
                if (old != hostBuffer && !old.busy) {
                    old.close();
                    it.remove();
                }
            }
        }

        private void schedulePresent() {
            if (presentTask != null) return;
            presentTask = schedule(0, () -> {
                presentTask = null;
                presentSubsurfaces();
            });
        }

        private void presentSubsurfaces() {
            DirectWayland.Output output = direct.outputs.get(monitor);
            if (!parentDrawn || renderingFailure != null || output == null) return;
            Rectangle monitorBounds = geometry();
            Pointer host = parent.surface;
            int scale = output.scale;
            try {
                boolean changed = false;
                List<Integer> order = new ArrayList<>();
                for (Sprite sprite : ordered()) {
                    if (!sprite.visible() || !sprite.bounds.intersects(monitorBounds)) continue;
                    SpriteSurface child = children.get(sprite.id);
                    Rectangle visible = sprite.bounds.intersection(monitorBounds);
                    if (child == null) {
                        child = new SpriteSurface(host);
                        children.put(sprite.id, child);
                    }
                    changed |= child.update(sprite, visible, monitorBounds, scale);
                    order.add(sprite.id);
                }
                for (Iterator<Map.Entry<Integer, SpriteSurface>> it = children.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<Integer, SpriteSurface> entry = it.next();
                    if (!order.contains(entry.getKey())) {
                        entry.getValue().close();
                        it.remove();
                    }
                }
                if (!order.equals(stacking)) {
                    Pointer previous = host;
                    for (int id : order) {
                        SpriteSurface child = children.get(id);
                        subsurfaces.place(child.role, previous);
                        previous = child.surface;
                    }
                    stacking = order;
                    changed = true;
                }
                changed |= updateKeyboard(children.containsKey(activeMenu));
                if (changed) {
                    subsurfaces.commit(host);
                    direct.requestFlush();
                }
            } catch (RuntimeException | LinkageError e) {
                fail(e);
            }
        }

        private final class SpriteSurface implements AutoCloseable {
            final Pointer surface, role, alphaModifier, viewport;
            final List<WaylandSubsurfaces.Buffer> buffers = new ArrayList<>(3);
            final Point position = new Point();
            Rectangle crop;
            Pointer region;
            long maskRevision, revision;
            int renderedScale, renderedOpacity, shapeFlags, spriteWidth, spriteHeight;
            boolean positioned, waitingForBuffer;
            private int[] alphaScratch;

            SpriteSurface(Pointer host) {
                surface = direct.surface();
                Pointer createdRole = null, createdAlpha = null, createdViewport = null;
                try {
                    createdRole = subsurfaces.child(surface, host);
                    if (createdRole == null) throw new IllegalStateException("Could not create sprite subsurface");
                    createdAlpha = direct.alphaSurface(surface);
                    createdViewport = direct.viewport(surface);
                } catch (RuntimeException | LinkageError e) {
                    if (createdAlpha != null) direct.destroyAlphaSurface(createdAlpha);
                    if (createdViewport != null) direct.destroyViewport(createdViewport);
                    if (createdRole != null) subsurfaces.destroyChild(createdRole);
                    direct.destroySurface(surface);
                    throw e;
                }
                role = createdRole;
                alphaModifier = createdAlpha;
                viewport = createdViewport;
                eventWindows.put(surface, this);
            }

            boolean update(Sprite sprite, Rectangle view, Rectangle monitorBounds, int scale) {
                int x = view.x - monitorBounds.x, y = view.y - monitorBounds.y;
                Rectangle nextCrop = new Rectangle(view.x - sprite.bounds.x, view.y - sprite.bounds.y,
                        view.width, view.height);
                int opacity = sprite.flags >>> 8;
                int nextShape = (sprite.id == activeMenu ? MENU : 0) | (sprite.flags & CLICK_THROUGH);
                boolean gpuAlpha = alphaModifier != null;
                boolean gpuViewport = viewport != null;
                boolean layoutChanged = !nextCrop.equals(crop)
                        || renderedScale != scale || spriteWidth != sprite.bounds.width
                        || spriteHeight != sprite.bounds.height;
                boolean pixelsChanged = !positioned || revision != sprite.revision
                        || (!gpuViewport && layoutChanged)
                        || (!gpuAlpha && renderedOpacity != opacity);
                boolean viewportChanged = gpuViewport && (!positioned || layoutChanged || revision != sprite.revision);
                boolean alphaChanged = gpuAlpha && (!positioned || renderedOpacity != opacity);
                boolean inputChanged = layoutChanged || maskRevision != sprite.maskRevision || shapeFlags != nextShape;
                if (pixelsChanged) {
                    int bufferWidth = gpuViewport ? sprite.width : view.width * scale;
                    int bufferHeight = gpuViewport ? sprite.height : view.height * scale;
                    WaylandSubsurfaces.Buffer buffer = acquire(bufferWidth, bufferHeight);
                    if (buffer == null) {
                        waitingForBuffer = true;
                        return false;
                    }
                    waitingForBuffer = false;
                    if (gpuViewport) {
                        int[] src = (gpuAlpha || opacity == 255)
                                ? sprite.lastPixels
                                : premultiply(sprite.lastPixels, opacity);
                        buffer.pixels.write(0, src, 0, src.length);
                        subsurfaces.attachViewport(surface, buffer, view.width, view.height);
                    } else {
                        paint(buffer, sprite, nextCrop, scale, gpuAlpha ? 255 : opacity);
                        subsurfaces.attach(surface, buffer, scale);
                    }
                }
                if (viewportChanged) {
                    long maxW = (long) sprite.width << 8;
                    long maxH = (long) sprite.height << 8;
                    int sx = (int) Math.max(0, Math.min(maxW - 1, (long) nextCrop.x * maxW / sprite.bounds.width));
                    int sy = (int) Math.max(0, Math.min(maxH - 1, (long) nextCrop.y * maxH / sprite.bounds.height));
                    int ex = (int) Math.max(sx + 1, Math.min(maxW,
                            ((long) (nextCrop.x + nextCrop.width) * maxW + sprite.bounds.width - 1) / sprite.bounds.width));
                    int ey = (int) Math.max(sy + 1, Math.min(maxH,
                            ((long) (nextCrop.y + nextCrop.height) * maxH + sprite.bounds.height - 1) / sprite.bounds.height));
                    direct.setViewport(viewport, sx, sy, ex - sx, ey - sy, view.width, view.height);
                }
                if (alphaChanged) direct.setAlphaMultiplier(alphaModifier, opacity);
                boolean shapeChanged = inputChanged && updateShape(sprite, nextCrop, nextShape);
                boolean moved = !positioned || x != position.x || y != position.y;
                if (moved) {
                    subsurfaces.move(role, x, y);
                    position.setLocation(x, y);
                    positioned = true;
                }
                if (pixelsChanged || viewportChanged || alphaChanged || shapeChanged) subsurfaces.commit(surface);
                crop = nextCrop;
                revision = sprite.revision;
                maskRevision = sprite.maskRevision;
                renderedOpacity = opacity;
                renderedScale = scale;
                shapeFlags = nextShape;
                spriteWidth = sprite.bounds.width;
                spriteHeight = sprite.bounds.height;
                return moved || pixelsChanged || viewportChanged || alphaChanged || shapeChanged;
            }

            private int[] premultiply(int[] src, int opacity) {
                if (alphaScratch == null || alphaScratch.length != src.length) alphaScratch = new int[src.length];
                for (int i = 0; i < src.length; i++) {
                    int p = src[i];
                    int a = ((p >>> 24) * opacity + 127) / 255;
                    int r = (((p >>> 16) & 255) * opacity + 127) / 255;
                    int g = (((p >>> 8) & 255) * opacity + 127) / 255;
                    int b = ((p & 255) * opacity + 127) / 255;
                    alphaScratch[i] = (a << 24) | (r << 16) | (g << 8) | b;
                }
                return alphaScratch;
            }

            private WaylandSubsurfaces.Buffer acquire(int width, int height) {
                for (Iterator<WaylandSubsurfaces.Buffer> it = buffers.iterator(); it.hasNext();) {
                    WaylandSubsurfaces.Buffer buffer = it.next();
                    if (buffer.busy) continue;
                    if (buffer.width == width && buffer.height == height) return buffer;
                    buffer.close();
                    it.remove();
                }
                if (buffers.size() >= 3) return null;
                WaylandSubsurfaces.Buffer buffer = subsurfaces.buffer(width, height, () -> {
                    if (waitingForBuffer) schedulePresent();
                });
                buffers.add(buffer);
                return buffer;
            }

            private void paint(WaylandSubsurfaces.Buffer buffer, Sprite sprite, Rectangle clip, int scale, int alpha) {
                if (alpha == 255 && scale == 1 && sprite.bounds.width == sprite.width
                        && sprite.bounds.height == sprite.height) {
                    int[] src = sprite.lastPixels;
                    int sw = sprite.width;
                    if (clip.x == 0 && clip.y == 0 && clip.width == sw && clip.height == sprite.height) {
                        buffer.pixels.write(0, src, 0, src.length);
                    } else {
                        for (int row = 0; row < clip.height; row++) {
                            buffer.pixels.write((long) row * buffer.width * Integer.BYTES,
                                    src, (clip.y + row) * sw + clip.x, clip.width);
                        }
                    }
                    return;
                }
                Pointer srcSurface = sprite.cairoSurface();
                if (srcSurface == null) throw new IllegalStateException("could not prepare sprite Cairo surface");
                Pointer image = cairo.cairo_image_surface_create_for_data(buffer.pixels, 0,
                        buffer.width, buffer.height, buffer.width * 4);
                Pointer cr = cairo.cairo_create(image);
                try {
                    if (cairo.cairo_surface_status(image) != 0)
                        throw new IllegalStateException("could not paint shared sprite buffer");
                    cairo.cairo_set_operator(cr, 0); // CLEAR
                    cairo.cairo_paint(cr);
                    cairo.cairo_set_operator(cr, 2); // OVER
                    cairo.cairo_scale(cr, scale, scale);
                    cairo.cairo_translate(cr, -clip.x, -clip.y);
                    cairo.cairo_scale(cr, (double) sprite.bounds.width / sprite.width,
                            (double) sprite.bounds.height / sprite.height);
                    cairo.cairo_set_source_surface(cr, srcSurface, 0, 0);
                    cairo.cairo_paint_with_alpha(cr, alpha / 255.0);
                } finally {
                    cairo.cairo_destroy(cr);
                    cairo.cairo_surface_destroy(image);
                }
            }

            private boolean updateShape(Sprite sprite, Rectangle clip, int flags) {
                inputLength = 0;
                if ((flags & CLICK_THROUGH) == 0) {
                    if ((flags & MENU) != 0) addInputRectangle(0, 0, clip.width, clip.height);
                    else {
                        int[] m = sprite.mask;
                        for (int i = 0; i < m.length; i += 4) {
                            int left = Math.max(0, scale(m[i], sprite.bounds.width, sprite.width) - clip.x);
                            int top = Math.max(0, scale(m[i + 1], sprite.bounds.height, sprite.height) - clip.y);
                            int right = Math.min(clip.width,
                                    scale(m[i] + m[i + 2], sprite.bounds.width, sprite.width) - clip.x);
                            int bottom = Math.min(clip.height,
                                    scale(m[i + 1] + m[i + 3], sprite.bounds.height, sprite.height) - clip.y);
                            if (left < right && top < bottom) addInputRectangle(left, top, right - left, bottom - top);
                        }
                    }
                }
                Pointer next = createInputRegion();
                if (region != null && cairo.cairo_region_equal(region, next) != 0) {
                    cairo.cairo_region_destroy(next);
                    return false;
                }
                subsurfaces.input(surface, inputRectangles, inputLength);
                if (region != null) cairo.cairo_region_destroy(region);
                region = next;
                return true;
            }

            @Override public void close() {
                if (region != null) cairo.cairo_region_destroy(region);
                eventWindows.remove(surface);
                if (alphaModifier != null) direct.destroyAlphaSurface(alphaModifier);
                if (viewport != null) direct.destroyViewport(viewport);
                subsurfaces.destroyChild(role);
                if (surface.equals(pointerSurface)) {
                    pointerSurface = null;
                    pointerOverlay = null;
                    hovered = 0;
                }
                direct.destroySurface(surface);
                for (WaylandSubsurfaces.Buffer buffer : buffers) buffer.close();
            }
        }

        private boolean updateKeyboard(boolean menuHere) {
            if (menuHere != keyboard) {
                keyboard = menuHere;
                if (gnome == null) {
                    parent.keys(keyboard);
                    return true;
                }
                try (Variant ignored = gnomeCall("SetKeyboard", "(" + SessionBus.quote(title) + ", " + keyboard + ")")) {
                    // GNOME forwards Escape while the menu is open.
                } catch (RuntimeException e) { LOG.log(Level.WARNING, e.getMessage()); }
            }
            return false;
        }

        private void addInputRectangle(int x, int y, int width, int height) {
            if (inputLength == inputRectangles.length)
                inputRectangles = Arrays.copyOf(inputRectangles, inputLength * 2);
            inputRectangles[inputLength++] = x;
            inputRectangles[inputLength++] = y;
            inputRectangles[inputLength++] = width;
            inputRectangles[inputLength++] = height;
        }

        private Pointer createInputRegion() {
            if (inputLength == 0) return cairo.cairo_region_create_rectangles(null, 0);
            long needed = (long) inputLength * Integer.BYTES;
            if (inputMemory == null || inputMemory.size() < needed) {
                if (inputMemory != null) inputMemory.close();
                inputMemory = new Memory(Math.max(needed, 1024L));
            }
            inputMemory.write(0, inputRectangles, 0, inputLength);
            return cairo.cairo_region_create_rectangles(inputMemory, inputLength / 4);
        }

        private int scale(int pixel, int size, int imageSize) {
            return (int)(((long) pixel * size + imageSize - 1) / imageSize);
        }

        private Point childOffset(Pointer eventWindow, int x, int y) {
            SpriteSurface child = eventWindows.get(eventWindow);
            if (child != null) {
                x += child.position.x;
                y += child.position.y;
            }
            return new Point(x, y);
        }

        private Point global(Point local) {
            Rectangle m = geometry();
            return new Point(m.x + local.x, m.y + local.y);
        }

        private void buttonAt(Point local, Point p, int button, boolean down, Pointer origin, int serial) {
            if (down) {
                int key = at(p);
                if (activeMenu != 0 && key != activeMenu) event("DISMISS", activeMenu, p, 0);
                if (key != 0) {
                    pressed.put(button, key);
                    Sprite sprite = sprites.get(key);
                    if (button == 1 && sprite.drag != null
                            && sprite.drag.area.contains(p.x - sprite.bounds.x, p.y - sprite.bounds.y)) {
                        dragStart = new DragStart(key, sprite.drag.uri, local, origin, serial);
                    }
                }
                event("PRESS", key, p, button);
            } else {
                if (button == 1) dragStart = null;
                Integer id = pressed.remove(button);
                event("RELEASE", id == null ? 0 : id, p, button);
            }
        }

        private void pointerMotion(Point local, Point global) {
            if (dragStart != null && direct.transfer != null && dragStart.origin != null
                    && (Math.abs(local.x - dragStart.local.x) > 8 || Math.abs(local.y - dragStart.local.y) > 8)) {
                DragStart start = dragStart;
                dragStart = null;
                Sprite sprite = sprites.get(start.id);
                if (sprite != null && sprite.drag != null && startFileDrag(start, sprite)) {
                    pressed.remove(1);
                    event("RELEASE", start.id, global, 1);
                    callbacks.onPointer(start.id, "FILE_DRAG_BEGIN", 0, 0, 0, 0, 0);
                    return;
                }
            }
            motionAt(global);
        }

        private boolean startFileDrag(DragStart start, Sprite sprite) {
            Pointer srcSurface = sprite.cairoSurface();
            if (srcSurface == null) return false;
            Rectangle crop = sprite.drag.area;
            double zoom = Math.min(1, 64.0 / Math.max(crop.width, crop.height));
            int width = Math.max(1, (int) Math.ceil(crop.width * zoom));
            int height = Math.max(1, (int) Math.ceil(crop.height * zoom));
            Pointer icon = direct.surface();
            WaylandSubsurfaces.Buffer buffer = subsurfaces.buffer(width, height, () -> {});
            Runnable cleanup = () -> {
                direct.destroySurface(icon);
                buffer.close();
            };
            Pointer image = cairo.cairo_image_surface_create_for_data(buffer.pixels, 0, width, height, width * 4);
            Pointer cr = cairo.cairo_create(image);
            try {
                cairo.cairo_scale(cr, zoom, zoom);
                cairo.cairo_translate(cr, -crop.x, -crop.y);
                cairo.cairo_scale(cr, (double) sprite.bounds.width / sprite.width,
                        (double) sprite.bounds.height / sprite.height);
                cairo.cairo_set_source_surface(cr, srcSurface, 0, 0);
                cairo.cairo_paint(cr);
            } finally {
                cairo.cairo_destroy(cr);
                cairo.cairo_surface_destroy(image);
            }
            subsurfaces.attach(icon, buffer, 1, -width / 2, -height / 2);
            if (direct.transfer.start(start.id, start.uri, start.origin, start.serial, icon, cleanup)) return true;
            cleanup.run();
            return false;
        }

        private void motionAt(Point p) {
            if (!pressed.isEmpty()) {
                Map.Entry<Integer, Integer> grab = pressed.entrySet().iterator().next();
                event("DRAG", grab.getValue(), p, grab.getKey());
            } else {
                int key = at(p);
                if (key != hovered) {
                    event("EXIT", hovered, p, 0);
                    event("ENTER", key, p, 0);
                    hovered = key;
                }
                event("MOVE", key, p, 0);
            }
        }

        @Override public void close() {
            if (presentTask != null) presentTask.cancel();
            for (SpriteSurface child : children.values()) child.close();
            children.clear();
            eventWindows.clear();
            if (screen != null && !closed) {
                try (Variant ignored = gnomeCall("Unregister", "(" + SessionBus.quote(title) + ",)")) {
                    callbacks.onWorkAreaRemoved(token);
                } catch (RuntimeException e) { LOG.log(Level.WARNING, e.getMessage()); }
            }
            parent.close();
            if (inputMemory != null) {
                inputMemory.close();
                inputMemory = null;
            }
            for (WaylandSubsurfaces.Buffer buffer : hostBuffers) buffer.close();
            hostBuffers.clear();
        }
    }

    private static final class DragStart {
        final int id;
        final String uri;
        final Point local;
        final Pointer origin;
        final int serial;
        DragStart(int id, String uri, Point local, Pointer origin, int serial) {
            this.id = id;
            this.uri = uri;
            this.local = local;
            this.origin = origin;
            this.serial = serial;
        }
    }

}
