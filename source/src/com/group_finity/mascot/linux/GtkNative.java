package com.group_finity.mascot.linux;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.StringArray;
import com.sun.jna.Structure;
import com.sun.jna.ptr.DoubleByReference;
import com.sun.jna.ptr.IntByReference;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

/** GTK 3 ABI shared by the two isolated Wayland helpers. */
public final class GtkNative {
    public static final Gtk GTK = GLib.open("gtk-3", Gtk.class);
    public static final Gdk GDK = GLib.open("gdk-3", Gdk.class);
    public static final GObject OBJECT = GLib.open("gobject-2.0", GObject.class);
    public static final int ESCAPE = 0xff1b;

    private GtkNative() {}

    public interface Gtk extends Library {
        int gtk_init_check(Pointer argc, Pointer argv);
        void gtk_main();
        void gtk_main_quit();
        Pointer gtk_window_new(int type);
        void gtk_window_set_title(Pointer window, String title);
        void gtk_window_set_decorated(Pointer window, int decorated);
        void gtk_window_set_modal(Pointer window, int modal);
        void gtk_window_set_accept_focus(Pointer window, int accept);
        void gtk_window_set_focus_on_map(Pointer window, int focus);
        void gtk_window_set_default_size(Pointer window, int width, int height);
        void gtk_window_resize(Pointer window, int width, int height);
        Pointer gtk_widget_get_window(Pointer widget);
        Pointer gtk_widget_get_screen(Pointer widget);
        void gtk_widget_set_app_paintable(Pointer widget, int paintable);
        void gtk_widget_set_visual(Pointer widget, Pointer visual);
        void gtk_widget_add_events(Pointer widget, int events);
        void gtk_widget_show_all(Pointer widget);
        void gtk_widget_destroy(Pointer widget);
        int gtk_widget_get_mapped(Pointer widget);
        void gtk_widget_register_window(Pointer widget, Pointer window);
        void gtk_widget_unregister_window(Pointer widget, Pointer window);
        Pointer gtk_dialog_new();
        Pointer gtk_dialog_add_button(Pointer dialog, String label, int response);
        void gtk_dialog_set_default_response(Pointer dialog, int response);
        Pointer gtk_dialog_get_content_area(Pointer dialog);
        int gtk_dialog_run(Pointer dialog);
        void gtk_dialog_response(Pointer dialog, int response);
        void gtk_container_set_border_width(Pointer container, int width);
        void gtk_container_add(Pointer container, Pointer widget);
        void gtk_box_set_spacing(Pointer box, int spacing);
        Pointer gtk_label_new(String text);
        Pointer gtk_image_new_from_pixbuf(Pointer pixbuf);
        void gtk_drag_dest_set(Pointer widget, int defaults, Pointer targets, int count, int actions);
        void gtk_drag_dest_add_uri_targets(Pointer widget);
        void gtk_drag_get_data(Pointer widget, Pointer context, Pointer target, int time);
        void gtk_drag_finish(Pointer context, int success, int delete, int time);
        int gtk_selection_data_get_length(Pointer selection);
        Pointer gtk_selection_data_get_uris(Pointer selection);
        int gtk_selection_data_set_uris(Pointer selection, StringArray uris);
        int gtk_drag_check_threshold(Pointer widget, int x1, int y1, int x2, int y2);
        Pointer gtk_target_list_new(Pointer targets, int count);
        void gtk_target_list_add_uri_targets(Pointer targets, int info);
        void gtk_target_list_unref(Pointer targets);
        Pointer gtk_drag_begin_with_coordinates(Pointer widget, Pointer targets, int actions, int button,
                                               Pointer event, int x, int y);
        void gtk_drag_set_icon_surface(Pointer context, Pointer surface);
    }

