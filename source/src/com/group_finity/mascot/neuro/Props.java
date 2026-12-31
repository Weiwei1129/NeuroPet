package com.group_finity.mascot.neuro;

import com.group_finity.mascot.Mascot;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/**
 * Things the user takes out of the menu, that lie on the floor or hang at the mouse: a bottle of banana rum (for the turtle; Neuro and Evil want none of it) and a memory module (they eat it; the real memory is not touched).
 * Who goes there and what is seen meanwhile: action/Taste.java; the turtle afterwards: action/Tipsy.java. The pictures: tools_src/draw2/put_drunk.py, put_ram.py.
 */
public final class Props {
    private Props() {}
    private static final Logger log = Logger.getLogger(Props.class.getName());
    static final String RUM = "rum", RAM = "ram", CORK = "cork";
    static final int MANY = 5, FULL = 4;
    static final long FULL_MS = 8 * 60000L, STALE_MS = 6 * 60000L;
    /** For the tests. */
    static volatile long NOTICE_MS = 600, EMPTY_MS = 20000, DRUNK_MS = 38000, MOST_MS = 100000;
    /** Test hook: what happened. */
    static volatile java.util.function.Consumer<String> told = null;
    private static void tell(String s) { log.fine(s); java.util.function.Consumer<String> c = told; if (c != null) c.accept(s); }

    static final class Thing {
        final String kind; int state;                                      // rum: 0 corked, 1 open, 2 empty; ram: 0 whole, 1 bitten
        double x, y, vx, vy, angle, alpha = 1;                             // the middle of its lower edge
        boolean held, lies, sipped, refused, noticed;
        long since = System.currentTimeMillis(), claimed, near, girl, ends;
        Mascot owner, comes, wanted;
        EffectWindow w; int drawn = -1;
        Thing(String kind) { this.kind = kind; }
    }
    private static final List<Thing> all = new ArrayList<Thing>();         // lock: all
    private static final Map<Mascot, java.util.ArrayDeque<Long>> had = new WeakHashMap<Mascot, java.util.ArrayDeque<Long>>();       // lock: all
    private static final Map<Mascot, Long> tipsy = new WeakHashMap<Mascot, Long>();       // lock: all
    private static Thread thread;

    static List<Thing> things() { synchronized (all) { return new ArrayList<Thing>(all); } }
    static boolean turtle(Mascot m) { return "Tuteling".equals(Brain.base(m.getImageSet())); }
    /** How high it is, in pixels of the characters' pictures (the files have a small edge). */
    private static double high(Thing p) { return p.kind.equals(RAM) ? 17.1 : p.kind.equals(CORK) ? 11.4 : p.state == 0 ? 49 : 45.6; }
    private static String file(Thing p) { return p.kind.equals(CORK) ? "cork" : p.kind + "_" + p.state; }

    // ------------------------------------------------------------ from the user

    /** One near this one (null: in the middle); it falls down there. */
    static Thing give(String kind, Mascot m) {
        Rectangle a = Cookie.area(m); double big = Songs.scaling(), x = m == null ? a.x + a.width / 2.0 : m.getAnchor().x + (m.isLookRight() ? 1 : -1) * (120 + 60 * Brain.rnd.nextDouble()) * big;
        if (x < a.x + 70 * big || x > a.x + a.width - 70 * big) x = m == null ? a.x + a.width / 2.0 : 2.0 * m.getAnchor().x - x;
        Thing p = new Thing(kind); p.x = x; p.y = Math.max(a.y + 60 * big, (m == null ? a.y + a.height * 0.6 : m.getBounds().y)); p.wanted = kind.equals(RAM) && m != null && !turtle(m) ? m : null;
        synchronized (all) { int n = 0; for (Thing q : all) if (q.kind.equals(kind) && q.state < 2) n++; if (n >= MANY) return null; all.add(p); run(); }
        if (m != null) Brain.touch(Brain.life(m));
        tell("give " + kind);
        return p;
    }
    static void clear() { List<Thing> l; synchronized (all) { l = new ArrayList<Thing>(all); all.clear(); tipsy.clear(); } for (Thing p : l) hide(p); }
    static void sober() { synchronized (all) { for (Map.Entry<Mascot, Long> e : tipsy.entrySet()) e.setValue(System.currentTimeMillis()); } }
    private static void run() { if (thread == null || !thread.isAlive()) { thread = new Thread(Props::loop, "NeuroProps"); thread.setDaemon(true); thread.start(); } }
    private static void gone(Thing p) { synchronized (all) { all.remove(p); } hide(p); }

