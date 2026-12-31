package com.group_finity.mascot.wayland;

import com.group_finity.mascot.generic.GenericNativeImage;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** Paints the existing Swing menu into the native layer above its pet. */
public final class WaylandPetMenu extends JPopupMenu {
    private static WaylandPetMenu active;
    private WaylandWindow layer;
    private JPanel content;
    private Timer live;
    private Component hovered;
    private Component pressed;
    private boolean renderQueued;

    @Override public void show(Component invoker, int x, int y) {
        if (active != null) active.setVisible(false);
        active = this;
        content = new JPanel();
        content.setBackground(getBackground());
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        for (Component child : getComponents()) content.add(child);

        Point anchor = invoker.getLocationOnScreen();
        anchor.translate(x, y);
        Rectangle work = workArea(anchor);
        Dimension preferred = content.getPreferredSize();
        int width = Math.min(work.width, preferred.width), height = Math.min(work.height, preferred.height);
        content.setSize(width, height);
        layer = new WaylandWindow(this);
        layer.setBounds(Math.max(work.x, Math.min(anchor.x, work.x + work.width - width)),
                Math.max(work.y, Math.min(anchor.y, work.y + work.height - height)), width, height);
        firePopupMenuWillBecomeVisible();
        render();
        layer.setVisible(true);
        live = new Timer(1000, e -> render());
        live.start();
    }

    private static Rectangle workArea(Point point) {
        GraphicsEnvironment local = GraphicsEnvironment.getLocalGraphicsEnvironment();
        for (GraphicsDevice device : local.getScreenDevices()) {
            java.awt.GraphicsConfiguration config = device.getDefaultConfiguration();
            Rectangle bounds = new Rectangle(config.getBounds());
            if (!bounds.contains(point)) continue;
            try {
                Insets pad = Toolkit.getDefaultToolkit().getScreenInsets(config);
                bounds.setBounds(bounds.x + pad.left, bounds.y + pad.top,
                        bounds.width - pad.left - pad.right, bounds.height - pad.top - pad.bottom);
            } catch (RuntimeException ignored) { }
            return bounds;
        }
        return local.getMaximumWindowBounds();
    }

    void escape() {
        KeyStroke key = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
        ActionListener action = getActionForKeyStroke(key);
        if (action == null) setVisible(false);
        else action.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "escape"));
        queueRender();
    }

    void mouse(MouseEvent event) {
        if (content == null) return;
        Component hit = SwingUtilities.getDeepestComponentAt(content, event.getX(), event.getY());
        if (event instanceof MouseWheelEvent) {
            JScrollPane scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, hit);
            if (hit instanceof JScrollPane) scroll = (JScrollPane) hit;
            if (scroll != null) {
                MouseWheelEvent wheel = (MouseWheelEvent) event;
                Point at = SwingUtilities.convertPoint(content, wheel.getPoint(), scroll);
                scroll.dispatchEvent(new MouseWheelEvent(scroll, wheel.getID(), wheel.getWhen(), wheel.getModifiersEx(),
                        at.x, at.y, wheel.getXOnScreen(), wheel.getYOnScreen(), 0, false,
                        wheel.getScrollType(), wheel.getScrollAmount(), wheel.getWheelRotation()));
                queueRender();
            }
            return;
        }

        Component target = event.getID() == MouseEvent.MOUSE_EXITED ? null : mouseTarget(hit);
        if (target != hovered) {
            dispatch(hovered, event, MouseEvent.MOUSE_EXITED);
            hovered = target;
            dispatch(hovered, event, MouseEvent.MOUSE_ENTERED);
            queueRender();
        }
        switch (event.getID()) {
            case MouseEvent.MOUSE_PRESSED:
                if (SwingUtilities.isLeftMouseButton(event)) {
                    pressed = target;
                    dispatch(pressed, event, event.getID());
                    queueRender();
                }
                break;
            case MouseEvent.MOUSE_RELEASED:
                if (SwingUtilities.isLeftMouseButton(event)) {
                    dispatch(pressed, event, event.getID());
                    pressed = null;
                    queueRender();
                }
                break;
            case MouseEvent.MOUSE_DRAGGED:
                dispatch(pressed, event, event.getID());
                queueRender();
                break;
            default:
                break;
        }
    }

    private Component mouseTarget(Component hit) {
        for (Component child = hit; child != null && child != content; child = child.getParent()) {
            if (child.getMouseListeners().length > 0) return child;
        }
        return null;
    }

    private void dispatch(Component target, MouseEvent event, int type) {
        if (target == null || !SwingUtilities.isDescendingFrom(target, content)) return;
        Point at = SwingUtilities.convertPoint(content, event.getPoint(), target);
        int button = type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_RELEASED
                ? event.getButton() : MouseEvent.NOBUTTON;
        target.dispatchEvent(new MouseEvent(target, type, event.getWhen(), event.getModifiersEx(), at.x, at.y,
                event.getXOnScreen(), event.getYOnScreen(), event.getClickCount(), false, button));
    }

    private void queueRender() {
        if (renderQueued) return;
        renderQueued = true;
        SwingUtilities.invokeLater(() -> {
            renderQueued = false;
            render();
        });
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents()) {
            if (child instanceof Container && child.isVisible()) layout((Container) child);
        }
    }

    private void render() {
        if (layer == null) return;
        layout(content);
        BufferedImage frame = new BufferedImage(content.getWidth(), content.getHeight(), BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D graphics = frame.createGraphics();
        try { content.printAll(graphics); }
        finally { graphics.dispose(); }
        layer.setImage(new GenericNativeImage(frame));
        layer.updateImage();
    }

    @Override public void setVisible(boolean visible) {
        if (visible || layer == null) return;
        live.stop();
        layer.dispose();
        layer = null;
        content = null;
        hovered = null;
        pressed = null;
        if (active == this) active = null;
        firePopupMenuWillBecomeInvisible();
    }
}