    public interface Gdk extends Library {
        Pointer gdk_display_get_default();
        int gdk_display_get_n_monitors(Pointer display);
        Pointer gdk_display_get_monitor(Pointer display, int index);
        Pointer gdk_display_get_primary_monitor(Pointer display);
        void gdk_monitor_get_geometry(Pointer monitor, Rect geometry);
        void gdk_monitor_get_workarea(Pointer monitor, Rect area);
        Pointer gdk_screen_get_rgba_visual(Pointer screen);
        Pointer gdk_wayland_window_get_wl_surface(Pointer window);
        void gdk_wayland_window_set_use_custom_surface(Pointer window);
        Pointer gdk_wayland_display_get_wl_display(Pointer display);
        Pointer gdk_wayland_display_get_wl_compositor(Pointer display);
        Pointer gdk_window_new(Pointer parent, WindowAttr attributes, int mask);
        void gdk_window_show(Pointer window);
        void gdk_window_destroy(Pointer window);
        void gdk_window_resize(Pointer window, int width, int height);
        int gdk_window_get_scale_factor(Pointer window);
        Pointer gdk_atom_intern(String name, int onlyIfExists);
        int gdk_event_get_coords(Pointer event, DoubleByReference x, DoubleByReference y);
        int gdk_event_get_root_coords(Pointer event, DoubleByReference x, DoubleByReference y);
        int gdk_event_get_event_type(Pointer event);
        int gdk_event_get_button(Pointer event, IntByReference button);
        Pointer gdk_event_get_window(Pointer event);
        Pointer gdk_event_get_device(Pointer event);
        Pointer gdk_device_get_window_at_position_double(Pointer device, Pointer x, Pointer y);
        int gdk_event_get_keyval(Pointer event, IntByReference key);
        int gdk_event_get_scroll_direction(Pointer event, IntByReference direction);
        int gdk_event_get_scroll_deltas(Pointer event, DoubleByReference x, DoubleByReference y);
        Pointer gdk_drag_context_list_targets(Pointer context);
        int gdk_drag_context_get_actions(Pointer context);
        Pointer gdk_drag_context_get_dest_window(Pointer context);
        void gdk_window_register_dnd(Pointer window);
        void gdk_drag_status(Pointer context, int action, int time);
    }

    public interface GObject extends Library {
        NativeLong g_signal_connect_data(Pointer instance, String signal, Callback callback,
                                         Pointer data, Pointer destroy, int flags);
        void g_signal_handler_disconnect(Pointer instance, NativeLong id);
        Pointer g_object_ref(Pointer object);
        void g_object_unref(Pointer object);
    }

    public interface Pixbuf extends Library {
        Pointer gdk_pixbuf_new_from_data(Pointer pixels, int colorSpace, int alpha, int sampleBits,
                                         int width, int height, int stride, Pointer destroy, Pointer data);
    }

    public interface Event extends Callback { int invoke(Pointer widget, Pointer event, Pointer data); }
    public interface SignalObject extends Callback { void invoke(Pointer owner, Pointer value, Pointer data); }

    public static final class Signals {
        private final List<Callback> callbacks = new ArrayList<>();

        public NativeLong connect(Pointer object, String signal, Callback callback) {
            callbacks.add(callback);
            return OBJECT.g_signal_connect_data(object, signal, callback, null, null, 0);
        }

        public void clear() { callbacks.clear(); }
    }

    @Structure.FieldOrder({"x", "y", "width", "height"})
    public static class Rect extends Structure {
        public int x, y, width, height;

        public Rect() {}

        public Rect(int x, int y, int width, int height) {
            this.x = x; this.y = y; this.width = width; this.height = height;
        }

        public Rectangle awt() { return new Rectangle(x, y, width, height); }
    }

    @Structure.FieldOrder({"title", "eventMask", "x", "y", "width", "height", "windowClass",
            "visual", "windowType", "cursor", "wmClassName", "wmClassClass", "overrideRedirect", "typeHint"})
    public static class WindowAttr extends Structure {
        public Pointer title;
        public int eventMask, x, y, width, height, windowClass;
        public Pointer visual;
        public int windowType;
        public Pointer cursor, wmClassName, wmClassClass;
        public int overrideRedirect, typeHint;
    }

    public static boolean escape(Pointer event) {
        IntByReference key = new IntByReference();
        return GDK.gdk_event_get_keyval(event, key) != 0 && key.getValue() == ESCAPE;
    }
}