    private static void loop() {
        long think = 0;
        try {
            while (true) {
                long now = System.currentTimeMillis(); List<Thing> l;
                synchronized (all) { if (all.isEmpty() && tipsy.isEmpty()) { thread = null; break; } l = new ArrayList<Thing>(all); }
                Rectangle a = Cookie.area(null); boolean busy = false;
                for (Thing p : l) try {
                    busy |= move(p, Cookie.areaAt(p.x, p.y - high(p) * Songs.scaling() / 2, a), now);
                    show(p);
                } catch (Throwable t) { log.log(Level.FINE, "prop", t); }
                if (now - think > 200) { think = now; try { think(l, now); } catch (Throwable t) { log.log(Level.FINE, "prop", t); } }
                Replay.things(l);
                Thread.sleep(busy ? 25 : 70);
            }
        } catch (InterruptedException e) { }
        Replay.things(new ArrayList<Thing>());
    }
    private static boolean button() { Boolean b = Petting.mockButton; return b != null ? b : NeuroMenus.button(false); }
    private static volatile long let = 0;
    /** The mouse holds one: the buttons are not for the menus. */
    public static boolean inHand() { synchronized (all) { for (Thing p : all) if (p.held) return true; } return System.currentTimeMillis() - let < 250; }

    /** False: it lies still. */
    private static boolean move(Thing p, Rectangle a, long now) {
        double big = Songs.scaling(), h = high(p) * big, half = p.kind.equals(RAM) ? 22 * big : p.kind.equals(CORK) ? 5 * big : 14 * big;
        if (p.ends > 0) { p.alpha = Math.max(0, Math.min(1, (p.ends - now) / 900.0)); if (now >= p.ends) { gone(p); return false; } }
        if (p.owner != null) { p.x = p.owner.getAnchor().x + (turtle(p.owner) ? (p.owner.isLookRight() ? 46.5 : -46.5) * big : 0); p.y = p.owner.getAnchor().y; return false; }
        if (p.held) {
            Point c = Brain.cursorNow();
            if (c != null) { double x = c.x, y = c.y + h / 2; p.vx += (x - p.x - p.vx) * 0.5; p.vy += (y - p.y - p.vy) * 0.5; p.x = x; p.y = y; }
            p.angle += (Math.max(-32, Math.min(32, p.vx * 1.6)) - p.angle) * 0.35;                       // it hangs a little behind
            if (!button()) drop(p, now);
            return true;
        }
        double floor = a.y + a.height + 0.8 * big;
        if (p.lies && p.y >= floor - 1) return p.ends > 0;
        p.lies = false; p.vy = Math.min(p.vy + 1.5 * big, 34 * big); p.x += p.vx; p.y += p.vy;
        if (p.kind.equals(CORK)) p.angle += p.vx * 3; else p.angle += (Math.max(-40, Math.min(40, p.vx * 1.8)) - p.angle) * 0.3;
        if (p.x < a.x + half) { p.x = a.x + half; p.vx = Math.abs(p.vx) * 0.5; }
        if (p.x > a.x + a.width - half) { p.x = a.x + a.width - half; p.vx = -Math.abs(p.vx) * 0.5; }
        if (p.y >= floor) {
            p.y = floor;
            if (p.vy > 6 * big) { p.vy *= p.kind.equals(CORK) ? -0.5 : -0.3; p.vx *= 0.6; }
            else { p.vy = 0; p.vx *= 0.75; if (!p.kind.equals(CORK)) p.angle *= 0.5; if (Math.abs(p.vx) < 0.6) { p.vx = 0; p.lies = true; p.since = now; if (!p.kind.equals(CORK)) p.angle = 0; tell("lies " + p.kind); } }
        }
        return true;
    }

