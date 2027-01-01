package com.group_finity.mascot.wayland;

import com.sun.jna.Library;
import com.sun.jna.Pointer;

final class OverlayNative {
    private OverlayNative() {}

    public interface Cairo extends Library {
        Pointer cairo_image_surface_create_for_data(Pointer bytes, int format, int width, int height, int stride);
        int cairo_surface_status(Pointer surface);
        void cairo_surface_flush(Pointer surface);
        void cairo_surface_mark_dirty(Pointer surface);
        void cairo_surface_destroy(Pointer surface);
        Pointer cairo_create(Pointer surface);
        void cairo_destroy(Pointer context);
        void cairo_set_operator(Pointer context, int operation);
        void cairo_set_source_surface(Pointer context, Pointer surface, double x, double y);
        void cairo_translate(Pointer context, double x, double y);
        void cairo_scale(Pointer context, double x, double y);
        void cairo_paint(Pointer context);
        void cairo_paint_with_alpha(Pointer context, double opacity);
        Pointer cairo_region_create_rectangles(Pointer rectangles, int count);
        int cairo_region_equal(Pointer first, Pointer second);
        void cairo_region_destroy(Pointer region);
    }
}
