package com.group_finity.mascot.wayland;

import com.sun.jna.Callback;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** File drag and drop on the direct renderer's Wayland connection and GLib loop. */
final class WaylandFileTransfer implements AutoCloseable {
    private static final String URI_LIST = "text/uri-list";
    private static final int COPY = 1, LIMIT = 1 << 20, TIMEOUT = 10000;
    private static final int CLOEXEC = 02000000, NONBLOCK = 04000, GET_FLAGS = 3, SET_FLAGS = 4;

    interface Handler {
        int target(Pointer surface, double x, double y);
        void enter(int id);
        boolean drop(int id, String[] paths);
        void ended(int id);
    }

    private final DirectWayland wayland;
    private final Pointer manager, device;
    private final Map<Pointer, Offer> offers = new HashMap<>();
    private final Set<Transfer> transfers = new HashSet<>();
    private Handler handler;
    private Offer current;
    private Pointer targetSurface;
    private int enterSerial, target;
    private Export export;

    WaylandFileTransfer(DirectWayland wayland, Pointer manager, Pointer seat) {
        this.wayland = wayland;
        this.manager = manager;
        device = wayland.create(manager, 1, DirectWayland.protocolSymbol("wl_data_device_interface"),
                wayland.version(manager), null, seat);
        wayland.listen(device,
                (DirectWayland.ObjectEvent) (data, object, offer) -> wayland.guard(() -> offers.put(offer, new Offer(offer))),
                (DragEnter) (data, object, serial, surface, x, y, proxy) -> wayland.guard(() -> {
                    leave();
                    current = offers.get(proxy);
                    targetSurface = surface;
                    enterSerial = serial;
                    motion(x, y);
                }),
                (DirectWayland.Empty) (data, object) -> wayland.guard(this::leave),
                (DirectWayland.Motion) (data, object, time, x, y) -> wayland.guard(() -> motion(x, y)),
                (DirectWayland.Empty) (data, object) -> wayland.guard(this::drop),
                (DirectWayland.ObjectEvent) (data, object, offer) -> wayland.guard(() -> {
                    Offer selection = offers.get(offer);
                    if (selection != null && selection != current) selection.close();
                }));
    }

    void setHandler(Handler handler) { this.handler = handler; }

    private void motion(int x, int y) {
        if (current == null || handler == null) return;
        int next = current.uriList && (current.actions & COPY) != 0
                ? handler.target(targetSurface, DirectWayland.fixed(x), DirectWayland.fixed(y)) : 0;
        if (!current.accepted || target != next) {
            wayland.send(current.proxy, 0, enterSerial, next == 0 ? null : URI_LIST);
            if (current.version >= 3) wayland.send(current.proxy, 4, next == 0 ? 0 : COPY, next == 0 ? 0 : COPY);
            if (next != 0) handler.enter(next);
            current.accepted = true;
            target = next;
        }
    }

    private void leave() {
        if (current != null) current.close();
        current = null;
        targetSurface = null;
        target = 0;
    }

    private void drop() {
        if (current == null || target == 0 || current.version >= 3 && current.selectedAction != COPY) {
            leave();
            return;
        }
        Offer offer = current;
        int sprite = target;
        current = null;
        target = 0;
        targetSurface = null;
        int[] pipe = new int[2];
        if (wayland.system.pipe2(pipe, CLOEXEC) != 0) {
            offer.close();
            return;
        }
        if (!nonblocking(pipe[0])) {
            wayland.system.close(pipe[0]);
            wayland.system.close(pipe[1]);
            offer.close();
            return;
        }
        try { wayland.send(offer.proxy, 1, URI_LIST, pipe[1]); }
        finally { wayland.system.close(pipe[1]); }
        new Receive(pipe[0], offer, sprite).start(WaylandLoop.IN);
    }

    boolean start(int id, String uri, Pointer origin, int serial, Pointer icon, Runnable disposeIcon) {
        byte[] payload = (uri + "\r\n").getBytes(StandardCharsets.UTF_8);
        if (export != null || payload.length > LIMIT) return false;
        Pointer source = wayland.create(manager, 0, DirectWayland.protocolSymbol("wl_data_source_interface"),
                wayland.version(manager), (Object) null);
        export = new Export(id, source, payload, disposeIcon);
        wayland.listen(source, (DirectWayland.TextEvent) (data, object, mime) -> {},
                (Send) (data, object, mime, fd) -> {
                    Export drag = export;
                    if (drag != null && object.equals(drag.source) && URI_LIST.equals(mime) && nonblocking(fd))
                        new Write(fd, drag.payload).start(WaylandLoop.OUT);
                    else wayland.system.close(fd);
                },
                (DirectWayland.Empty) (data, object) -> end(),
                (DirectWayland.Empty) (data, object) -> {},
                (DirectWayland.Empty) (data, object) -> end(),
                (DirectWayland.NumberEvent) (data, object, action) -> {});
        wayland.send(source, 0, URI_LIST);
        if (wayland.version(source) >= 3) wayland.send(source, 2, COPY);
        wayland.send(device, 0, source, origin, icon, serial);
        if (icon != null) wayland.buffers().commit(icon);
        return true;
    }

