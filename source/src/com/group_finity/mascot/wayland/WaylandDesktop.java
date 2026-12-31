package com.group_finity.mascot.wayland;

import com.group_finity.mascot.generic.GenericNativeImage;
import com.group_finity.mascot.Mascot;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/** Native layer surfaces live in a GTK Wayland helper. Swing windows use WLToolkit. */
public final class WaylandDesktop {
    private static final Logger LOG = Logger.getLogger(WaylandDesktop.class.getName());
    private static final AtomicInteger NEXT_ID = new AtomicInteger();
    private static final Map<Integer, WaylandWindow> WINDOWS = new ConcurrentHashMap<>();
    private static final Map<Integer, Frame> PENDING = new ConcurrentHashMap<>();
    private static final Map<String, ScreenArea> WORK_AREAS = new ConcurrentHashMap<>();
    private static final Object WAKE = new Object();
    private static volatile Point pointer;
    private static volatile int buttons;
    private static volatile boolean running;
    private static volatile boolean gnomeOverlay;
    private static volatile Runnable gnomeControls;

    private WaylandDesktop() {}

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
        FileDrag drag = file != null && !area.isEmpty() ? new FileDrag(area, file.toURI().toASCIIString()) : null;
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

    static void update(int id, Rectangle bounds, GenericNativeImage image, int flags, FileDrag drag) {
        if (!running) return;
        PENDING.put(id, new Frame(bounds, image, flags, drag));
        synchronized (WAKE) { WAKE.notify(); }
    }

    static void remove(int id) {
        WINDOWS.remove(id);
        update(id, new Rectangle(0, 0, -1, 0), null, 0, null);
    }

    public static void start() {
        if (!enabled()) return;
        if (!java.awt.Toolkit.getDefaultToolkit().getClass().getName().equals("sun.awt.wl.WLToolkit")) {
            throw new IllegalStateException("Native Wayland requires a JetBrains Runtime with WLToolkit");
        }
        CompletableFuture<Void> ready = new CompletableFuture<>();
        try {
            String script;
            try (java.io.InputStream in = WaylandDesktop.class.getResourceAsStream("/wayland_pet.py")) {
                if (in == null) throw new IOException("Missing Wayland layer helper");
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1;) bytes.write(buffer, 0, n);
                script = bytes.toString("UTF-8");
            }
            ProcessBuilder builder = new ProcessBuilder("python3", "-u", "-c", script)
                    .redirectError(ProcessBuilder.Redirect.INHERIT);
            builder.environment().put("GDK_BACKEND", "wayland");
            Process child = builder.start();
            try {
                thread("NeuroWaylandInput", () -> read(child, ready));
                ready.get(5, TimeUnit.SECONDS);
                running = true;
                thread("NeuroWaylandFrames", () -> write(child));
            } catch (Exception e) {
                child.destroy();
                throw e;
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("Could not start NeuroPet's Wayland layer surfaces", e);
        }
    }

