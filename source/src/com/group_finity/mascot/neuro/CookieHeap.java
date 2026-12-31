package com.group_finity.mascot.neuro;

import com.group_finity.mascot.Mascot;
import com.group_finity.mascot.generic.WaylandDesktop;
import com.group_finity.mascot.neuro.Cookie.Piece;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/**
 * A whole pile of cookies out of nowhere. They rain down and lie on each other: every place in the pile stands on two others, and whoever has nothing below rolls down, so that it never trembles, and what is above comes down when one is taken
 * out. All of them are drawn in one window (a window for every one would be far too slow); only the one in the hand has its own.
 * A place: row r from the floor, and h, counted in half cookies from the left end of the screen; r and h are both even or both odd.
 */
final class CookieHeap {
    private CookieHeap() {}
    static final int POUR = 40, MAX = 200;                                 // how many at once, how many altogether
    private static final int RAIN_MS = 45, HIGH = 460;
    private static final Map<Integer, Piece> cell = new HashMap<Integer, Piece>();         // lock: Cookie.all, like everything here
    private static final Map<Mascot, Long> pause = new WeakHashMap<Mascot, Long>();
    static int ground = 100;                                               // so many half cookies wide
    private static int left0 = 0, rain = 0, lastArea = 0, byHand = 0;      // where the ground begins, how many are still to come
    private static double middle;
    private static long next = 0;
    private static boolean sweeping = false, moved = false;
    private static Point pileAnchor;
    private static Rectangle pileArea;

    static Rectangle area(Rectangle fallback) {
        synchronized (Cookie.all) {
            return pileAnchor == null ? fallback : Cookie.areaAt(pileAnchor.x, pileAnchor.y, fallback);
        }
    }

    private static void selectArea(Rectangle requested, boolean empty) {
        if (!WaylandDesktop.enabled() || !empty) return;
        pileAnchor = new Point((int) requested.getCenterX(), (int) requested.getCenterY());
        pileArea = requested;
    }

    private static double big() { return Songs.scaling(); }
    private static double dx() { return 0.41 * Cookie.SIZE * big(); }
    private static double dy() { return 0.5 * Cookie.SIZE * big(); }
    private static int key(int r, int h) { return r * 10000 + h; }
    private static void ground(Rectangle a) { left0 = a.x; ground = Math.max(8, (int) (a.width / dx()) - 1); }
    private static double x(int h) { return left0 + (h + 0.5) * dx(); }
    private static double floor(Rectangle a) { return a.y + a.height - Cookie.SIZE * big() / 2 + big(); }
    private static boolean filled(int r, int h) { return r < 0 || h < 0 || h >= ground || cell.containsKey(key(r, h)); }

    static int size() { synchronized (Cookie.all) { return cell.size(); } }
    static boolean raining() { synchronized (Cookie.all) { return rain > 0; } }
    static boolean any() { synchronized (Cookie.all) { return rain > 0 || !cell.isEmpty(); } }

    // ------------------------------------------------------------ from the user

    /** So many of them, on the pile that is there already, or else beside her. How many will come. */
    static int pour(Mascot m, int n, Rectangle a) {
        synchronized (Cookie.all) {
            int there = rain; for (Piece p : Cookie.all) if (p.heap) there++;
            n = Math.max(0, Math.min(n, MAX - there));
            if (n == 0) return 0;
            selectArea(a, there == 0);
            a = area(a);
            ground(a);
            boolean here = rain > 0; for (Piece p : cell.values()) here |= p.row > 1 && Math.abs(p.x - middle) < 60 * big();
            if (!here) {
                double x = m == null ? a.getCenterX() : m.getAnchor().x + (m.isLookRight() ? 1 : -1) * 190 * big(), side = 150 * big();
                if (m != null && (x < a.x + side || x > a.x + a.width - side)) x = 2.0 * m.getAnchor().x - x;
                middle = Math.max(a.x + side, Math.min(a.x + a.width - side, x));
            }
            sweeping = false; rain += n;
            Cookie.run();
            return n;
        }
    }
    /** One more, from there. False: there are too many. */
    static boolean one(double x, double y) {
        Rectangle a = Cookie.areaAt(x, y, Cookie.area(null)); final List<Mascot> l = Brain.mascots();
        synchronized (Cookie.all) {
            int there = rain; for (Piece p : Cookie.all) if (p.heap) there++;
            if (there >= MAX) return false;
            selectArea(a, there == 0);
            if (!a.equals(area(a))) return Cookie.drop(x, y, null) != null;
            ground(a);
            for (Piece p : Cookie.all) if (!p.heap && p.lies && p.owner == null && p.comes == null && !apart(p)
                    && (pileAnchor == null || a.equals(Cookie.areaAt(p.x, p.y, a)))) { p.heap = true; land(p, a); }
            Piece p = new Piece(); p.x = x + (Brain.rnd.nextDouble() - 0.5) * 8 * big(); p.y = y; p.vy = big(); p.angle = Brain.rnd.nextDouble() * 360; p.spin = (Brain.rnd.nextDouble() - 0.5) * 16; p.heap = true;
            Cookie.all.add(p); sweeping = false;
            if (++byHand % 25 == 0) { java.util.Collections.shuffle(l, Brain.rnd); if (!l.isEmpty() && !Brain.quiet()) Brain.later(200, () -> Brain.aside(l.get(0), "cookie.pile")); }
            Cookie.run();
            return true;
        }
    }
    /** Away with all of them, from the top down. */
    static void sweep() { synchronized (Cookie.all) { rain = 0; sweeping = true; } }
    static void forget() { rain = 0; sweeping = false; cell.clear(); byHand = 0; moved = true; pileAnchor = null; pileArea = null; }