    private void end() {
        Export drag = export;
        export = null;
        if (drag == null) return;
        wayland.destroy(drag.source, 1);
        drag.disposeIcon.run();
        if (handler != null) handler.ended(drag.id);
    }

    private boolean nonblocking(int fd) {
        int flags = wayland.system.fcntl(fd, GET_FLAGS, 0);
        return flags >= 0 && wayland.system.fcntl(fd, SET_FLAGS, flags | NONBLOCK) == 0;
    }

    @Override public void close() {
        end();
        leave();
        for (Transfer transfer : transfers.toArray(new Transfer[0])) transfer.close();
        for (Offer offer : offers.values().toArray(new Offer[0])) offer.close();
        wayland.release(device, 2, 2);
    }

    private final class Offer implements AutoCloseable {
        final Pointer proxy;
        final int version;
        boolean uriList, accepted;
        int actions, selectedAction;

        Offer(Pointer proxy) {
            this.proxy = proxy;
            version = wayland.version(proxy);
            actions = version >= 3 ? 0 : COPY;
            wayland.listen(proxy,
                    (DirectWayland.TextEvent) (data, object, mime) -> uriList |= URI_LIST.equals(mime),
                    (DirectWayland.NumberEvent) (data, object, mask) -> actions = mask,
                    (DirectWayland.NumberEvent) (data, object, action) -> selectedAction = action);
        }

        @Override public void close() {
            if (offers.remove(proxy) != null) wayland.destroy(proxy, 2);
        }
    }

    private abstract class Transfer implements AutoCloseable {
        final int fd;
        WaylandLoop.Source io, timeout;

        Transfer(int fd) { this.fd = fd; }

        void start(int condition) {
            transfers.add(this);
            io = wayland.loop.watch(fd, condition, (readyFd, events, data) -> {
                if ((events & (8 | 32)) != 0) close();
                else wayland.guard(() -> ready(events));
                return transfers.contains(this) ? 1 : 0;
            });
            timeout = wayland.loop.later(TIMEOUT, this::close);
        }

        abstract void ready(int conditions);

        @Override public void close() {
            if (!transfers.remove(this)) return;
            if (io != null) io.cancel();
            if (timeout != null) timeout.cancel();
            wayland.system.close(fd);
        }
    }

    private final class Receive extends Transfer {
        final Offer offer;
        final int id;
        final Memory buffer = new Memory(8192);
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Receive(int fd, Offer offer, int id) { super(fd); this.offer = offer; this.id = id; }

        @Override void ready(int conditions) {
            for (;;) {
                int count = wayland.system.read(fd, buffer, new NativeLong(buffer.size())).intValue();
                if (count < 0) {
                    if (Native.getLastError() != DirectWayland.AGAIN) close();
                    return;
                }
                if (count == 0) {
                    String[] paths = localPaths(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                    if (paths.length > 0 && handler != null && handler.drop(id, paths) && offer.version >= 3)
                        wayland.send(offer.proxy, 3);
                    close();
                    return;
                }
                if (count > LIMIT - bytes.size()) {
                    close();
                    return;
                }
                byte[] chunk = buffer.getByteArray(0, count);
                bytes.write(chunk, 0, count);
            }
        }

        @Override public void close() {
            if (!transfers.contains(this)) return;
            super.close();
            buffer.close();
            offer.close();
        }
    }

    private final class Write extends Transfer {
        final Memory bytes;
        final int length;
        int offset;
        Write(int fd, byte[] payload) {
            super(fd);
            length = payload.length;
            bytes = new Memory(length);
            bytes.write(0, payload, 0, length);
        }

        @Override void ready(int conditions) {
            if ((conditions & 16) != 0) { close(); return; }
            int count = wayland.system.write(fd, bytes.share(offset), new NativeLong(length - offset)).intValue();
            if (count > 0) {
                offset += count;
                if (offset == length) close();
            } else if (count == 0 || Native.getLastError() != DirectWayland.AGAIN) close();
        }

        @Override public void close() {
            if (!transfers.contains(this)) return;
            super.close();
            bytes.close();
        }
    }

    static String[] localPaths(String text) {
        List<String> files = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            try {
                URI uri = new URI(line);
                String host = uri.getAuthority(), path = uri.getPath();
                if ("file".equalsIgnoreCase(uri.getScheme()) && (host == null || host.equalsIgnoreCase("localhost"))
                        && path != null && path.startsWith("/") && path.indexOf(0) < 0) files.add(path);
            } catch (java.net.URISyntaxException ignored) { }
        }
        return files.toArray(new String[0]);
    }

    private static final class Export {
        final int id;
        final Pointer source;
        final byte[] payload;
        final Runnable disposeIcon;
        Export(int id, Pointer source, byte[] payload, Runnable disposeIcon) {
            this.id = id; this.source = source; this.payload = payload; this.disposeIcon = disposeIcon;
        }
    }

    public interface DragEnter extends Callback {
        void invoke(Pointer data, Pointer device, int serial, Pointer surface, int x, int y, Pointer offer);
    }
    public interface Send extends Callback { void invoke(Pointer data, Pointer source, String mime, int fd); }
}