    private static void grab(Thing p) {
        if (p.owner != null || p.ends > 0) return;
        p.held = true; p.lies = false; p.comes = p.wanted = null; p.vx = p.vy = 0; p.near = p.girl = 0; p.refused = false;
        tell("held " + p.kind);
    }
    /** The mouse lets go of it. */
    private static void drop(Thing p, long now) {
        p.held = false; let = now; p.since = now; p.near = p.girl = 0; p.refused = false;
        double big = Songs.scaling(), n = Math.hypot(p.vx, p.vy), lim = 38 * big; if (n > lim) { p.vx *= lim / n; p.vy *= lim / n; }
        if (n > 15 * big) { tell("thrown"); return; }
        Mascot m = nearest(p, 62 * big);
        if (m == null || Brain.left(m)) { tell("dropped"); return; }
        Brain.touch(Brain.life(m)); Brain.life(m).cooldownUntil = 0; p.vx = p.vy = 0;
        if (p.kind.equals(RUM)) { if (!turtle(m)) refuse(p, m); else if (p.state == 2) tell("empty"); else p.wanted = m; return; }
        if (turtle(m)) { hop(p, m, 5); Brain.sayCategory(m, "ram.see", true); tell("hard"); return; }
        if (full(m)) { hop(p, m, 5); Brain.sayCategory(m, "ram.full", true); tell("full"); return; }
        if (!Brain.onFloor(m) || !free(m)) { p.wanted = m; return; }
        p.comes = m; p.claimed = now; p.near = 1;                            // (near: right into her hands)
        if (!Brain.actNow(m, "Ram")) { p.comes = null; p.near = 0; p.wanted = m; return; }
        Brain.sayCategory(m, "ram.see", true); tell("fed " + Brain.base(m.getImageSet()));
    }
    private static Mascot nearest(Thing p, double near) {
        Mascot best = null; double mid = p.y - high(p) * Songs.scaling() / 2;
        for (Mascot m : Brain.mascots()) {
            Rectangle b = m.getBounds(); double d = turtle(m) ? Math.hypot(p.x - m.getAnchor().x, mid - m.getAnchor().y + 20) : Math.hypot(p.x - b.getCenterX(), (mid - b.getCenterY()) * 0.75);
            if (d < near) { near = d; best = m; }
        }
        return best;
    }
    /** Away from her, in a small arc. */
    private static void hop(Thing p, Mascot m, double k) { double big = Songs.scaling(); p.lies = false; p.vx = (p.x < m.getAnchor().x ? -k : k) * big; p.vy = -10 * big; }
    private static void refuse(Thing p, final Mascot m) {
        hop(p, m, 7); p.refused = true; tell("refused " + Brain.base(m.getImageSet()));
        if (Brain.interruptible(m) && Brain.onFloor(m) && Brain.actNow(m, "StandUp")) m.setLookRight(p.x < m.getAnchor().x);      // she turns away from it
        Brain.sayCategory(m, "rum.no", true);
    }

    // ------------------------------------------------------------ who wants it

    static boolean full(Mascot m) { synchronized (all) { return count(m, FULL_MS) >= FULL; } }
    private static int count(Mascot m, long ms) { java.util.ArrayDeque<Long> d = had.get(m); if (d == null) return 0; while (!d.isEmpty() && System.currentTimeMillis() - d.peekFirst() > ms) d.pollFirst(); return d.size(); }
    /** Has something to do with one of them just now. */
    public static boolean busy(Mascot m) { String b = Brain.behaviorName(m); return b.equals("Rum") || b.equals("Ram") || b.equals("Drunk") || Hide.in(m); }
    private static boolean free(Mascot m) {
        String b = Brain.behaviorName(m);
        if (Brain.left(m) || Hide.in(m) || m.isDragging() || b.equals("Rum") || b.equals("Ram") || Songs.sings(m) || Petting.isDown(m) || Roles.of(m) != null || Cookie.dines(m)) return false;
        return b.equals("Drunk") || Brain.interruptible(m) || !Brain.contact(b) && !Brain.protectedBehavior(b);
    }
    private static boolean taken(List<Thing> l, Mascot m) { for (Thing p : l) if (p.owner == m || p.comes == m) return true; return false; }

