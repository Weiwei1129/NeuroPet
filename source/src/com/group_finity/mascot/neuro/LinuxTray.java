package com.group_finity.mascot.neuro;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.SwingUtilities;

/** Native StatusNotifierItem helper; fall back to AWT if its optional dependencies are absent. */
public final class LinuxTray {
    private static final Logger log = Logger.getLogger(LinuxTray.class.getName());

    private LinuxTray() { }

    public static void start(Consumer<String> action, Runnable fallback,
                             String settings, String summon, String pause, String exit) {
        Thread thread = new Thread(() -> {
            Process child = null;
            try (InputStream in = LinuxTray.class.getResourceAsStream("/linux_tray.py")) {
                if (in == null) throw new IllegalStateException("Native tray resource is missing");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1;) bytes.write(buffer, 0, n);
                String source = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                ProcessBuilder builder = new ProcessBuilder("python3", "-u", "-c", source,
                        new File("./img/icon.png").getAbsolutePath(), settings, summon, pause, exit)
                        .redirectError(ProcessBuilder.Redirect.INHERIT);
                if (com.group_finity.mascot.generic.WaylandDesktop.enabled()) {
                    builder.environment().put("NEUROPET_TRAY_MENU_ONLY", "1");
                }
                child = builder.start();
                final Process running = child;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try { running.getOutputStream().close(); } catch (Exception ignored) { }
                    running.destroy();
                }, "NeuroLinuxTrayStop"));
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        child.getInputStream(), StandardCharsets.UTF_8))) {
                    String command;
                    while ((command = reader.readLine()) != null) {
                        if ("READY".equals(command)) {
                            log.info("Native Linux StatusNotifierItem registered");
                        } else if ("OPEN".equals(command) || "SETTINGS".equals(command) ||
                                "SUMMON".equals(command) || "PAUSE".equals(command) ||
                                "EXIT".equals(command)) {
                            final String event = command;
                            SwingUtilities.invokeLater(() -> action.accept(event));
                        }
                    }
                }
                child.waitFor();
            } catch (Exception e) {
                log.log(Level.INFO, "Native Linux tray unavailable", e);
            } finally {
                if (child != null) child.destroy();
                SwingUtilities.invokeLater(fallback);
            }
        }, "NeuroLinuxTray");
        thread.setDaemon(true);
        thread.start();
    }
}
