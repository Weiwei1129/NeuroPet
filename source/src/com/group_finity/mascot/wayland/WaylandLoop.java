package com.group_finity.mascot.wayland;

import com.group_finity.mascot.linux.GLib;
import com.sun.jna.Callback;
import com.sun.jna.Pointer;

import java.util.HashSet;
import java.util.Set;

/** Explicit GLib context shared by the direct Wayland socket, frame pump and GIO signals. */
final class WaylandLoop implements AutoCloseable {
    static final int IN = 1, OUT = 4, ERROR = 8 | 16 | 32;
    private static final Context GLIB = GLib.open("glib-2.0", Context.class);
    private final Pointer context = GLIB.g_main_context_new();
    private final Pointer loop = GLIB.g_main_loop_new(context, 0);
    private final Set<Source> active = new HashSet<>();
    private boolean closed;

    WaylandLoop() { GLIB.g_main_context_push_thread_default(context); }

    void run() { GLIB.g_main_loop_run(loop); }
    void quit() { GLIB.g_main_loop_quit(loop); }

    synchronized Source later(int milliseconds, Runnable runnable) {
        if (closed) return null;
        Pointer source = milliseconds == 0 ? GLIB.g_idle_source_new() : GLIB.g_timeout_source_new(milliseconds);
        Source task = new Source(source);
        task.callback = (GLib.Source) ignored -> {
            try { runnable.run(); }
            finally { task.cancel(); }
            return 0;
        };
        return attach(task);
    }

    synchronized Source watch(int fd, int condition, FdReady action) {
        if (closed) return null;
        Source task = new Source(GLIB.g_unix_fd_source_new(fd, condition | ERROR));
        task.callback = (FdReady) (actualFd, events, data) -> {
            int keep = action.invoke(actualFd, events, data);
            if (keep == 0) task.cancel();
            return keep;
        };
        return attach(task);
    }

    private Source attach(Source task) {
        active.add(task);
        GLIB.g_source_set_callback(task.source, task.callback, null, null);
        GLIB.g_source_attach(task.source, context);
        return task;
    }

    @Override public synchronized void close() {
        closed = true;
        for (Source task : active.toArray(new Source[0])) task.cancel();
        GLIB.g_main_context_pop_thread_default(context);
        GLIB.g_main_loop_unref(loop);
        GLIB.g_main_context_unref(context);
    }

    final class Source {
        private final Pointer source;
        private Callback callback;
        Source(Pointer source) { this.source = source; }

        void cancel() {
            synchronized (WaylandLoop.this) {
                if (!active.remove(this)) return;
                GLIB.g_source_destroy(source);
                GLIB.g_source_unref(source);
            }
        }
    }

    public interface FdReady extends Callback { int invoke(int fd, int condition, Pointer data); }

    public interface Context extends GLib {
        Pointer g_main_context_new();
        void g_main_context_push_thread_default(Pointer context);
        void g_main_context_pop_thread_default(Pointer context);
        void g_main_context_unref(Pointer context);
        Pointer g_idle_source_new();
        Pointer g_timeout_source_new(int milliseconds);
        Pointer g_unix_fd_source_new(int fd, int condition);
        void g_source_set_callback(Pointer source, Callback callback, Pointer data, Pointer destroy);
        int g_source_attach(Pointer source, Pointer context);
        void g_source_destroy(Pointer source);
        void g_source_unref(Pointer source);
    }
}