    private static void think(List<Thing> l, long now) {
        for (final Thing p : l) {
            if (p.kind.equals(CORK)) { if (p.lies && p.ends == 0 && now - p.since > 6000) p.ends = now + 900; continue; }
            String does = p.kind.equals(RUM) ? "Rum" : "Ram";
            if (p.owner != null) {
                if (Brain.left(p.owner) || !Brain.behaviorName(p.owner).equals(does)) fallsOut(p, now);
                continue;
            }
            if (p.kind.equals(RUM) && p.state == 2) { if (p.held) p.since = now; else if (p.lies && p.ends == 0 && now - p.since > EMPTY_MS) p.ends = now + 900; continue; }
            if (p.comes != null && (Brain.left(p.comes) || !Brain.behaviorName(p.comes).equals(does) && now - p.claimed > 900 || now - p.claimed > (p.held ? 60000 : 25000))) { p.comes = null; if (p.held) p.claimed = now + 20000; }
            if (p.held && p.kind.equals(RUM) && !p.refused) {                                                    // under her nose
                Mascot g = nearest(p, 60 * Songs.scaling()); if (g == null || turtle(g)) p.girl = 0; else if (p.girl == 0) p.girl = now; else if (now - p.girl > 1300 && !Brain.midTalk(g)) { p.refused = true; tell("sniffs " + Brain.base(g.getImageSet())); final Mascot m = g; Brain.sayCategory(m, "rum.no", true); }
            }
            if (p.comes != null || !p.lies && !(p.held && p.kind.equals(RUM)) || p.held && now < p.claimed) continue;
            if (!p.held && now - p.since > STALE_MS) { p.ends = now + 900; p.lies = true; continue; }
            if (!p.held && now - p.since < NOTICE_MS) continue;
            Mascot best = null; double d = 1e9; boolean any = false;
            for (Mascot m : Brain.mascots()) {
                if (turtle(m) != p.kind.equals(RUM)) continue; any = true;
                if (!free(m) || taken(l, m) || p.kind.equals(RAM) && full(m)) continue;
                double e = m == p.wanted ? 0 : Math.abs(m.getAnchor().x - p.x) + (Brain.onFloor(m) ? 0 : 800); if (e < d) { d = e; best = m; }
            }
            if (best == null) { if (!any && !p.noticed && p.kind.equals(RUM)) { p.noticed = true; girl(null, "rum.no", 400); } continue; }
            final Mascot m = best; p.comes = m; p.claimed = now + (Brain.onFloor(m) ? 0 : 9000);
            if (Brain.onFloor(m) ? !Brain.actNow(m, does) : !Brain.go(m, does)) { p.comes = null; continue; }
            tell("comes " + Brain.base(m.getImageSet()));
            if (!p.noticed) { p.noticed = true; if (p.kind.equals(RUM)) girl(m, "rum.see", 900); else Brain.later(200, () -> Brain.sayCategory(m, "ram.see", true)); }
        }
        List<Mascot> d = new ArrayList<Mascot>(), over = new ArrayList<Mascot>();
        synchronized (all) { for (Map.Entry<Mascot, Long> e : tipsy.entrySet()) (now < e.getValue() ? d : over).add(e.getKey()); }
        for (Mascot m : d) if (!busy(m) && !Brain.left(m) && !m.isDragging() && Brain.onFloor(m) && Brain.interruptible(m) && Roles.of(m) == null && !Songs.sings(m)) Brain.actNow(m, "Drunk");      // picked up meanwhile, or fallen down
        for (final Mascot m : over) {
            synchronized (all) { tipsy.remove(m); }
            if (Brain.left(m)) continue;
            tell("sober"); if (Brain.behaviorName(m).equals("Rum")) continue;                      // it is at the next one already
            Brain.later(900, () -> { Brain.sayCategory(m, "rum.sober", true); girl(m, "rum.sober", 2600); });
        }
    }
    /** Neuro or Evil says something about it, turned to that one. */
    private static void girl(final Mascot to, final String cat, long after) {
        if (Brain.quiet()) return;
        final List<Mascot> g = new ArrayList<Mascot>(); for (Mascot m : Brain.mascots()) if (!turtle(m) && Roles.girl(m) && !Songs.sings(m)) g.add(m);
        if (g.isEmpty()) return;
        final Mascot m = g.get(Brain.rnd.nextInt(g.size()));
        Brain.later(after, () -> Brain.inTurn(m, 12, () -> {
            if (to != null && Brain.interruptible(m) && Brain.onFloor(m) && !busy(m) && Brain.actNow(m, "StandUp")) m.setLookRight(to.getAnchor().x > m.getAnchor().x);
            Brain.sayCategory(m, cat, true);
        }));
    }
    private static void fallsOut(Thing p, long now) {
        Mascot m = p.owner; p.owner = null; p.lies = false; p.vx = 0; p.vy = -4 * Songs.scaling(); p.since = now;
        if (p.kind.equals(RUM) && p.sipped) { p.state = 2; drunk(m); }
        tell("fell " + p.kind + p.state);
    }

