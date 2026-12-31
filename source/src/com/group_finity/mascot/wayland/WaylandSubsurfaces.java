package com.group_finity.mascot.wayland;

import com.group_finity.mascot.linux.GLib;
import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;

import java.util.HashMap;
import java.util.Map;

/** Wayland objects that GTK does not expose, on GTK's existing display connection. */
final class WaylandSubsurfaces implements AutoCloseable {
    private static final int DESTROY = 1; // WL_MARSHAL_FLAG_DESTROY
    private static final int ARGB8888 = 0;
    private final Client client = GLib.open("wayland-client", Client.class);
    private final NativeLibrary symbols = NativeLibrary.getInstance("wayland-client");
    private final LibC libc = GLib.open("c", LibC.class);
    private final Memory arguments = new Memory(6L * Native.POINTER_SIZE);
    private final Map<Pointer, Buffer> buffers = new HashMap<>();
    private final Pointer compositor;
    private Pointer subcompositor, shm;
    private final Global global = (data, object, id, name, version) -> {
        if (name.equals("wl_subcompositor")) subcompositor = bind(object, id, name);
        else if (name.equals("wl_shm")) shm = bind(object, id, name);
    };
    private final GlobalRemove removed = (data, object, id) -> {};
    private final Release release = (data, object) -> {
        Buffer current = buffers.get(object);
        if (current != null) {
            current.busy = false;
            current.released.run();
        }
    };
    private final Memory bufferListener = listener(release);

    WaylandSubsurfaces(Pointer display, Pointer compositor) {
        this.compositor = compositor;
        try {
            if (display == null || compositor == null)
                throw new IllegalStateException("GTK has no Wayland display or compositor");
            Pointer registry = call(display, 1, "wl_registry", 0, 0, (Object) null);
            if (registry == null) throw new IllegalStateException("could not open the Wayland registry");
            try (Memory callbacks = listener(global, removed)) {
                try {
                    if (client.wl_proxy_add_listener(registry, callbacks, null) != 0
                            || client.wl_display_roundtrip(display) < 0 || subcompositor == null || shm == null)
                        throw new IllegalStateException("compositor did not supply wl_subcompositor and wl_shm");
                } finally {
                    client.wl_proxy_destroy(registry);
                }
            }
        } catch (RuntimeException | LinkageError e) {
            close();
            throw e;
        }
    }

    Pointer child(Pointer surface, Pointer parent) {
        return call(subcompositor, 1, "wl_subsurface", 1, 0, null, surface, parent);
    }

    void place(Pointer role, Pointer sibling) { request(role, 2, sibling); }
    void move(Pointer role, int x, int y) { request(role, 1, x, y); }
    void destroyChild(Pointer role) { call(role, 0, null, 1, DESTROY); }
    void commit(Pointer surface) { request(surface, 6); }

    void input(Pointer surface, int[] rectangles, int length) {
        Pointer region = call(compositor, 1, "wl_region", client.wl_proxy_get_version(compositor), 0, (Object) null);
        if (region == null) throw new IllegalStateException("could not create sprite input region");
        try {
            for (int i = 0; i < length; i += 4)
                request(region, 1, rectangles[i], rectangles[i + 1], rectangles[i + 2], rectangles[i + 3]);
            request(surface, 5, region);
        } finally {
            call(region, 0, null, 1, DESTROY);
        }
    }

    void attach(Pointer surface, Buffer buffer, int scale) {
        buffer.busy = true;
        request(surface, 8, scale);
        request(surface, 1, buffer.object, 0, 0);
        request(surface, 2, 0, 0, buffer.width / scale, buffer.height / scale);
    }

    Buffer buffer(int width, int height, Runnable released) {
        return new Buffer(width, height, released);
    }

    private void request(Pointer object, int opcode, Object... values) {
        call(object, opcode, null, client.wl_proxy_get_version(object), 0, values);
    }

    private Pointer bind(Pointer registry, int id, String type) {
        try (Memory name = new Memory(type.length() + 1L)) {
            name.setString(0, type, "UTF-8");
            return call(registry, 0, type, 1, 0, id, name, 1, null);
        }
    }

    private Pointer call(Pointer object, int opcode, String type, int version, int flags, Object... values) {
        if (values.length == 0)
            return client.wl_proxy_marshal_array_flags(object, opcode, symbol(type), version, flags, null);
        for (int i = 0; i < values.length; i++) {
            long offset = (long) i * Native.POINTER_SIZE;
            Object value = values[i];
            if (value instanceof Integer) arguments.setInt(offset, (Integer) value);
            else arguments.setPointer(offset, (Pointer) value);
        }
        return client.wl_proxy_marshal_array_flags(object, opcode, symbol(type), version, flags, arguments);
    }

