package com.group_finity.mascot.wayland;

import com.group_finity.mascot.generic.GenericNativeImage;
import com.group_finity.mascot.Mascot;
import com.group_finity.mascot.image.NativeImage;
import com.group_finity.mascot.image.TranslucentWindow;
import com.group_finity.mascot.linux.LinuxHelper;
import com.group_finity.mascot.neuro.Drop;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import javax.swing.JComponent;

/** Adapts the mascot engine's component geometry and mouse events to a layer sprite. */
final class WaylandWindow extends JComponent implements TranslucentWindow {
    private static final int MENU = 1, FILE_DROP = 2, CLICK_THROUGH = 4, DRAG_FILE = 8, BEHIND = 16;
    private final int id = WaylandDesktop.add(this);
    private GenericNativeImage image;
    private volatile boolean disposed;
    private boolean clickThrough;
    private boolean behind;
    private int opacity = 255;
    private LinuxHelper.FileDrag fileDrag;
    private java.util.function.Consumer<Boolean> dragState;
    private volatile Mascot dropTarget;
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
        int flags = menu != null ? MENU : 0;
        if (dropTarget != null && Drop.enabled()) flags |= FILE_DROP;
        if (clickThrough) flags |= CLICK_THROUGH;
        if (behind) flags |= BEHIND;
        LinuxHelper.FileDrag drag = visible ? fileDrag : null;
        if (drag != null) flags |= DRAG_FILE;
        WaylandDesktop.update(id, visible ? getBounds() : new Rectangle(), visible ? image : null, flags | opacity << 8, drag);
    }

    synchronized void setOpacity(int opacity) { this.opacity = opacity; }

    synchronized void setBehind() { behind = true; }

    synchronized void setFileDrag(LinuxHelper.FileDrag drag, java.util.function.Consumer<Boolean> state) {
        fileDrag = drag;
        dragState = state;
        updateImage();
    }

    @Override public synchronized void setClickThrough() {
        clickThrough = true;
        updateImage();
    }

    void setDropTargetMascot(Mascot mascot) { dropTarget = mascot; }

    void refreshFileDrop() {
        if (dropTarget != null) updateImage();
    }

    void filesDropped(String paths) {
        if (isShowing() && dropTarget != null) Drop.filesDropped(dropTarget, paths);
    }

    @Override public synchronized void dispose() {
        disposed = true;
        WaylandDesktop.remove(id);
    }

    void input(String type, int x, int y, int sx, int sy, int button) {
        if (type.equals("FILE_DRAG_BEGIN") || type.equals("FILE_DRAG_END")) {
            if (dragState != null) dragState.accept(type.equals("FILE_DRAG_BEGIN"));
            return;
        }
        if (!isShowing()) return;
        if (type.equals("DROP_ENTER")) {
            if (dropTarget != null) Drop.dragEntered(dropTarget);
            return;
        }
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
