package com.group_finity.mascot.wayland;

import com.group_finity.mascot.linux.GLib;
import com.group_finity.mascot.linux.GtkNative;
import com.group_finity.mascot.linux.LinuxHelper;
import com.group_finity.mascot.linux.SessionBus;
import com.group_finity.mascot.linux.SessionBus.Variant;
import com.sun.jna.Memory;
import com.sun.jna.Pointer;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

import static com.group_finity.mascot.linux.GtkNative.GDK;
import static com.group_finity.mascot.linux.GtkNative.GTK;
import static com.group_finity.mascot.linux.GtkNative.OBJECT;

/** A portal request followed by a native review dialog, including under XWayland. */
public final class PortalScreenshotHelper {
    private static final String SERVICE = "org.freedesktop.portal.Desktop";
    private static final String DESKTOP = "/org/freedesktop/portal/desktop";
    private static final String REQUEST = "org.freedesktop.portal.Request";
    private static final GLib GLIB = GLib.LIB;
    private static final int CANCEL = -6, OK = -5;

    private final GLib.Sources sources = new GLib.Sources();
    private String handle, uri;

    public static void main(String[] args) {
        try {
            if (args.length != 4) throw new IllegalArgumentException("expected four review labels");
            PortalScreenshotHelper helper = new PortalScreenshotHelper();
            URI result = helper.request();
            if (result != null && helper.review(result, args)) LinuxHelper.send(result.toASCIIString());
        } catch (Exception | LinkageError e) {
            System.err.println("NeuroPet screenshot portal: " + e.getMessage());
        }
    }

    private URI request() throws Exception {
        Pointer loop = GLIB.g_main_loop_new(null, 0);
        try (SessionBus bus = new SessionBus()) {
            // Match the returned request path, including portals with an older path format.
            bus.subscribe(SERVICE, REQUEST, "Response", null, null,
                    (connection, sender, path, iface, signal, response, data) -> {
                if (!path.equals(handle)) return;
                try (Variant code = Variant.child(response, 0);
                     Variant result = Variant.child(response, 1);
                     Variant image = result.lookup("uri", "s")) {
                    if (code.unsigned() == 0 && image != null) uri = image.string();
                } finally {
                    GLIB.g_main_loop_quit(loop);
                }
            });
            String token = "neuropet_" + UUID.randomUUID().toString().replace("-", "");
            try (Variant reply = bus.call(SERVICE, DESKTOP, "org.freedesktop.portal.Screenshot",
                    "Screenshot", "('', {'handle_token': <'" + token + "'>, 'interactive': <true>})", 10000)) {
                handle = reply.stringAt(0);
            }
            GLib.Sources.Task timer = sources.add(60000, () -> {
                try (Variant ignored = bus.call(SERVICE, handle, REQUEST, "Close", null, 2000)) {
                    // The portal owns the request.
                } catch (RuntimeException ignored) {
                } finally {
                    GLIB.g_main_loop_quit(loop);
                }
            });
            try { GLIB.g_main_loop_run(loop); }
            finally { timer.cancel(); }
            return uri == null ? null : new URI(uri);
        } finally {
            GLIB.g_main_loop_unref(loop);
        }
    }

    private boolean review(URI image, String[] labels) throws Exception {
        if (!"file".equalsIgnoreCase(image.getScheme()) || image.getAuthority() != null) return false;
        Path file = Paths.get(image);
        if (!Files.isRegularFile(file) || Files.size(file) > 64L * 1024 * 1024) return false;
        if (GTK.gtk_init_check(null, null) == 0) return false;

        Pointer display = GDK.gdk_display_get_default();
        Pointer monitor = GDK.gdk_display_get_primary_monitor(display);
        if (monitor == null) monitor = GDK.gdk_display_get_monitor(display, 0);
        if (monitor == null) return false;
        GtkNative.Rect area = new GtkNative.Rect();
        GDK.gdk_monitor_get_workarea(monitor, area);
        int maxWidth = Math.max(1, (int) (area.width * .72));
        int maxHeight = Math.max(1, (int) (area.height * .58));
        BufferedImage decoded = PortalScreenshot.read(file, Math.max(maxWidth, maxHeight));
        if (decoded == null) return false;
        double scale = Math.min(1, Math.min((double) maxWidth / decoded.getWidth(),
                (double) maxHeight / decoded.getHeight()));
        int width = Math.max(1, (int) (decoded.getWidth() * scale));
        int height = Math.max(1, (int) (decoded.getHeight() * scale));
        BufferedImage preview = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = preview.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(decoded, 0, 0, width, height, null);
        } finally { graphics.dispose(); }

        GtkNative.Pixbuf pixbuf = GLib.open("gdk_pixbuf-2.0", GtkNative.Pixbuf.class);
        byte[] rgba = new byte[width * height * 4];
        int offset = 0;
        for (int color : preview.getRGB(0, 0, width, height, null, 0, width)) {
            rgba[offset++] = (byte) (color >>> 16);
            rgba[offset++] = (byte) (color >>> 8);
            rgba[offset++] = (byte) color;
            rgba[offset++] = (byte) (color >>> 24);
        }
        try (Memory pixels = new Memory(rgba.length)) {
            pixels.write(0, rgba, 0, rgba.length);
            Pointer thumbnail = pixbuf.gdk_pixbuf_new_from_data(pixels, 0, 1, 8, width, height, width * 4, null, null);
            if (thumbnail == null) return false;
            try { return confirm(thumbnail, labels); }
            finally { OBJECT.g_object_unref(thumbnail); }
        }
    }

    private boolean confirm(Pointer thumbnail, String[] labels) {
        Pointer dialog = GTK.gtk_dialog_new();
        GtkNative.Signals signals = new GtkNative.Signals();
        try {
            GTK.gtk_window_set_title(dialog, labels[0]);
            GTK.gtk_window_set_modal(dialog, 1);
            GTK.gtk_dialog_add_button(dialog, labels[3], CANCEL);
            GTK.gtk_dialog_add_button(dialog, labels[2], OK);
            GTK.gtk_dialog_set_default_response(dialog, CANCEL);
            Pointer panel = GTK.gtk_dialog_get_content_area(dialog);
            GTK.gtk_container_set_border_width(panel, 12);
            GTK.gtk_box_set_spacing(panel, 10);
            GTK.gtk_container_add(panel, GTK.gtk_label_new(labels[1]));
            GTK.gtk_container_add(panel, GTK.gtk_image_new_from_pixbuf(thumbnail));
            GTK.gtk_widget_show_all(panel);

            signals.connect(dialog, "key-press-event", (GtkNative.Event) (widget, event, data) -> {
                if (!GtkNative.escape(event)) return 0;
                GTK.gtk_dialog_response(dialog, CANCEL);
                return 1;
            });
            GLib.Sources.Task timer = sources.add(60000, () -> GTK.gtk_dialog_response(dialog, CANCEL));
            try { return GTK.gtk_dialog_run(dialog) == OK; }
            finally { timer.cancel(); }
        } finally {
            GTK.gtk_widget_destroy(dialog);
            signals.clear();
        }
    }
}