    private Pointer symbol(String type) {
        return type == null ? null : symbols.getGlobalVariableAddress(type + "_interface");
    }

    private static Memory listener(Callback... callbacks) {
        Memory callbacksAddress = new Memory((long) callbacks.length * Native.POINTER_SIZE);
        for (int i = 0; i < callbacks.length; i++)
            callbacksAddress.setPointer((long) i * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(callbacks[i]));
        return callbacksAddress;
    }

    @Override public void close() {
        for (Buffer buffer : buffers.values().toArray(new Buffer[0])) buffer.close();
        if (shm != null) client.wl_proxy_destroy(shm); // wl_shm v1 has no release request
        if (subcompositor != null) call(subcompositor, 0, null, 1, DESTROY);
        bufferListener.close();
        arguments.close();
    }

    final class Buffer implements AutoCloseable {
        final int width, height;
        final Pointer pixels, object;
        final Runnable released;
        private final long size;
        boolean busy;

        Buffer(int width, int height, Runnable released) {
            this.width = width;
            this.height = height;
            this.size = (long) width * height * 4;
            this.released = released;
            if (size <= 0 || size > Integer.MAX_VALUE)
                throw new IllegalArgumentException("invalid shared sprite size");
            int fd = libc.memfd_create("neuropet-sprite", 1); // MFD_CLOEXEC
            if (fd < 0) throw new IllegalStateException("could not open sprite shared memory");
            Pointer mapping = null;
            try {
                if (libc.ftruncate(fd, new NativeLong(size)) != 0)
                    throw new IllegalStateException("could not size sprite shared memory");
                mapping = libc.mmap(null, new NativeLong(size), 3, 1, fd, new NativeLong(0));
                long address = Pointer.nativeValue(mapping);
                if (mapping == null || address == -1 || Native.POINTER_SIZE == 4 && address == 0xffffffffL) {
                    mapping = null;
                    throw new IllegalStateException("could not map sprite shared memory");
                }
                Pointer pool = call(shm, 0, "wl_shm_pool", 1, 0, null, fd, (int) size);
                if (pool == null) throw new IllegalStateException("could not create sprite shared-memory pool");
                try {
                    object = call(pool, 0, "wl_buffer", 1, 0, null, 0, width, height, width * 4, ARGB8888);
                } finally {
                    call(pool, 1, null, 1, DESTROY);
                }
                if (object == null) throw new IllegalStateException("could not create sprite Wayland buffer");
                if (client.wl_proxy_add_listener(object, bufferListener, null) != 0) {
                    call(object, 0, null, 1, DESTROY);
                    throw new IllegalStateException("could not track sprite buffer releases");
                }
                pixels = mapping;
                buffers.put(object, this);
            } catch (RuntimeException | LinkageError e) {
                if (mapping != null) libc.munmap(mapping, new NativeLong(size));
                throw e;
            } finally {
                libc.close(fd);
            }
        }

        @Override public void close() {
            buffers.remove(object);
            call(object, 0, null, 1, DESTROY);
            libc.munmap(pixels, new NativeLong(size));
        }
    }

    public interface Global extends Callback {
        void invoke(Pointer data, Pointer registry, int id, String name, int version);
    }

    public interface GlobalRemove extends Callback {
        void invoke(Pointer data, Pointer registry, int id);
    }

    public interface Release extends Callback {
        void invoke(Pointer data, Pointer buffer);
    }

    public interface Client extends Library {
        Pointer wl_proxy_marshal_array_flags(Pointer object, int opcode, Pointer iface, int version,
                                             int flags, Pointer arguments);
        int wl_proxy_add_listener(Pointer proxy, Pointer listener, Pointer data);
        int wl_proxy_get_version(Pointer proxy);
        void wl_proxy_destroy(Pointer proxy);
        int wl_display_roundtrip(Pointer display);
    }

    public interface LibC extends Library {
        int memfd_create(String name, int flags);
        int ftruncate(int fd, NativeLong size);
        Pointer mmap(Pointer address, NativeLong size, int prot, int flags, int fd, NativeLong offset);
        int munmap(Pointer address, NativeLong size);
        int close(int fd);
    }
}
