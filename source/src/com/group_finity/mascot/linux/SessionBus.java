package com.group_finity.mascot.linux;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

import java.util.ArrayList;
import java.util.List;

/** The narrow GIO D-Bus API used by the Wayland helpers. */
public final class SessionBus implements AutoCloseable {
    private static final Gio GIO = GLib.open("gio-2.0", Gio.class);
    private static final GLib GLIB = GLib.LIB;
    private static final String BUS = "org.freedesktop.DBus";
    private static final String BUS_PATH = "/org/freedesktop/DBus";
    private final Pointer connection;
    private final List<Subscription> subscriptions = new ArrayList<>();

    public interface Gio extends Library {
        Pointer g_bus_get_sync(int busType, Pointer cancellable, PointerByReference error);
        Pointer g_dbus_connection_call_sync(Pointer connection, String bus, String path, String iface,
                String method, Pointer parameters, Pointer replyType, int flags, int timeout,
                Pointer cancellable, PointerByReference error);
        int g_dbus_connection_signal_subscribe(Pointer connection, String sender, String iface,
                String signal, String path, String firstArgument, int flags, Signal callback,
                Pointer data, Pointer destroy);
        void g_dbus_connection_signal_unsubscribe(Pointer connection, int id);
        void g_object_unref(Pointer value);
    }

    public interface Signal extends Callback {
        void invoke(Pointer connection, String sender, String path, String iface, String signal,
                    Pointer parameters, Pointer data);
    }

    private static final class Subscription {
        final int id;
        final Signal callback;

        Subscription(int id, Signal callback) {
            this.id = id;
            this.callback = callback;
        }
    }

    public SessionBus() {
        PointerByReference error = new PointerByReference();
        connection = GIO.g_bus_get_sync(2, null, error); // G_BUS_TYPE_SESSION
        if (connection == null) throw GLib.error("Session D-Bus is unavailable", error);
    }

    public Variant call(String service, String path, String iface, String method,
                        String arguments, int timeoutMs) {
        PointerByReference error = new PointerByReference();
        try (Variant parameters = arguments == null ? null : Variant.parse(arguments)) {
            Pointer result = GIO.g_dbus_connection_call_sync(connection, service, path, iface, method,
                    parameters == null ? null : parameters.value, null, 0, timeoutMs, null, error);
            if (result == null) throw GLib.error(iface + "." + method, error);
            return new Variant(result);
        }
    }

    public String owner(String name) {
        try (Variant result = call(BUS, BUS_PATH, BUS, "GetNameOwner", "(" + quote(name) + ",)", 2000)) {
            return result.stringAt(0);
        }
    }

    public void watchOwner(String name, Runnable lost) {
        subscribe(BUS, BUS, "NameOwnerChanged", BUS_PATH, name, (conn, sender, path, iface, signal, args, data) -> {
            try (Variant old = new Variant(GLIB.g_variant_get_child_value(args, new NativeLong(1)));
                 Variant current = new Variant(GLIB.g_variant_get_child_value(args, new NativeLong(2)))) {
                if (!old.string().equals(current.string())) lost.run();
            }
        });
    }

    public void subscribe(String sender, String iface, String signal, String path,
                          String firstArgument, Signal callback) {
        int id = GIO.g_dbus_connection_signal_subscribe(connection, sender, iface, signal, path,
                firstArgument, 0, callback, null, null);
        subscriptions.add(new Subscription(id, callback));
    }

    public static String quote(String value) {
        return com.group_finity.mascot.neuro.Http.q(value);
    }

    @Override public void close() {
        for (Subscription subscription : subscriptions) {
            GIO.g_dbus_connection_signal_unsubscribe(connection, subscription.id);
        }
        subscriptions.clear();
        GIO.g_object_unref(connection);
    }

    public static final class Variant implements AutoCloseable {
        private final Pointer value;
        private Variant(Pointer value) { this.value = value; }

        static Variant parse(String text) {
            PointerByReference error = new PointerByReference();
            Pointer parsed = GLIB.g_variant_parse(null, text, null, null, error);
            if (parsed == null) throw GLib.error("Invalid D-Bus arguments", error);
            return new Variant(parsed);
        }

        public Variant child(int index) {
            return new Variant(GLIB.g_variant_get_child_value(value, new NativeLong(index)));
        }
        public String string() { return GLib.text(GLIB.g_variant_get_string(value, null)); }
        public Variant lookup(String key, String signature) {
            Pointer type = GLIB.g_variant_type_new(signature);
            try {
                Pointer found = GLIB.g_variant_lookup_value(value, key, type);
                return found == null ? null : new Variant(found);
            } finally {
                GLIB.g_variant_type_free(type);
            }
        }
        public int intAt(int index) {
            try (Variant child = child(index)) { return child.integer(); }
        }
        public int integer() { return GLIB.g_variant_get_int32(value); }
        public int unsigned() { return GLIB.g_variant_get_uint32(value); }
        public String stringAt(int index) {
            try (Variant child = child(index)) { return child.string(); }
        }
        public static Variant child(Pointer tuple, int index) {
            return new Variant(GLIB.g_variant_get_child_value(tuple, new NativeLong(index)));
        }
        @Override public void close() { GLIB.g_variant_unref(value); }
    }
}
