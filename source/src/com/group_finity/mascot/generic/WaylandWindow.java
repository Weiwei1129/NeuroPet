package com.group_finity.mascot.generic;

import com.group_finity.mascot.image.NativeImage;
import com.group_finity.mascot.image.TranslucentWindow;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import javax.swing.JComponent;

/** Adapts the mascot engine's component geometry and mouse events to a layer sprite. */
final class WaylandWindow extends JComponent implements TranslucentWindow {
    private final int id = WaylandDesktop.add(this);
    private GenericNativeImage image;
    private boolean disposed;
    private int buttons;
    private final WaylandPetMenu menu;

    WaylandWindow() { this(null); }

    WaylandWindow(WaylandPetMenu menu) {
        this.menu = menu;
        super.setVisible(false);
    }

    @Override public Component asComponent() { return this; }
    @Override public void setAlwaysOnTop(boolean onTop) {}
    @Override public boolean isShowing() { return isVisible() && !disposed; }
    @Override public Point getLocationOnScreen() { return getLocation(); }

    @Override public synchronized void setVisible(boolean visible) {
        super.setVisible(visible);
        updateImage();
    }

    @Override public synchronized void setImage(NativeImage image) { this.image = (GenericNativeImage) image; }

    @Override public synchronized void updateImage() {
        if (disposed) return;
        boolean visible = isVisible() && image != null;
        WaylandDesktop.update(id, visible ? getBounds() : new Rectangle(), visible ? image : null, menu != null);
    }

    @Override public synchronized void dispose() {
        disposed = true;
        WaylandDesktop.remove(id);
    }

    void input(String type, int x, int y, int sx, int sy, int button) {
        if (!isShowing()) return;
        if (menu != null) {
            if (type.equals("DISMISS")) { menu.setVisible(false); return; }
            if (type.equals("ESCAPE")) { menu.escape(); return; }
            if (type.equals("SCROLL")) {
                menu.mouse(new MouseWheelEvent(this, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(),
                        buttons, x, y, sx, sy, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, button));
                return;
            }
        }
        if (button > 3) return;
        int event, changed = MouseEvent.NOBUTTON;
        switch (type) {
            case "PRESS":
                event = MouseEvent.MOUSE_PRESSED;
                changed = button;
                buttons |= InputEvent.getMaskForButton(button);
                break;
            case "RELEASE":
                event = MouseEvent.MOUSE_RELEASED;
                changed = button;
                buttons &= ~InputEvent.getMaskForButton(button);
                break;
            case "DRAG": event = MouseEvent.MOUSE_DRAGGED; break;
            case "ENTER": event = MouseEvent.MOUSE_ENTERED; break;
            case "EXIT": event = MouseEvent.MOUSE_EXITED; break;
            default: event = MouseEvent.MOUSE_MOVED;
        }
        MouseEvent mouse = new MouseEvent(this, event, System.currentTimeMillis(), buttons, x, y, sx, sy,
                changed == MouseEvent.NOBUTTON ? 0 : 1, event == MouseEvent.MOUSE_PRESSED && button == 3, changed);
        if (menu != null) menu.mouse(mouse);
        else dispatchEvent(mouse);
    }
}