    // ------------------------------------------------------------ for the actions (with the lock of the engine)

    private static Thing of(Mascot m, boolean has) { synchronized (all) { for (Thing p : all) if ((has ? p.owner : p.comes) == m) return p; } return null; }
    /** Where to stand for it; null: it is not there any more. */
    public static Point place(Mascot m) {
        Thing p = of(m, false); if (p == null) return null;
        int y = m.getAnchor().y, x = m.getAnchor().x; if (!turtle(m)) return p.held ? null : new Point((int) p.x, y);
        double off = 46.5 * Songs.scaling(); Rectangle a = Cookie.area(m); boolean left = x < p.x;
        if (left && p.x - off < a.x + 8) left = false; else if (!left && p.x + off > a.x + a.width - 8) left = true;
        return new Point((int) Math.round(left ? p.x - off : p.x + off), y);
    }
    /** It hangs at the mouse: wait there. */
    public static boolean waits(Mascot m) { Thing p = of(m, false); return p != null && p.held; }
    /** Low enough for a moment? Then it takes it out of the hand. */
    public static boolean reaches(Mascot m) {
        Thing p = of(m, false); long now = System.currentTimeMillis(); if (p == null || !p.held) return false;
        m.setLookRight(p.x > m.getAnchor().x);
        if (m.getAnchor().y - p.y > 34 * Songs.scaling()) { p.near = 0; return false; }
        if (p.near == 0) p.near = now;
        return now - p.near > 450;
    }
    /** -1: it is gone; 0: from the floor; 1: it is put into her hands; 2: it has been bitten already. */
    public static int take(final Mascot m) {
        final Thing p = of(m, false); if (p == null) return -1;
        int way = p.kind.equals(RAM) ? p.state > 0 ? 2 : p.near == 1 ? 1 : 0 : 0;
        if (turtle(m)) m.setLookRight(p.x > m.getAnchor().x);
        p.comes = p.wanted = null; p.held = false; p.lies = false; p.near = 0; p.vx = p.vy = 0; p.sipped = false; p.angle = 0; p.owner = m;
        tell("takes " + p.kind);
        if (p.kind.equals(RUM)) {
            if (p.state == 0) {
                p.state = 1; double big = Songs.scaling(); Thing c = new Thing(CORK); c.x = p.x; c.y = m.getAnchor().y - 40 * big; c.vy = -15 * big; c.vx = (m.isLookRight() ? -3.4 : 3.4) * big;
                synchronized (all) { all.add(c); }
                Brain.later(0, () -> AudioOut.playWavBytes(c, pop()));
            }
            Brain.later(350, () -> Brain.sayCategory(m, "rum.drink", true));
        }
        return way;
    }
    /** The picture no. i of eating or drinking is seen. False: somebody has taken it away. */
    public static boolean step(Mascot m, int i) {
        Thing p = of(m, true); if (p == null) return false;
        if (p.kind.equals(RUM)) { if (i == 24) p.sipped = true; }
        else if (i == 4) p.state = 1;
        return true;
    }
    public static void done(final Mascot m) {
        Thing p = of(m, true); if (p == null) return;
        long now = System.currentTimeMillis();
        if (p.kind.equals(RUM)) { double big = Songs.scaling(); p.x = m.getAnchor().x + (m.isLookRight() ? 46.5 : -46.5) * big; p.y = m.getAnchor().y + 0.8 * big; p.owner = null; p.state = 2; p.lies = true; p.since = now; tell("empty"); drunk(m); return; }
        gone(p); add(m); Brain.Life l = Brain.life(m); l.mood = Math.min(100, l.mood + 5); l.affinity = Math.min(100, l.affinity + 0.6);
        tell("eaten ram " + Brain.base(m.getImageSet())); final boolean f = full(m); Brain.later(300, () -> Brain.sayCategory(m, f ? "ram.full" : "ram.yum", true));
    }
    private static void add(Mascot m) { synchronized (all) { java.util.ArrayDeque<Long> d = had.get(m); if (d == null) had.put(m, d = new java.util.ArrayDeque<Long>()); d.addLast(System.currentTimeMillis()); } }
    private static void drunk(final Mascot m) {
        if (m == null || Brain.left(m)) return;
        long now = System.currentTimeMillis(); add(m); int n;
        synchronized (all) { Long t = tipsy.get(m); tipsy.put(m, Math.min(now + MOST_MS, Math.max(now, t == null ? 0 : t) + DRUNK_MS)); n = count(m, FULL_MS); run(); }
        tell("drunk " + n); Brain.later(0, () -> { if (Brain.onFloor(m) && !m.isDragging()) Brain.actNow(m, "Drunk"); });
        girl(m, n > 1 ? "rum.scold" : "rum.drunk", 3800);
    }
    public static boolean tipsy(Mascot m) { synchronized (all) { Long t = tipsy.get(m); return t != null && System.currentTimeMillis() < t; } }
    public static void hic(final Mascot m) { tell("hic"); Brain.later(0, () -> { if (!Brain.midTalk(m)) Brain.sayCategory(m, "rum.hic", true); }); }

