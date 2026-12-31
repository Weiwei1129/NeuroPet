package com.group_finity.mascot.wayland;

import com.group_finity.mascot.linux.GLib;
import com.group_finity.mascot.linux.GtkNative;
import com.sun.jna.Library;
import com.sun.jna.Pointer;

final class OverlayNative {
    private OverlayNative() {}

    static LayerShell layerShell() {
        try {
            LayerShell shell = GLib.open("gtk-layer-shell", LayerShell.class);
            return shell.gtk_layer_is_supported() != 0 ? shell : null;
        } catch (LinkageError e) {
            return null;
        }
    }

    public interface LayerShell extends Library {
        int gtk_layer_is_supported();
        void gtk_layer_init_for_window(Pointer window);
        void gtk_layer_set_namespace(Pointer window, String name);
        void gtk_layer_set_monitor(Pointer window, Pointer monitor);
        void gtk_layer_set_layer(Pointer window, int layer);
        void gtk_layer_set_exclusive_zone(Pointer window, int zone);
        void gtk_layer_set_anchor(Pointer window, int edge, int anchor);
        void gtk_layer_set_keyboard_mode(Pointer window, int mode);
    }

    public interface Cairo extends Library {
        Pointer cairo_image_surface_create(int format, int width, int height);
        Pointer cairo_image_surface_create_for_data(Pointer bytes, int format, int width, int height, int stride);
        int cairo_surface_status(Pointer surface);
        void cairo_surface_set_device_offset(Pointer surface, double x, double y);
        void cairo_surface_destroy(Pointer surface);
        Pointer cairo_create(Pointer surface);
        void cairo_destroy(Pointer context);
        void cairo_set_operator(Pointer context, int operation);
        void cairo_set_source_rgba(Pointer context, double r, double g, double b, double a);
        void cairo_set_source_surface(Pointer context, Pointer surface, double x, double y);
        void cairo_save(Pointer context);
        void cairo_restore(Pointer context);
        void cairo_translate(Pointer context, double x, double y);
        void cairo_scale(Pointer context, double x, double y);
        void cairo_paint(Pointer context);
        void cairo_paint_with_alpha(Pointer context, double opacity);
        Pointer cairo_region_create();
        int cairo_region_union_rectangle(Pointer region, GtkNative.Rect rectangle);
        void cairo_region_destroy(Pointer region);
    }
}