    // ------------------------------------------------------------ one step; true: something moves

    static boolean step(Rectangle a, long now) {
        synchronized (Cookie.all) {
            ground(a);
            if (pileAnchor != null) pileArea = a;
            boolean busy = rain > 0 || sweeping;
            if (rain > 0 && now >= next) {
                next = now + RAIN_MS; rain--;
                Piece p = new Piece();
                double s = (1.1 + 0.16 * Math.sqrt(cell.size() * 4)) * dx() * 2;
                p.x = Math.max(left0 + 3 * dx(), Math.min(left0 + (ground - 3) * dx(), middle + Math.max(-2.2, Math.min(2.2, Brain.rnd.nextGaussian())) * s));
                p.y = Math.max(a.y + 20, floor(a) - (HIGH - 40 - 30 * Brain.rnd.nextDouble()) * big()); p.vy = 2 * big(); p.angle = Brain.rnd.nextDouble() * 360; p.spin = (Brain.rnd.nextDouble() - 0.5) * 16; p.heap = true;
                Cookie.all.add(p);
            }
            if (sweeping) {
                List<Piece> l = new ArrayList<Piece>(); for (Piece p : Cookie.all) if (p.heap && p.owner == null) l.add(p);
                l.sort((p, q) -> Double.compare(p.y, q.y));
                for (int i = 0; i < Math.min(l.size(), 1 + l.size() / 14); i++) { Piece p = l.get(i); out(p); Cookie.all.remove(p); }
                if (l.isEmpty()) { sweeping = false; cell.clear(); }
                moved = true;
            }
            List<Piece> l = new ArrayList<Piece>(cell.values());
            l.sort((p, q) -> p.row - q.row);
            for (Piece p : l) {
                double tx = x(p.half) + (p.front - 4.5) * 0.36 * big(), ty = floor(a) - p.row * dy() + (p.row == 0 ? 0 : (p.front * 7 % 3 - 1.5) * 0.8 * big()), d = Math.hypot(tx - p.x, ty - p.y);
                if (d > 0.01) {
                    p.vy = Math.min(p.vy + 1.3 * big(), 15 * big());
                    double go = Math.max(p.vy, 4 * big()), was = p.x;
                    if (d <= go) { p.x = tx; p.y = ty; } else { p.x += (tx - p.x) * go / d; p.y += (ty - p.y) * go / d; }
                    p.angle += Math.toDegrees((p.x - was) / (Cookie.SIZE * big() / 2)) * 0.8;
                    busy = moved = true;
                    if (d > go) continue;
                }
                boolean l0 = filled(p.row - 1, p.half - 1), r0 = filled(p.row - 1, p.half + 1);
                if (l0 && r0) { if (!p.lies) { p.lies = true; p.vy = 0; p.since = now; } continue; }
                boolean right = l0 || !r0 && Brain.rnd.nextBoolean();
                cell.remove(key(p.row, p.half)); p.row--; p.half += right ? 1 : -1; cell.put(key(p.row, p.half), p); p.lies = false; busy = true;
            }
            int at = a.hashCode(); if (at != lastArea) { lastArea = at; moved = true; }
            return busy;
        }
    }

