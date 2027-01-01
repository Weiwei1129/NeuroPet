package com.group_finity.mascot.x11;

import java.awt.Color;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.Window;

/** Java 8 X11 may select an opaque visual when moving to another monitor. */
public final class LinuxWindowAlpha {
    private LinuxWindowAlpha() { }

    public static boolean ensure(Window window) {
        GraphicsConfiguration config = window.getGraphicsConfiguration();
        if (config == null || config.isTranslucencyCapable()) return true;
        if (!config.getDevice().isWindowTranslucencySupported(
                GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)) return false;
        // Re-request per-pixel alpha. Java 8 ignores an unchanged transparent
        // background; the opaque-to-transparent transition selects ARGB again.
        if (window.getBackground().getAlpha() == 0) window.setBackground(Color.BLACK);
        window.setBackground(new Color(0, 0, 0, 0));
        return window.getGraphicsConfiguration().isTranslucencyCapable();
    }
}
