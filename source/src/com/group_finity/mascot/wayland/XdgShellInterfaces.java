// Adapted from Shimeji-Desktop for NeuroPet. See SHIMEJI-DESKTOP-LICENSE.txt in the JAR.
package com.group_finity.mascot.wayland;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.util.ArrayList;
import java.util.List;

/**
 * Hand-built native {@code struct wl_interface} definitions for the
 * {@code xdg_shell} protocol from {@code xdg-shell.xml}.
 * <p>
 * Unlike the core {@code wl_*_interface} symbols, the xdg-shell interface
 * structures are not exported by {@code libwayland-client}; they are normally
 * generated into each client binary by {@code wayland-scanner}. Since this
 * port talks to libwayland directly via JNA, the structs are constructed here
 * in native memory with the same names, versions, method signatures, and type
 * arrays as the generated C protocol code.
 * <p>
 * NeuroPet binds xdg-shell version 1 for GNOME overlay hosts.
 */
public final class XdgShellInterfaces {

    private XdgShellInterfaces() {
    }

    /** Keeps all native memory alive for the lifetime of the process. */
    private static final List<Object> KEEPALIVE = new ArrayList<>();

    /** Native {@code struct wl_message}. */
    @Structure.FieldOrder({"name", "signature", "types"})
    public static class WlMessage extends Structure {
        public Pointer name;
        public Pointer signature;
        public Pointer types;

        public WlMessage() {
        }

        public WlMessage(Pointer p) {
            super(p);
        }
    }

    /** Native {@code struct wl_interface}. */
    @Structure.FieldOrder({"name", "version", "methodCount", "methods", "eventCount", "events"})
    public static class WlInterface extends Structure {
        public Pointer name;
        public int version;
        public int methodCount;
        public Pointer methods;
        public int eventCount;
        public Pointer events;
    }

    private static final class Msg {
        final String name;
        final String signature;
        final Pointer[] types;

        Msg(String name, String signature, Pointer... types) {
            this.name = name;
            this.signature = signature;
            this.types = types;
        }
    }

    static final Pointer XDG_WM_BASE;
    static final Pointer XDG_SURFACE;
    static final Pointer XDG_TOPLEVEL;

    static {
        Pointer wlSurface = require(DirectWayland.protocolSymbol("wl_surface_interface"));
        Pointer wlSeat = require(DirectWayland.protocolSymbol("wl_seat_interface"));
        Pointer wlOutput = require(DirectWayland.protocolSymbol("wl_output_interface"));
        WlInterface toplevel = new WlInterface();
        XDG_TOPLEVEL = toplevel.getPointer();
        buildInterface(toplevel, "xdg_toplevel", new Msg[] {
                new Msg("destroy", ""),
                new Msg("set_parent", "?o", XDG_TOPLEVEL),
                new Msg("set_title", "s"),
                new Msg("set_app_id", "s"),
                new Msg("show_window_menu", "ouii", wlSeat),
                new Msg("move", "ou", wlSeat),
                new Msg("resize", "ouu", wlSeat),
                new Msg("set_max_size", "ii"),
                new Msg("set_min_size", "ii"),
                new Msg("set_maximized", ""),
                new Msg("unset_maximized", ""),
                new Msg("set_fullscreen", "?o", wlOutput),
                new Msg("unset_fullscreen", ""),
                new Msg("set_minimized", ""),
        }, new Msg[] {
                new Msg("configure", "iia"),
                new Msg("close", ""),
        });

        WlInterface surface = new WlInterface();
        XDG_SURFACE = surface.getPointer();
        buildInterface(surface, "xdg_surface", new Msg[] {
                new Msg("destroy", ""),
                new Msg("get_toplevel", "n", XDG_TOPLEVEL),
                new Msg("get_popup", "n?oo", null, XDG_SURFACE, null), // unused
                new Msg("set_window_geometry", "iiii"),
                new Msg("ack_configure", "u"),
        }, new Msg[] { new Msg("configure", "u") });

        WlInterface shell = new WlInterface();
        XDG_WM_BASE = shell.getPointer();
        buildInterface(shell, "xdg_wm_base", new Msg[] {
                new Msg("destroy", ""),
                new Msg("create_positioner", "n"), // unused
                new Msg("get_xdg_surface", "no", XDG_SURFACE, wlSurface),
                new Msg("pong", "u"),
        }, new Msg[] { new Msg("ping", "u") });
    }

    private static Pointer require(Pointer p) {
        if (p == null) {
            throw new IllegalStateException("required Wayland interface symbol not found");
        }
        return p;
    }

    private static Pointer cstring(String s) {
        byte[] bytes = Native.toByteArray(s, "UTF-8");
        Memory mem = new Memory(bytes.length + 1L);
        mem.write(0, bytes, 0, bytes.length);
        mem.setByte(bytes.length, (byte) 0);
        KEEPALIVE.add(mem);
        return mem;
    }

    private static Pointer buildMessages(Msg[] messages) {
        if (messages == null || messages.length == 0) {
            return null;
        }

        int messageSize = new WlMessage().size();
        Memory array = new Memory((long) messages.length * messageSize);
        array.clear();
        KEEPALIVE.add(array);

        for (int i = 0; i < messages.length; i++) {
            Msg m = messages[i];
            WlMessage wm = new WlMessage(array.share((long) i * messageSize));
            wm.name = cstring(m.name);
            wm.signature = cstring(m.signature);

            if (!m.signature.isEmpty()) {
                int arguments = m.signature.replace("?", "").length();
                Memory typesMem = new Memory((long) arguments * Native.POINTER_SIZE);
                typesMem.clear();
                for (int j = 0; j < m.types.length; j++) {
                    typesMem.setPointer((long) j * Native.POINTER_SIZE, m.types[j]);
                }
                KEEPALIVE.add(typesMem);
                wm.types = typesMem;
            } else {
                wm.types = null;
            }

            wm.write();
        }

        return array;
    }

    private static void buildInterface(WlInterface iface, String name, Msg[] methods, Msg[] events) {
        iface.name = cstring(name);
        iface.version = 1;
        iface.methodCount = methods.length;
        iface.methods = buildMessages(methods);
        iface.eventCount = events == null ? 0 : events.length;
        iface.events = buildMessages(events);
        iface.write();
        KEEPALIVE.add(iface);
    }
}
