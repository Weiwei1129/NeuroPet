package com.group_finity.mascot.neuro;

import com.group_finity.mascot.generic.WaylandDesktop;
import com.sun.jna.Platform;
import com.sun.jna.platform.unix.X11;
import com.sun.jna.ptr.IntByReference;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

final class PortalScreenshot {
    private PortalScreenshot() {}

    static boolean supportedSession() {
        return Platform.isLinux() && !GraphicsEnvironment.isHeadless() && Session.WAYLAND;
    }

    private static final class Session {
        static final boolean WAYLAND = WaylandDesktop.enabled()
                || "wayland".equalsIgnoreCase(System.getenv("XDG_SESSION_TYPE"))
                || hasWaylandDisplay() || isXWayland();
    }

    private static boolean hasWaylandDisplay() {
        String display = System.getenv("WAYLAND_DISPLAY");
        return display != null && !display.isEmpty();
    }

    private static boolean isXWayland() {
        if (System.getenv("DISPLAY") == null) return false;
        try {
            X11 x11 = X11.INSTANCE;
            X11.Display display = x11.XOpenDisplay(null);
            if (display == null) return false;
            try {
                return x11.XQueryExtension(display, "XWAYLAND",
                        new IntByReference(), new IntByReference(), new IntByReference());
            } finally {
                x11.XCloseDisplay(display);
            }
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    static BufferedImage capture(int maxSize) throws Exception {
        String source;
        try (InputStream in = PortalScreenshot.class.getResourceAsStream("/portal_screenshot.py")) {
            if (in == null) throw new IOException("Screenshot portal resource is missing");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1;) bytes.write(buffer, 0, n);
            source = bytes.toString("UTF-8");
        }
        ProcessBuilder builder = new ProcessBuilder("python3", "-u", "-c", source,
                Lang.t("檢查螢幕截圖"), Lang.t("確認這張畫面可以給本機看圖模型看。"), Lang.t("使用這張截圖"), Lang.t("取消"))
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        // Even when the pet itself uses XWayland, review the image on native Wayland.
        builder.environment().put("GDK_BACKEND", "wayland");
        if ("".equals(builder.environment().get("WAYLAND_DISPLAY"))) builder.environment().remove("WAYLAND_DISPLAY");
        Process helper = builder.start();
        try (BufferedReader output = new BufferedReader(new InputStreamReader(
                helper.getInputStream(), StandardCharsets.UTF_8))) {
            helper.getOutputStream().close();
            if (!helper.waitFor(135, TimeUnit.SECONDS) || helper.exitValue() != 0) return null;
            String result = output.readLine();
            if (result == null || result.isEmpty()) return null;
            URI uri = new URI(result);
            if (!"file".equalsIgnoreCase(uri.getScheme()) || uri.getAuthority() != null) return null;
            return read(Paths.get(uri), maxSize);
        } finally {
            if (helper.isAlive()) helper.destroyForcibly();
        }
    }

    /** Load a bounded image for review. The portal owns the original file. */
    private static BufferedImage read(Path file, int maxSize) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > 64L * 1024 * 1024) return null;
        try (ImageInputStream input = ImageIO.createImageInputStream(file.toFile())) {
            if (input == null) return null;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int size = Math.max(reader.getWidth(0), reader.getHeight(0));
                int step = Math.max(1, size / maxSize);
                ImageReadParam params = reader.getDefaultReadParam();
                params.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, params);
            } finally {
                reader.dispose();
            }
        }
    }
}
