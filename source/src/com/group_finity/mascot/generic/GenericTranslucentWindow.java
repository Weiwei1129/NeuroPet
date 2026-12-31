package com.group_finity.mascot.generic;

import com.group_finity.mascot.image.NativeImage;
import com.group_finity.mascot.image.TranslucentWindow;
import com.group_finity.mascot.neuro.LinuxWindowAlpha;
import com.sun.jna.platform.WindowUtils;
import com.sun.jna.platform.unix.X11;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.awt.image.BufferedImage;

/**
 * Generic desktop renderer, derived from Shimeji-ee.
 * Original author: Yuki Yamada, Group Finity; developed by Shimeji-ee Group.
 * Linux/XWayland uses AWT's own transparent drawing and native shape handling.
 */
class GenericTranslucentWindow extends JWindow implements TranslucentWindow {
    private static final long serialVersionUID = 1L;
    private volatile GenericNativeImage image;
    private final JPanel panel;
    private float alpha = 1.0f;
    private BufferedImage shapedFrame;
    private long shapedWindow;
    private boolean clickThrough;
    private final AtomicBoolean frameQueued = new AtomicBoolean();

    public GenericTranslucentWindow() {
        super(WindowUtils.getAlphaCompatibleGraphicsConfiguration());
        setBackground(new Color(0, 0, 0, 0));
        getRootPane().setOpaque(false);
        getRootPane().setDoubleBuffered(false);
        getLayeredPane().setOpaque(false);
        getLayeredPane().setDoubleBuffered(false);
        panel = new JPanel() {
            private static final long serialVersionUID = 1L;
            @Override
            protected void paintComponent(final Graphics g) {
                Graphics2D copy = (Graphics2D) g.create();
                try {
                    // Replace the whole frame in one blit, including transparent pixels.
                    // A separate clear and draw can flash on XWayland.
                    GenericNativeImage current = image;
                    if (current != null) {
                        copy.setComposite(AlphaComposite.Src);
                        copy.drawImage(current.getManagedImage(), 0, 0,
                                getWidth(), getHeight(), null);
                    }
                } finally {
                    copy.dispose();
                }
            }
        };
        panel.setOpaque(false);
        // Swing's shared double buffer may be opaque after a monitor change.
        // A single Src blit directly into the ARGB window is already atomic.
        panel.setDoubleBuffered(false);
        setContentPane(panel);
        addPropertyChangeListener("graphicsConfiguration", e -> updateImage());
    }

    public void setAlpha(final float alpha) {
        if (getGraphicsConfiguration().getDevice().isWindowTranslucencySupported(
                GraphicsDevice.WindowTranslucency.TRANSLUCENT)) {
            setOpacity(alpha);
        }
        this.alpha = alpha;
    }

    public float getAlpha() { return alpha; }
    @Override public Component asComponent() { return this; }
    @Override public String toString() {
        return "LayeredWindow[hashCode=" + hashCode() + ",bounds=" + getBounds() + "]";
    }
    public GenericNativeImage getImage() { return image; }
    @Override public void setImage(final NativeImage image) {
        this.image = (GenericNativeImage) image;
    }

    @Override public void setClickThrough() {
        clickThrough = true;
        setFocusableWindowState(false);
        shapedWindow = 0;
        updateImage();
    }

    // Only change the input region, not the bounding/visible shape. Altering the
    // visible region 25 times per second makes KWin/XWayland flash.
    private interface ShapeInput extends Library {
        boolean XShapeQueryExtension(X11.Display display, IntByReference event, IntByReference error);
        boolean XShapeQueryVersion(X11.Display display, IntByReference major, IntByReference minor);
        void XShapeCombineRectangles(X11.Display display, X11.Window window,
                int kind, int x, int y, Pointer rectangles, int count, int operation, int ordering);
    }

    // EDT-only connection; failure leaves the transparent window functional.
    private static final class InputMask {
        static final ShapeInput SHAPE;
        static final X11.Display DISPLAY;
        static {
            ShapeInput api = null;
            X11.Display display = null;
            try {
                api = Native.loadLibrary("Xext", ShapeInput.class);
                display = X11.INSTANCE.XOpenDisplay(null);
                IntByReference major = new IntByReference(), minor = new IntByReference();
                if (display == null ||
                        !api.XShapeQueryExtension(display, new IntByReference(), new IntByReference()) ||
                        !api.XShapeQueryVersion(display, major, minor) ||
                        (major.getValue() == 1 && minor.getValue() < 1)) {
                    if (display != null) X11.INSTANCE.XCloseDisplay(display);
                    display = null;
                    api = null;
                }
            } catch (RuntimeException | LinkageError ignored) {
                if (display != null) X11.INSTANCE.XCloseDisplay(display);
                display = null;
                api = null;
            }
            SHAPE = api;
            DISPLAY = display;
        }
        static void apply(long window, BufferedImage image, int width, int height) {
            if (SHAPE == null || DISPLAY == null || width > 32767 || height > 32767 ||
                    width <= 0 || height <= 0) return;
            List<Rectangle> runs = new ArrayList<>();
            // Use the same scaled coordinate system as the actual painted window.
            for (int y = 0; image != null && y < height; y++) {
                int row = y * image.getHeight() / height;
                int x = 0;
                while (x < width) {
                    while (x < width && (image.getRGB(x * image.getWidth() / width, row) >>> 24) == 0) x++;
                    int start = x;
                    while (x < width && (image.getRGB(x * image.getWidth() / width, row) >>> 24) != 0) x++;
                    if (x > start) runs.add(new Rectangle(start, y, x - start, 1));
                }
            }
            Memory rectangles = runs.isEmpty() ? null : new Memory(runs.size() * 8L);
            for (int i = 0; i < runs.size(); i++) {
                Rectangle r = runs.get(i);
                long offset = i * 8L;
                rectangles.setShort(offset, (short)r.x);
                rectangles.setShort(offset + 2, (short)r.y);
                rectangles.setShort(offset + 4, (short)r.width);
                rectangles.setShort(offset + 6, (short)r.height);
            }
            // ShapeInput=2, ShapeSet=0, Unsorted=0. Zero rectangles is a valid empty input shape.
            SHAPE.XShapeCombineRectangles(DISPLAY, new X11.Window(window), 2, 0, 0,
                    rectangles, runs.size(), 0, 0);
            X11.INSTANCE.XFlush(DISPLAY);
        }
    }

    @Override public void updateImage() {
        // Animation runs on a worker thread. Coalesce stale frames and do UI
        // painting/input geometry on the event thread to avoid map/paint races.
        if (frameQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                frameQueued.set(false);
                GenericNativeImage current = image;
                if (current == null || !isDisplayable()) return;
                BufferedImage frame = current.getManagedImage();
                LinuxWindowAlpha.ensure(this);
                // Restoring an ARGB visual can recreate the X11 peer. Get its
                // new ID only after the graphics configuration is corrected.
                long window = Native.getWindowID(this);
                if (shapedFrame != frame || shapedWindow != window) {
                    InputMask.apply(window, clickThrough ? null : frame, getWidth(), getHeight());
                    shapedFrame = frame;
                    shapedWindow = window;
                }
                panel.repaint();
            });
        }
    }
}
