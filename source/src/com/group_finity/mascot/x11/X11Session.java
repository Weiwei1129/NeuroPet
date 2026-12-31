package com.group_finity.mascot.x11;

import com.sun.jna.platform.unix.X11;
import com.sun.jna.ptr.IntByReference;

public final class X11Session {
    private X11Session() {}

    /** Detect an XWayland server when the launcher does not preserve Wayland session variables. */
    public static boolean isXWayland() {
        if (System.getenv("DISPLAY") == null) return false;
        try {
            X11 x11 = X11.INSTANCE;
            X11.Display display = x11.XOpenDisplay(null);
            if (display == null) return false;
            try {
                return x11.XQueryExtension(display, "XWAYLAND",
                        new IntByReference(), new IntByReference(), new IntByReference());
            } finally {
                x11.XCloseDisplay(display);
            }
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
