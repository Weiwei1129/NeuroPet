package com.group_finity.mascot.linux;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public interface GLib extends Library {
    GLib LIB = open("glib-2.0", GLib.class);

    static <T extends Library> T open(String library, Class<T> type) {
        return Native.load(library, type, Collections.singletonMap(Library.OPTION_STRING_ENCODING, "UTF-8"));
    }

    interface Source extends Callback { int invoke(Pointer data); }

    int g_idle_add(Source callback, Pointer data);
    int g_timeout_add(int milliseconds, Source callback, Pointer data);
    int g_source_remove(int id);
    Pointer g_main_loop_new(Pointer context, int running);
    void g_main_loop_run(Pointer loop);
    void g_main_loop_quit(Pointer loop);
    void g_main_loop_unref(Pointer loop);
    Pointer g_variant_parse(Pointer type, String text, Pointer limit, Pointer end, PointerByReference error);
    Pointer g_variant_type_new(String signature);
    void g_variant_type_free(Pointer type);
    Pointer g_variant_get_child_value(Pointer variant, NativeLong index);
    Pointer g_variant_lookup_value(Pointer variant, String key, Pointer expectedType);
    Pointer g_variant_get_string(Pointer variant, Pointer length);
    int g_variant_get_int32(Pointer variant);
    int g_variant_get_uint32(Pointer variant);
    void g_variant_unref(Pointer variant);
    void g_error_free(Pointer error);
    void g_strfreev(Pointer strings);
    int g_setenv(String variable, String value, int overwrite);

    static String text(Pointer pointer) {
        return pointer == null ? null : pointer.getString(0, "UTF-8");
    }

    static IllegalStateException error(String action, PointerByReference slot) {
        Pointer error = slot.getValue();
        if (error == null) return new IllegalStateException(action);
        try {
            // GError begins with a 32-bit domain and a 32-bit code, followed by the message.
            return new IllegalStateException(action + ": " + text(error.getPointer(8)));
        } finally {
            LIB.g_error_free(error);
        }
    }

    /** Owns one-shot callbacks until GLib runs or removes them. */
    final class Sources {
        private final Set<Task> active = new HashSet<>();

        public synchronized Task add(int delayMs, Runnable work) {
            Task task = new Task(work);
            active.add(task);
            task.id = delayMs == 0 ? LIB.g_idle_add(task, null) : LIB.g_timeout_add(delayMs, task, null);
            return task;
        }

        public final class Task implements Source {
            private int id;
            private final Runnable work;

            private Task(Runnable work) { this.work = work; }

            @Override public int invoke(Pointer ignored) {
                synchronized (Sources.this) {
                    id = 0;
                    active.remove(this);
                }
                work.run();
                return 0;
            }

            public void cancel() {
                synchronized (Sources.this) {
                    if (id == 0) return;
                    LIB.g_source_remove(id);
                    id = 0;
                    active.remove(this);
                }
            }
        }
    }
}
