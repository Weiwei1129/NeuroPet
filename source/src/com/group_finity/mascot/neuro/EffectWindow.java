package com.group_finity.mascot.neuro;

import com.group_finity.mascot.NativeFactory;
import com.group_finity.mascot.generic.WaylandDesktop;
import com.group_finity.mascot.image.TranslucentWindow;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;

/** A non-focusable effect. On Wayland its Swing content is painted into a layer sprite on the EDT. */
final class EffectWindow {
    private final JComponent content;
    private final JWindow window;
    private final TranslucentWindow layer;
    private Component hovered;

    EffectWindow(String name, JComponent content, boolean interactive) {
        this.content = content;
        if (WaylandDesktop.enabled()) {
            window = null;
            layer = NativeFactory.getInstance().newTransparentWindow();
            if (!interactive) layer.setClickThrough();
            else connectInput();
            content.setSize(content.getPreferredSize());
            layout(content);
            layer.asComponent().setSize(content.getSize());
        } else {
            layer = null;
            window = new JWindow();
            window.setName(name);
            window.setFocusableWindowState(false);
            window.setAlwaysOnTop(true);
            if (name.equals("NeuroToast")) window.setType(Window.Type.UTILITY);
            if (window.getGraphicsConfiguration().getDevice().isWindowTranslucencySupported(
                    java.awt.GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)) {
                window.setBackground(new Color(0, 0, 0, 0));
            }
            window.setContentPane(content);
            window.pack();
        }
    }

    private Component view() { return layer != null ? layer.asComponent() : window; }

    Rectangle bounds() { return view().getBounds(); }

    boolean isVisible() { return view().isVisible(); }

    void setBounds(Rectangle bounds) {
        Component view = view();
        boolean resized = bounds.width != view.getWidth() || bounds.height != view.getHeight();
        if (!bounds.equals(view.getBounds())) view.setBounds(bounds);
        if (layer != null && resized) {
            content.setSize(bounds.width, bounds.height);
            layout(content);
            redraw();
        } else if (layer != null) layer.updateImage();
    }

    void move(int x, int y, int opacity) {
        if (layer != null) WaylandDesktop.setOpacity(view(), opacity);
        else if (window.getGraphicsConfiguration().getDevice().isWindowTranslucencySupported(
                java.awt.GraphicsDevice.WindowTranslucency.TRANSLUCENT)) window.setOpacity(opacity / 255f);
        view().setLocation(x, y);
        if (layer != null) layer.updateImage();
    }

    void setVisible(boolean visible) {
        if (visible && layer != null && !isVisible()) redraw();
        view().setVisible(visible);
    }

    void redraw() {
        if (layer == null) {
            content.repaint();
            return;
        }
        if (content.getWidth() <= 0 || content.getHeight() <= 0) return;
        BufferedImage image = new BufferedImage(content.getWidth(), content.getHeight(), BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D graphics = image.createGraphics();
        try { content.printAll(graphics); }
        finally { graphics.dispose(); }
        layer.setImage(NativeFactory.getInstance().newNativeImage(image));
        layer.updateImage();
    }

    void exportFile(File file, Component preview, Consumer<Boolean> dragging) {
        if (layer == null) return;
        Rectangle picture = SwingUtilities.convertRectangle(preview.getParent(), preview.getBounds(), content);
        WaylandDesktop.setFileDrag(view(), file, picture, dragging);
    }

    void dispose() {
        if (layer != null) layer.dispose();
        else window.dispose();
    }

    private static void layout(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) {
            if (child instanceof Container) layout((Container) child);
        }
    }

    private void connectInput() {
        MouseAdapter listener = new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent event) { route(event); }
            @Override public void mouseExited(MouseEvent event) { route(event); }
            @Override public void mouseMoved(MouseEvent event) { route(event); }
            @Override public void mousePressed(MouseEvent event) { route(event); }
            @Override public void mouseReleased(MouseEvent event) { route(event); }
        };
        view().addMouseListener(listener);
        view().addMouseMotionListener(listener);
    }

    private void route(MouseEvent event) {
        Component target = null;
        if (event.getID() != MouseEvent.MOUSE_EXITED) {
            target = SwingUtilities.getDeepestComponentAt(content, event.getX(), event.getY());
            // Lightweight Swing components normally bubble to the nearest mouse listener.
            while (target != null && target.getMouseListeners().length == 0) target = target.getParent();
        }
        if (target != hovered) {
            if (hovered != null) dispatch(hovered, event, MouseEvent.MOUSE_EXITED);
            hovered = target;
            if (hovered != null) dispatch(hovered, event, MouseEvent.MOUSE_ENTERED);
            if (isVisible()) redraw();
        }
        if (target != null && (event.getID() == MouseEvent.MOUSE_PRESSED || event.getID() == MouseEvent.MOUSE_RELEASED)) {
            dispatch(target, event, event.getID());
        }
    }

    private void dispatch(Component target, MouseEvent event, int type) {
        java.awt.Point point = SwingUtilities.convertPoint(content, event.getPoint(), target);
        int button = type == event.getID() ? event.getButton() : MouseEvent.NOBUTTON;
        target.dispatchEvent(new MouseEvent(target, type, event.getWhen(), event.getModifiersEx(),
                point.x, point.y, event.getXOnScreen(), event.getYOnScreen(), event.getClickCount(),
                event.isPopupTrigger(), button));
    }
}