    private static void thread(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static void read(Process child, CompletableFuture<Void> ready) {
        try (BufferedReader input = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                if (line.equals("READY") || line.equals("READY GNOME")) {
                    gnomeOverlay = line.equals("READY GNOME");
                    ready.complete(null);
                } else if (line.equals("CONTROLS") && gnomeOverlay) {
                    Runnable open = gnomeControls;
                    if (open != null) SwingUtilities.invokeLater(open);
                } else if (line.startsWith("WORK_AREA ")) {
                    String[] parts = line.split(" ");
                    if (parts.length == 10) WORK_AREAS.put(parts[1], new ScreenArea(parts));
                } else if (line.startsWith("WORK_AREA_REMOVED ")) {
                    WORK_AREAS.remove(line.substring("WORK_AREA_REMOVED ".length()));
                } else if (line.startsWith("INPUT ")) {
                    String[] parts = line.split(" ");
                    if (parts.length != 8) continue;
                    int id = Integer.parseInt(parts[1]);
                    int x = Integer.parseInt(parts[3]), y = Integer.parseInt(parts[4]);
                    int sx = Integer.parseInt(parts[5]), sy = Integer.parseInt(parts[6]);
                    int button = Integer.parseInt(parts[7]);
                    String type = parts[2];
                    if (!type.equals("ESCAPE") && !type.startsWith("FILE_DRAG_")) pointer = new Point(sx, sy);
                    if (type.equals("PRESS")) buttons |= 1 << button;
                    if (type.equals("RELEASE")) buttons &= ~(1 << button);
                    WaylandWindow window = WINDOWS.get(id);
                    if (window != null) SwingUtilities.invokeLater(() -> window.input(parts[2], x, y, sx, sy, button));
                } else if (line.startsWith("DROP ")) {
                    String[] parts = line.split(" ", 3);
                    if (parts.length != 3) continue;
                    WaylandWindow window = WINDOWS.get(Integer.parseInt(parts[1]));
                    if (window != null) {
                        String paths = new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8);
                        SwingUtilities.invokeLater(() -> window.filesDropped(paths));
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Wayland input stopped", e);
        } finally {
            ready.completeExceptionally(new IOException("The Wayland layer helper exited"));
            WORK_AREAS.clear();
            running = false;
            synchronized (WAKE) { WAKE.notify(); }
        }
    }

    private static final class ScreenArea {
        final Rectangle monitor;
        final Rectangle work;

        ScreenArea(String[] parts) {
            monitor = rectangle(parts, 2);
            work = rectangle(parts, 6);
        }

        private static Rectangle rectangle(String[] parts, int start) {
            return new Rectangle(Integer.parseInt(parts[start]), Integer.parseInt(parts[start + 1]),
                    Integer.parseInt(parts[start + 2]), Integer.parseInt(parts[start + 3]));
        }
    }

    private static void write(Process child) {
        Map<Integer, Frame> sent = new java.util.HashMap<>();
        try (OutputStream pipe = child.getOutputStream();
             DataOutputStream output = new DataOutputStream(new BufferedOutputStream(pipe))) {
            while (running) {
                synchronized (WAKE) {
                    while (running && PENDING.isEmpty()) WAKE.wait();
                }
                for (int id : PENDING.keySet()) {
                    Frame next = PENDING.remove(id);
                    if (next == null) continue;
                    Frame last = sent.get(id);
                    if (last != null && last.same(next)) continue;
                    next.write(output, id, last);
                    if (next.bounds.width < 0) sent.remove(id);
                    else sent.put(id, next);
                }
                output.flush();
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Wayland rendering stopped", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            running = false;
            PENDING.clear();
            child.destroy();
        }
    }

    static final class FileDrag {
        final Rectangle area;
        final String uri;

        FileDrag(Rectangle area, String uri) {
            this.area = new Rectangle(area);
            this.uri = uri;
        }

        void write(DataOutputStream out) throws IOException {
            byte[] bytes = uri.getBytes(StandardCharsets.UTF_8);
            out.writeInt(area.x);
            out.writeInt(area.y);
            out.writeInt(area.width);
            out.writeInt(area.height);
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }

    private static final class Frame {
        final Rectangle bounds;
        final GenericNativeImage image;
        final int flags;
        final FileDrag drag;

        Frame(Rectangle bounds, GenericNativeImage image, int flags, FileDrag drag) {
            this.bounds = bounds;
            this.image = image;
            this.flags = flags;
            this.drag = drag;
        }

        boolean same(Frame next) { return image == next.image && bounds.equals(next.bounds) && flags == next.flags && drag == next.drag; }

        void write(DataOutputStream out, int id, Frame previous) throws IOException {
            out.writeInt(id);
            out.writeInt(bounds.x);
            out.writeInt(bounds.y);
            out.writeInt(bounds.width);
            out.writeInt(bounds.height);
            out.writeInt(flags);
            if (image == null || previous != null && previous.image == image) {
                out.writeLong(0);
            } else {
                writeImage(out);
            }
            if (drag != null) drag.write(out);
        }

        private void writeImage(DataOutputStream out) throws IOException {
            java.awt.image.BufferedImage original = image.getManagedImage();
            int width = original.getWidth(), height = original.getHeight();
            if (original.getType() != java.awt.image.BufferedImage.TYPE_INT_ARGB_PRE) {
                java.awt.image.BufferedImage packed = new java.awt.image.BufferedImage(width, height,
                        java.awt.image.BufferedImage.TYPE_INT_ARGB_PRE);
                java.awt.Graphics2D graphics = packed.createGraphics();
                try { graphics.drawImage(original, 0, 0, null); }
                finally { graphics.dispose(); }
                original = packed;
            }
            int[] pixels = (int[]) original.getRaster().getDataElements(0, 0, width, height, null);
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(pixels.length * 4).order(java.nio.ByteOrder.nativeOrder());
            bytes.asIntBuffer().put(pixels);
            out.writeInt(width);
            out.writeInt(height);
            out.write(bytes.array());
        }
    }
}
