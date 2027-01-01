package com.group_finity.mascot.wayland;

import com.group_finity.mascot.generic.NativeFactoryImpl;
import com.group_finity.mascot.image.TranslucentWindow;

/** Uses the existing Linux geometry and images on native Wayland layer surfaces. */
public final class WaylandFactory extends NativeFactoryImpl {
    @Override public TranslucentWindow newTransparentWindow() { return new WaylandWindow(); }
}
