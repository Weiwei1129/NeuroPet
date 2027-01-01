package com.group_finity.mascot.wayland;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.util.ArrayList;
import java.util.List;

/**
 * Hand-built native {@code struct wl_interface} definitions for the
 * {@code wp_viewporter} / {@code wp_viewport} protocol.
 */
final class ViewporterInterfaces {

    private ViewporterInterfaces() {
    }

    static final int DESTROY = 0;
    static final int GET_VIEWPORT = 1;
    static final int SET_SOURCE = 1;
    static final int SET_DESTINATION = 2;

    private static final List<Object> KEEPALIVE = new ArrayList<>();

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

    static final Pointer VIEWPORT;
    static final Pointer VIEWPORTER;

    static {
        Pointer wlSurface = DirectWayland.protocolSymbol("wl_surface_interface");
        if (wlSurface == null) {
            throw new IllegalStateException("required Wayland interface symbol not found: wl_surface_interface");
        }

        Msg[] viewportRequests = {
                new Msg("destroy", ""),
                new Msg("set_source", "ffff", (Pointer) null, (Pointer) null, (Pointer) null, (Pointer) null),
                new Msg("set_destination", "ii", (Pointer) null, (Pointer) null),
        };
        VIEWPORT = buildInterface("wp_viewport", 1, viewportRequests, new Msg[0]);

        Msg[] viewporterRequests = {
                new Msg("destroy", ""),
                new Msg("get_viewport", "no", VIEWPORT, wlSurface),
        };
        VIEWPORTER = buildInterface("wp_viewporter", 1, viewporterRequests, new Msg[0]);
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

            if (m.types != null && m.types.length > 0) {
                Memory typesMem = new Memory((long) m.types.length * Native.POINTER_SIZE);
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

    private static Pointer buildInterface(String name, int version, Msg[] methods, Msg[] events) {
        WlInterface iface = new WlInterface();
        iface.name = cstring(name);
        iface.version = version;
        iface.methodCount = methods.length;
        iface.methods = buildMessages(methods);
        iface.eventCount = events == null ? 0 : events.length;
        iface.events = buildMessages(events);
        iface.write();
        KEEPALIVE.add(iface);
        return iface.getPointer();
    }
}