    private static byte[] cork;
    /** The cork: a short, hollow plop. */
    static byte[] pop() {
        if (cork != null) return cork;
        int sr = 22050, n = (int) (sr * 0.16); byte[] pcm = new byte[n * 2]; double ph = 0; java.util.Random r = new java.util.Random(5);
        for (int i = 0; i < n; i++) { double t = i / (double) sr, f = 240 + 620 * Math.min(1, t / 0.045); ph += 2 * Math.PI * f / sr; double s = Math.sin(ph) * Math.min(1, t / 0.002) * Math.exp(-t * 34) * 0.75 + (r.nextDouble() - 0.5) * Math.exp(-t * 420) * 0.6; int v = (int) (Math.max(-1, Math.min(1, s * 0.6)) * 32000); pcm[2 * i] = (byte) v; pcm[2 * i + 1] = (byte) (v >> 8); }
        return cork = AudioOut.wav(pcm, sr);
    }

    // ------------------------------------------------------------ how it looks

    private static final Map<String, BufferedImage> pics = new HashMap<String, BufferedImage>();
    private static final Map<String, BufferedImage> small = new LinkedHashMap<String, BufferedImage>(32, 0.75f, true) { private static final long serialVersionUID = 1L; @Override protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> e) { return size() > 40; } };
    /** ui/name.png, so many pixels high. */
    static BufferedImage picture(String name, int h) {
        synchronized (small) {
            String key = name + h; BufferedImage o = small.get(key); if (o != null) return o;
            BufferedImage s = pics.get(name);
            if (s == null) { try { s = javax.imageio.ImageIO.read(new File("./ui/" + name + ".png")); } catch (Throwable t) { log.log(Level.WARNING, name, t); s = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB); } pics.put(name, s); }
            int w = Math.max(1, (int) Math.round(s.getWidth() * h / (double) s.getHeight()));
            while (s.getHeight() > 2 * h) s = scaled(s, s.getWidth() / 2, s.getHeight() / 2, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            small.put(key, o = scaled(s, w, h, RenderingHints.VALUE_INTERPOLATION_BICUBIC));
            return o;
        }
    }
    private static BufferedImage scaled(BufferedImage s, int w, int h, Object how) { BufferedImage o = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_ARGB_PRE); Graphics2D g = o.createGraphics(); g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, how); g.drawImage(s, 0, 0, o.getWidth(), o.getHeight(), null); g.dispose(); return o; }
    static boolean seen(Thing p) { return p.owner == null; }
    /** With its middle at (x, y), k times as large as on the screen. */
    static void draw(Graphics2D g0, String name, double high, double angle, double alpha, double x, double y) {
        Graphics2D g = (Graphics2D) g0.create(); BufferedImage i = picture(name, Math.max(2, (int) Math.round(high))); g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        if (alpha < 1) g.setComposite(AlphaComposite.SrcOver.derive((float) Math.max(0, alpha)));
        g.translate(x, y); if (Math.abs(angle) > 0.4) g.rotate(Math.toRadians(angle)); g.drawImage(i, -(int) Math.round(i.getWidth() / 2.0), -(int) Math.round(i.getHeight() / 2.0), null); g.dispose();
    }
    /** What a camera would see (GIF, films). */
    static Object[] shot(Thing p) { double h = high(p) * Songs.scaling(); return new Object[]{file(p), h, p.angle, p.alpha, p.x, p.y - h / 2}; }
    static final class Face extends JComponent {
        private static final long serialVersionUID = 1L;
        final Thing p; Face(Thing p) { this.p = p; }
        @Override protected void paintComponent(Graphics g) { draw((Graphics2D) g, file(p), high(p) * Songs.scaling(), p.angle, p.alpha, getWidth() / 2.0, getHeight() / 2.0); }
    }
    private static void show(final Thing p) {
        SwingUtilities.invokeLater(() -> {
            synchronized (all) { if (!all.contains(p)) return; }
            double h = high(p) * Songs.scaling(); int s = (int) Math.ceil((p.kind.equals(RAM) ? 49 : p.kind.equals(CORK) ? 17 : 58) * Songs.scaling()) + 2;
            if (p.w == null) {
                Face face = new Face(p);
                face.setPreferredSize(new Dimension(s, s));
                boolean interactive = !p.kind.equals(CORK);
                if (interactive) {
                    face.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
                    face.addMouseListener(new java.awt.event.MouseAdapter() {
                        @Override public void mousePressed(java.awt.event.MouseEvent e) {
                            if (SwingUtilities.isLeftMouseButton(e)) grab(p);
                        }
                    });
                }
                p.w = new EffectWindow("NeuroProp", face, interactive);
            }
            int x = (int) Math.round(p.x - s / 2.0), y = (int) Math.round(p.y - h / 2 - s / 2.0);
            p.w.setBounds(new Rectangle(x, y, s, s));
            int look = java.util.Objects.hash(p.state, (int) Math.round(p.angle), (int) (p.alpha * 40));
            if (look != p.drawn) { p.drawn = look; p.w.redraw(); }
            if (p.w.isVisible() != seen(p) && !Bubble.mockUnseen) p.w.setVisible(seen(p));
        });
    }
    private static void hide(final Thing p) { SwingUtilities.invokeLater(() -> { if (p.w != null) { p.w.setVisible(false); p.w.dispose(); } }); }
    /** Test hook: the button goes down on it. */
    static void press(Thing p) { grab(p); }

    // ------------------------------------------------------------ by word

    private static final String R = "(?:香蕉)?(?:蘭姆|朗姆|兰姆)酒|banana rum|\\brum\\b|(?:バナナ)?ラム酒|바나나 ?럼주?|럼주", M = "記憶體條?|內存條|\\bram(?: sticks?)?\\b|memory (?:stick|module)s?|メモリ|램";
    private static final Pattern WANT = Pattern.compile("給|拿|來|喝|吃|餵|請|變|倒|想要|\\b(?:give|get|bring|have|drink|eat|feed|here'?s|want|drop|spawn)\\b|あげ|どうぞ|飲|食べ|出し|줄게|마셔|먹|줘", Pattern.CASE_INSENSITIVE),
        NOT = Pattern.compile("不|沒|別|為什麼|怎麼|多少|嗎|什麼|佔|占|用了|吃緊|吃掉多少|吃.{0,3}(?:多|兇|光)|\\?|？|\\b(?:don'?t|no|not|never|why|how|what|which|usage|much|many|using|uses?|gb|my)\\b|ない|なぜ|どう(?!ぞ)|왜|안 ", Pattern.CASE_INSENSITIVE), ONLY_RUM = Pattern.compile("^\\s*(?:" + R + ")[吧啊呀啦嘛喔！!。~～.\\s]*$", Pattern.CASE_INSENSITIVE), HAS_RUM = Pattern.compile(R, Pattern.CASE_INSENSITIVE), HAS_RAM = Pattern.compile(M, Pattern.CASE_INSENSITIVE);
    /** "rum", "ram" or null. "How much RAM do I have" is not meant. */
    static String wish(String text) {
        if (text == null || text.length() > 40) return null;
        String s = S2T.convert(When.half(text)); boolean rum = HAS_RUM.matcher(s).find(), ram = HAS_RAM.matcher(s).find();
        if (rum && ONLY_RUM.matcher(s).find()) return RUM;
        if (rum == ram || !WANT.matcher(s).find() || NOT.matcher(s).find()) return null;
        return rum ? RUM : RAM;
    }
    static void command(Intent in, Mascot m, List<Mascot> to) {
        String w = wish(in.text); if (w == null) return;
        if (w.equals(RUM)) { Mascot t = Brain.first("Tuteling"); give(RUM, t == null ? m : t); return; }
        int n = 0; for (final Mascot x : to) if (!turtle(x)) { if (full(x)) { Brain.sayCategory(x, "ram.full", true); continue; } Brain.later(250L * n++, () -> give(RAM, x)); }
    }
}
