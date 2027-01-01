package com.group_finity.mascot.neuro;

import com.group_finity.mascot.wayland.PortalScreenshot;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Foreground window title + process list. Windows only (JNA user32/kernel32), read-only; returns nulls elsewhere. */
public final class Desktop {
    static final boolean WIN = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    /** Test hooks. */
    public static volatile String mockTitle = null;
    public static volatile Set<String> mockProcesses = null;
    public static volatile Boolean mockFullscreen = null;

    private Desktop() {}

    /** Raw foreground title (not filtered). */
    public static String foregroundTitle() {
        if (mockTitle != null) return mockTitle;
        if (!WIN) return null;
        try { return Win.title(); } catch (Throwable t) { return null; }
    }

    /** Title if desktop reading is on and no blacklist keyword matches; else null. */
    public static String readableTitle() {
        if (!NeuroCfg.on("DesktopPeek")) return null;
        String t = foregroundTitle();
        if (t == null || t.trim().isEmpty()) return null;
        if (blacklisted(t)) return null;
        if (t.contains("Neuro") && (t.contains("設定") || t.contains("說話"))) return null; // our own dialogs
        t = t.trim();
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    // ------------------------------------------------------------ "what am I doing?" support

    private static volatile String lastOtherClass = "";
    /** Test hook: window class that goes with mockTitle. */
    public static volatile String mockClass = "";
    private static volatile String lastOther = null;
    private static volatile long lastOtherAt = 0;
    /** Test hook: replaces the visible window list. */
    public static volatile java.util.List<String> mockVisible = null;
    /** Test hook: replaces the screenshot. */
    public static volatile java.awt.image.BufferedImage mockShot = null;

    /** Called every brain tick: remembers the last foreground window that is not one of ours (the talk box takes focus). */
    public static void noteForeground() {
        if (mockTitle != null) { lastOtherClass = mockClass; lastOther = mockTitle; lastOtherAt = System.currentTimeMillis(); return; }
        if (!WIN) return;
        try {
            String[] tc = Win.titleAndClass();
            if (tc == null) return;
            String t = tc[0], c = tc[1];
            if (t == null || t.trim().isEmpty() || c.startsWith("SunAwt") || c.equals("Progman") || c.equals("WorkerW") || c.equals("Shell_TrayWnd")) return;
            lastOtherClass = c; lastOther = t.trim(); lastOtherAt = System.currentTimeMillis();
        } catch (Throwable e) { }
    }

    /** {title, window class} of the program in front right now; null for the desktop, our own windows, private ones, or when peeking is off. */
    public static String[] inFront() {
        String t = lastOther, c = lastOtherClass;
        if (!NeuroCfg.on("DesktopPeek") || t == null || t.isEmpty() || System.currentTimeMillis() - lastOtherAt > 3000 || blacklisted(t)) return null;
        return new String[]{t.length() > 60 ? t.substring(0, 60) : t, c};
    }

    /** Last foreground window of another program (filtered like {@link #readableTitle()}), or null. */
    public static String lastOtherTitle() {
        String t = lastOther;
        if (t == null || System.currentTimeMillis() - lastOtherAt > 30 * 60000L || blacklisted(t)) return null;
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    /** Titles of visible top-level windows of other programs, top first (raw, not filtered). */
    public static java.util.List<String> visibleTitlesRaw() {
        if (mockVisible != null) return mockVisible;
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (!WIN) return out;
        try { Win.visible(out); } catch (Throwable t) { }
        return out;
    }

    /** Visible titles without blacklisted ones, at most {@code max}. */
    public static java.util.List<String> visibleTitles(int max) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (String t : visibleTitlesRaw()) {
            if (blacklisted(t)) continue;
            String s = t.length() > 50 ? t.substring(0, 50) : t;
            if (!out.contains(s)) out.add(s);
            if (out.size() >= max) break;
        }
        return out;
    }

    /** True when a visible window matches the "do not read" keywords (then no screenshot is taken). */
    public static boolean blacklistedVisible() {
        for (String t : visibleTitlesRaw()) if (blacklisted(t)) return true;
        String f = lastOther;
        return f != null && blacklisted(f);
    }

    static boolean screenCaptureSupported() { return WIN || PortalScreenshot.supportedSession(); }

    /** User-selected portal screenshot on Wayland, or the screen under the mouse on Windows. */
    public static String screenshotBase64(int maxW, final java.awt.Window hide) {
        if (maxW <= 0 || mockShot == null && (!screenCaptureSupported() || blacklistedVisible())) return null;
        try {
            java.awt.image.BufferedImage shot = mockShot;
            if (shot == null) {
                final boolean[] wasShown = {false};
                if (hide != null) javax.swing.SwingUtilities.invokeAndWait(() -> { wasShown[0] = hide.isShowing(); if (wasShown[0]) hide.setVisible(false); });
                try {
                    if (wasShown[0]) Thread.sleep(250);
                    if (WIN) {
                        java.awt.Point p = java.awt.MouseInfo.getPointerInfo().getLocation();
                        Rectangle area = null;
                        for (GraphicsDevice d : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                            Rectangle b = d.getDefaultConfiguration().getBounds();
                            if (b.contains(p)) area = b;
                        }
                        if (area == null) area = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration().getBounds();
                        shot = new java.awt.Robot().createScreenCapture(area);
                    } else {
                        shot = PortalScreenshot.capture(maxW);
                        if (shot == null) return null;
                    }
                } finally {
                    if (wasShown[0]) javax.swing.SwingUtilities.invokeLater(() -> { hide.setVisible(true); });
                }
            }
            double k = Math.min(1.0, (double) maxW / shot.getWidth());
            int w = Math.max(1, (int) Math.round(shot.getWidth() * k));
            int h = Math.max(1, (int) Math.round(shot.getHeight() * k));
            java.awt.image.BufferedImage small = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = small.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(shot, 0, 0, w, h, null);
            g.dispose();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(small, "jpg", bo);
            return java.util.Base64.getEncoder().encodeToString(bo.toByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception | LinkageError e) {
            java.util.logging.Logger.getLogger(Desktop.class.getName()).log(java.util.logging.Level.FINE, "Screen capture", e);
            return null;
        }
    }

    /** Never read, whatever the user's own list says: private browsing, banking, password managers. */
    private static final String[] PRIVATE = {"\u7121\u75d5", "incognito", "inprivate", "\u79c1\u5bc6\u700f\u89bd", "private browsing", "\u5bc6\u78bc", "password",
        "\u7db2\u8def\u9280\u884c", "\u7db2\u9280", "proton pass", "bitwarden", "keepass"};

    public static boolean blacklisted(String title) {
        String low = title.toLowerCase(Locale.ROOT);
        for (String k : PRIVATE) if (low.contains(k)) return true;
        for (String k : NeuroCfg.get("TitleBlacklist").split("[,，\n]")) {
            k = k.trim().toLowerCase(Locale.ROOT);
            if (!k.isEmpty() && low.contains(k)) return true;
        }
        return false;
    }

    /** Test hook: replaces the lock screen check. */
    public static volatile Boolean mockLocked = null;

    /** True while the lock screen or another protected screen is in front. */
    public static boolean locked() {
        if (mockLocked != null) return mockLocked;
        if (!WIN) return false;
        try { return Win.locked(); } catch (Throwable t) { return false; }
    }

    /** Test hook: replaces the time since the last key press / mouse move. */
    public static volatile Long mockIdle = null;

    /** Milliseconds since the last key press or mouse move anywhere (Windows only tells when, not what), or -1 if unknown. */
    public static long idleMillis() {
        if (mockIdle != null) return mockIdle;
        if (!WIN) return -1;
        try { return Win.idle(); } catch (Throwable t) { return -1; }
    }

    public static boolean foregroundFullscreen() {
        if (mockFullscreen != null) return mockFullscreen;
        if (!WIN) return false;
        try { return Win.fullscreen(); } catch (Throwable t) { return false; }
    }

    public static Set<String> processNames() {
        if (mockProcesses != null) return mockProcesses;
        Set<String> out = new HashSet<String>();
        if (!WIN) return out;
        try { Win.processes(out); } catch (Throwable t) { }
        return out;
    }

    /** Only loaded on Windows. */
    static final class Win {
        static String title() {
            com.sun.jna.platform.win32.WinDef.HWND h = com.sun.jna.platform.win32.User32.INSTANCE.GetForegroundWindow();
            if (h == null) return null;
            char[] buf = new char[512];
            int n = com.sun.jna.platform.win32.User32.INSTANCE.GetWindowText(h, buf, buf.length);
            return n <= 0 ? "" : new String(buf, 0, n);
        }

        static boolean locked() {
            String[] tc = titleAndClass();      // no foreground window at all: the password screen
            if (lasts(tc == null, System.currentTimeMillis())) return true;
            return tc != null && tc[1].equals("Windows.UI.Core.CoreWindow") && (tc[0].contains("鎖定畫面") || tc[0].contains("Lock Screen"));
        }

        private static long noneSince = 0, noneSeen = 0;
        /** While another window comes to the front (a click on the taskbar) there is none for a moment, too: only when it stays like that the screen is locked. */
        static synchronized boolean lasts(boolean none, long now) {
            if (!none) { noneSince = 0; return false; }
            if (noneSince == 0 || now - noneSeen > 4000) noneSince = now;
            noneSeen = now;
            return now - noneSince >= 1500;
        }

        static long idle() {
            com.sun.jna.platform.win32.WinUser.LASTINPUTINFO i = new com.sun.jna.platform.win32.WinUser.LASTINPUTINFO();
            if (!com.sun.jna.platform.win32.User32.INSTANCE.GetLastInputInfo(i)) return -1;
            return (com.sun.jna.platform.win32.Kernel32.INSTANCE.GetTickCount() - i.dwTime) & 0xFFFFFFFFL;
        }

        static String[] titleAndClass() {
            com.sun.jna.platform.win32.User32 u = com.sun.jna.platform.win32.User32.INSTANCE;
            com.sun.jna.platform.win32.WinDef.HWND h = u.GetForegroundWindow();
            if (h == null) return null;
            char[] buf = new char[512];
            int n = u.GetWindowText(h, buf, buf.length);
            char[] cls = new char[128];
            int m = u.GetClassName(h, cls, cls.length);
            return new String[]{n <= 0 ? "" : new String(buf, 0, n), m <= 0 ? "" : new String(cls, 0, m)};
        }

        static void visible(final java.util.List<String> out) {
            final com.sun.jna.platform.win32.User32 u = com.sun.jna.platform.win32.User32.INSTANCE;
            u.EnumWindows((h, data) -> {
                try {
                    if (!u.IsWindowVisible(h)) return true;
                    if ((u.GetWindowLong(h, com.sun.jna.platform.win32.WinUser.GWL_EXSTYLE) & 0x80) != 0) return true;   // WS_EX_TOOLWINDOW
                    com.sun.jna.platform.win32.WinDef.RECT r = new com.sun.jna.platform.win32.WinDef.RECT();
                    if (u.GetWindowRect(h, r) && (r.right - r.left < 120 || r.bottom - r.top < 80 || r.left <= -30000)) return true;   // tiny or minimised
                    char[] cls = new char[128];
                    int m = u.GetClassName(h, cls, cls.length);
                    String c = m > 0 ? new String(cls, 0, m) : "";
                    if (c.startsWith("SunAwt") || c.equals("Progman") || c.equals("WorkerW") || c.equals("Shell_TrayWnd")
                        || c.equals("Windows.UI.Core.CoreWindow")) return true;
                    char[] buf = new char[512];
                    int n = u.GetWindowText(h, buf, buf.length);
                    if (n <= 0) return true;
                    String t = new String(buf, 0, n).trim();
                    if (!t.isEmpty() && !t.equals("Program Manager")) out.add(t);
                } catch (Throwable e) { }
                return out.size() < 30;
            }, null);
        }

        static boolean fullscreen() {
            com.sun.jna.platform.win32.User32 u = com.sun.jna.platform.win32.User32.INSTANCE;
            com.sun.jna.platform.win32.WinDef.HWND h = u.GetForegroundWindow();
            if (h == null) return false;
            char[] cls = new char[128];
            int n = u.GetClassName(h, cls, cls.length);
            String c = n > 0 ? new String(cls, 0, n) : "";
            if (c.equals("Progman") || c.equals("WorkerW") || c.equals("Shell_TrayWnd") || c.startsWith("SunAwt")) return false;
            com.sun.jna.platform.win32.WinDef.RECT r = new com.sun.jna.platform.win32.WinDef.RECT();
            if (!u.GetWindowRect(h, r)) return false;
            Rectangle w = new Rectangle(r.left, r.top, r.right - r.left, r.bottom - r.top);
            for (GraphicsDevice d : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                Rectangle s = d.getDefaultConfiguration().getBounds();
                double sx = d.getDefaultConfiguration().getDefaultTransform().getScaleX();
                double sy = d.getDefaultConfiguration().getDefaultTransform().getScaleY();
                Rectangle phys = new Rectangle((int) Math.round(s.x * sx), (int) Math.round(s.y * sy), (int) Math.round(s.width * sx), (int) Math.round(s.height * sy));
                if (w.contains(phys) || w.equals(phys) || w.contains(s)) return true;
            }
            return false;
        }

        static void processes(Set<String> out) {
            com.sun.jna.platform.win32.Kernel32 k = com.sun.jna.platform.win32.Kernel32.INSTANCE;
            com.sun.jna.platform.win32.WinNT.HANDLE snap = k.CreateToolhelp32Snapshot(com.sun.jna.platform.win32.Tlhelp32.TH32CS_SNAPPROCESS, new com.sun.jna.platform.win32.WinDef.DWORD(0));
            if (snap == null) return;
            try {
                com.sun.jna.platform.win32.Tlhelp32.PROCESSENTRY32.ByReference e = new com.sun.jna.platform.win32.Tlhelp32.PROCESSENTRY32.ByReference();
                if (k.Process32First(snap, e)) {
                    do { out.add(com.sun.jna.Native.toString(e.szExeFile).toLowerCase(Locale.ROOT)); } while (k.Process32Next(snap, e));
                }
            } finally { k.CloseHandle(snap); }
        }
    }
}