    /** It belongs to somebody, or to a game: it lies for itself. */
    private static boolean apart(Piece p) { return p.stake || p.yours || p.only != null || p.victim != null; }
    /** Does it come down on the pile (one of the rain: or on the ground)? Then it has its place there now. */
    static boolean land(Piece p, Rectangle a) {
        synchronized (Cookie.all) {
            if (p.heap) moved = true;
            if (!p.heap && (cell.isEmpty() || apart(p) || pileArea != null && !pileArea.equals(a))) return false;
            int h = (int) Math.floor((p.x - left0) / dx());
            h = Math.max(0, Math.min(ground - 1, h));
            int top = -1;
            for (Piece q : cell.values()) if (Math.abs(q.half - h) <= 1) top = Math.max(top, q.row);
            if (top < 0 && !p.heap) return false;
            top++;
            double y = floor(a) - top * dy();
            if (p.y < y) return false;
            if (!p.heap && p.y > y + 2 * dy() && Math.abs(p.vx) > 4 * big()) { p.x -= p.vx * 1.2; p.vx *= -0.35; return false; }       // thrown against the side of it
            if ((h + top) % 2 != 0) { double side = p.x - x(h); h += side >= 0 && h + 1 < ground || h == 0 ? 1 : -1; }
            p.heap = true; p.lies = false; p.vx = 0; p.vy = Math.min(p.vy, 9 * big()); p.y = Math.min(p.y, y); p.row = top; p.half = h;
            cell.put(key(top, h), p);
            moved = true;
            return true;
        }
    }
    /** It is taken out of the pile. */
    static void out(Piece p) {
        synchronized (Cookie.all) { if (!p.heap) return; p.heap = false; if (cell.get(key(p.row, p.half)) == p) cell.remove(key(p.row, p.half)); moved = true; }
        Cookie.run();
    }
    /** In the rain, or in its place? */
    static boolean placed(Piece p) { return p.heap && cell.get(key(p.row, p.half)) == p; }

    // ------------------------------------------------------------ who eats from it

    /** Nothing lies on it, and somebody on the floor gets there. */
    private static boolean open(Piece p) { return p.lies && p.comes == null && !cell.containsKey(key(p.row + 1, p.half - 1)) && !cell.containsKey(key(p.row + 1, p.half + 1)); }
    /** The nearest one for her, or null. */
    static Piece nearest(Mascot m, long now) {
        List<Mascot> all = Brain.mascots();
        synchronized (Cookie.all) {
            Long t = pause.get(m);
            if (rain > 0 || sweeping || t != null && now < t) return null;
            Piece best = null; double d = 1e9, up = 60 * big();
            for (Piece p : cell.values()) { double e = Math.abs(m.getAnchor().x - p.x); for (Mascot o : all) if (o != m && Math.abs(o.getAnchor().x - p.x) < 72 * big()) { e += 400 * big(); break; } if (e < d && Math.abs(m.getAnchor().y - p.y) <= up && open(p)) { d = e; best = p; } }
            return best;
        }
    }
    /** Not one after the other: she takes her time. */
    static void rests(Mascot m, long ms) { synchronized (Cookie.all) { pause.put(m, System.currentTimeMillis() + ms); } }

    // ------------------------------------------------------------ how it looks

    private static EffectWindow w;                    // on the thread of the windows
    private static volatile Rectangle where = new Rectangle();
    /** What lies in front is lower. */
    static List<Piece> drawn() {
        List<Piece> l = new ArrayList<Piece>();
        synchronized (Cookie.all) { for (Piece p : Cookie.all) if (p.heap && p.owner == null) l.add(p); }
        l.sort((p, q) -> Double.compare(p.y + p.front, q.y + q.front));
        return l;
    }
    static void paint(Graphics2D g, int x0, int y0) {
        int s = (int) Math.round(Cookie.SIZE * big());
        for (Piece p : drawn()) g.drawImage(Cookie.sprite(p.bites, p.angle, s), (int) Math.round(p.x) - s / 2 - x0, (int) Math.round(p.y) - s / 2 - y0, null);
    }
    /** The one that is seen there (on the screen), or null. */
    static Piece at(int x, int y) {
        List<Piece> l = drawn(); double r = Cookie.SIZE * big() * 0.46;
        for (int i = l.size() - 1; i >= 0; i--) if (Math.hypot(l.get(i).x - x, l.get(i).y - y) <= r) return l.get(i);
        return null;
    }
    private static final class Face extends JComponent {
        @Override protected void paintComponent(Graphics g) { CookieHeap.paint((Graphics2D) g, where.x, where.y); }
    }
    static void show(final Rectangle a) {
        final boolean seen; final Rectangle b;
        synchronized (Cookie.all) {
            if (!moved) return;
            moved = false;
            boolean s = false; for (Piece p : Cookie.all) if (p.heap) { s = true; break; }
            seen = s;
            int up = (int) (HIGH * big()), y = Math.max(a.y, a.y + a.height - up);
            b = new Rectangle(a.x, y, a.width, a.y + a.height - y);
        }
        SwingUtilities.invokeLater(() -> {
            if (w == null) {
                if (!seen) return;
                Face face = new Face();
                face.setPreferredSize(new Dimension(b.width, b.height));
                face.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
                face.addMouseListener(new java.awt.event.MouseAdapter() { @Override public void mousePressed(java.awt.event.MouseEvent e) { if (SwingUtilities.isLeftMouseButton(e)) { Piece p = at(where.x + e.getX(), where.y + e.getY()); if (p != null) Cookie.grab(p); } } });
                w = new EffectWindow("NeuroCookies", face, true);
            }
            where = b;
            w.setBounds(b);
            if (seen) w.redraw();
            if (w.isVisible() != seen && !Bubble.mockUnseen) w.setVisible(seen);
            if (!seen) { w.dispose(); w = null; where = new Rectangle(); }
        });
    }
}
