package com.group_finity.mascot.neuro;

import com.group_finity.mascot.Mascot;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

/**
 * The user's birthday: a cake with the candles of the new age, they wave to the song, the user makes a wish and clicks the candles, fireworks.
 * The day: setting Birthday (「05-12」, 「2001-05-12」: then the candles show the age), else what the user has told them (Memory). Also from the menu, on any day.
 */
final class Party {
    private Party() {}
    private static final Logger log = Logger.getLogger(Party.class.getName());
    /** For the tests. */
    static volatile long WISH_MS = 45000, STAY_MS = 22000;
    static volatile java.util.function.Consumer<String> told = null;
    private static void tell(String s) { log.fine(s); java.util.function.Consumer<String> c = told; if (c != null) c.accept(s); }

    // ------------------------------------------------------------ the day

    private static final Pattern DAY = Pattern.compile("(?:(\\d{4})\\s*[-/.年]\\s*)?(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?");
    /** {year or 0, month, day} or null. */
    static int[] parse(String s) {
        Matcher m = DAY.matcher(When.half(s == null ? "" : s).trim()); if (!m.matches()) return null;
        int y = m.group(1) == null ? 0 : Integer.parseInt(m.group(1)), mo = Integer.parseInt(m.group(2)), d = Integer.parseInt(m.group(3));
        if (mo < 1 || mo > 12 || d < 1 || d > new int[]{31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31}[mo - 1] || y != 0 && y < 1900) return null;
        return new int[]{y, mo, d};
    }
    /** As it is kept: 「2001-05-12」, 「05-12」 or nothing. */
    static String tidy(String s) { int[] d = parse(s); return d == null ? "" : (d[0] == 0 ? "" : d[0] + "-") + String.format("%02d-%02d", d[1], d[2]); }
    static int[] set() { return parse(NeuroCfg.get("Birthday")); }
    /** How old the user is this year; 0: not known. */
    static int age() { int[] d = set(); int a = d == null || d[0] == 0 ? 0 : Days.now().get(Calendar.YEAR) - d[0]; return a > 0 && a < 130 ? a : 0; }

    // ------------------------------------------------------------ what happens

    private static final int W = 270, H = 200, FLOOR = H - 4, MID = W / 2, SIDE = 82;     // of the window, in pixels of the characters' pictures
    private static final double CAKE = 96, CAKE_H = CAKE * 279 / 354;
    private static volatile Thread show; private static volatile boolean halt, ending;
    static boolean busy() { Thread t = show; return t != null && t.isAlive(); }
    static void stop() { halt = true; }
    private static boolean away() { return Brain.quiet() || Focus.on() || Desktop.locked() || Desktop.foregroundFullscreen() && NeuroCfg.on("FullscreenSilent"); }

    static final class Candle { final String file; final double x, high; volatile long lit, out; Candle(String file, double x, double high) { this.file = file; this.x = x; this.high = high; } boolean on() { return lit > 0 && out == 0; } }
    private static volatile List<Candle> candles = new ArrayList<Candle>();
    private static volatile long up, gone, tune; private static volatile boolean ready;                       // since when the cake is there / goes away / the song sounds; the candles can be clicked
    private static volatile int px, py;

    static synchronized boolean begin(final Mascot near) {
        if (busy() || NewYear.close()) return false;
        halt = ending = ready = false; up = gone = tune = 0;
        show = new Thread(() -> { try { run(near); } catch (InterruptedException e) { } catch (Throwable t) { log.log(Level.WARNING, "birthday", t); } finally { ending = true; close(); up = 0; } }, "NeuroParty"); show.setDaemon(true); show.start();
        return true;
    }
    private static List<Mascot> girls() { List<Mascot> l = new ArrayList<Mascot>(); for (String w : new String[]{"Neuron", "Eviling"}) { Mascot m = Brain.first(w); if (m != null && !Brain.left(m)) l.add(m); } return l; }
    private static void says(Mascot m, String cat) throws InterruptedException { if (m == null || halt) return; Brain.sayCategory(m, cat, true); long end = System.currentTimeMillis() + 11000; Thread.sleep(500); while (!halt && Brain.midTalk(m) && System.currentTimeMillis() < end) Thread.sleep(80); }

    private static void run(Mascot near) throws InterruptedException {
        List<Mascot> g = girls(); java.util.Collections.shuffle(g, Brain.rnd); final Mascot a = g.isEmpty() ? null : g.get(0), b = g.size() > 1 ? g.get(1) : a, t = Brain.first("Tuteling");
        List<Mascot> l = new ArrayList<Mascot>(g); if (t != null) l.add(t); if (l.isEmpty()) return;
        if (Songs.on()) Songs.stop();
        double s = Songs.scaling(); final int mid = Roles.middle(l, (int) (190 * s)); Rectangle r = Cookie.area(l.get(0)); px = mid; py = r.y + r.height;
        String age = age() == 0 ? "xxx" : "" + age(); List<Candle> c = new ArrayList<Candle>(); double wide = age.startsWith("x") ? 17 : age.length() > 2 ? 21 : 23;
        for (int i = 0; i < age.length(); i++) c.add(new Candle("candle_" + age.charAt(i), (i - (age.length() - 1) / 2.0) * wide, age.startsWith("x") ? 27 : 36));
        candles = c; up = System.currentTimeMillis(); open(); tell("cake " + age);
        long tried = 0; stand(mid); if (a != null) says(a, "bday.cake"); for (int k = 0; k < 40 && Roles.on() && !stood && !halt; k++) Thread.sleep(200);
        for (Candle x : c) { x.lit = System.currentTimeMillis(); Thread.sleep(260); }
        tell("lit"); if (b != null) says(b, "bday.sing");
        if (!halt && !away()) { song(); tune = System.currentTimeMillis(); tell("song"); play(); long end = tune + LONG_MS; while (!halt && !away() && System.currentTimeMillis() < end) Thread.sleep(60); if (halt || away()) AudioOut.stop(Party.class); }
        tune = 0; ready = true; tell("wish"); if (a != null) says(a, "bday.wish");
        long end = System.currentTimeMillis() + WISH_MS; while (!halt && lit() > 0 && System.currentTimeMillis() < end) Thread.sleep(50);
        for (Candle x : c) if (x.on()) { x.out = System.currentTimeMillis(); Thread.sleep(180); }           // nobody has: they do it
        ready = false; tell("out"); if (halt) return;
        Thread.sleep(500); if (!away()) Fireworks.start(r, 9000, false);
        says(b, "bday.blown"); if (a != b) says(a, "bday.blown");
        ending = true; Thread.sleep(900); if (!halt && !away()) for (Mascot m : girls()) Brain.dance(m);
        end = System.currentTimeMillis() + STAY_MS; while (!halt && System.currentTimeMillis() < end) Thread.sleep(100);
        gone = System.currentTimeMillis(); Thread.sleep(700); tell("done");
    }
    private static int lit() { int n = 0; for (Candle c : candles) if (c.on()) n++; return n; }

    private static volatile boolean stood;
    /** One on each side of the cake, the turtle next to them; they wave their light sticks. */
    private static void stand(final int mid) {
        stood = false; final Mascot n = Brain.first("Neuron"), e = Brain.first("Eviling"), t = Brain.first("Tuteling"); final double s = Songs.scaling(); final int d = (int) (SIDE * s); final Map<Mascot, NewYear.Fan> cast = new LinkedHashMap<Mascot, NewYear.Fan>();
        if (!Roles.possible()) return;
        boolean left = n == null || e == null || n.getAnchor().x <= e.getAnchor().x;
        for (Mascot m : new Mascot[]{n, e}) if (m != null && !Brain.left(m) && !m.isDragging()) { boolean l = (m == n) == left; cast.put(m, new NewYear.Fan(l ? mid - d : mid + d, l, false)); }
        if (t != null && !Brain.left(t) && !t.isDragging()) { boolean l = t.getAnchor().x < mid; cast.put(t, new NewYear.Fan(mid + (l ? -1 : 1) * (int) ((SIDE + 58) * s), l, true)); }
        if (cast.isEmpty()) return;
        Roles.start("Eve", () -> {
            Roles.gather(cast, 20000); stood = true; tell("together");
            while (busy() && !ending && tune == 0 && !ready) Roles.pause(80);
            for (NewYear.Fan f : cast.values()) { f.up = System.currentTimeMillis(); Roles.pause(70); }
            while (busy() && !ending) Roles.pause(120);
            for (NewYear.Fan f : cast.values()) f.down = System.currentTimeMillis();
            Roles.pause(NewYear.IN * NewYear.STEP + 60);
        });
    }

    // ------------------------------------------------------------ the song: the old tune (public domain) on a music box

    private static final double BEAT = 0.54; private static byte[] made;
    /** {note in half tones from a', beats}: with the up-beat. */
    static final double[][] TUNE = {{-9, .75}, {-9, .25}, {-7, 1}, {-9, 1}, {-4, 1}, {-5, 2}, {-9, .75}, {-9, .25}, {-7, 1}, {-9, 1}, {-2, 1}, {-4, 2}, {-9, .75}, {-9, .25}, {3, 1}, {0, 1}, {-4, 1}, {-5, 1}, {-7, 2}, {1, .75}, {1, .25}, {0, 1}, {-4, 1}, {-2, 1}, {-4, 3}};
    private static final int[][] CHORDS = {{1, -4}, {4, -9}, {7, -9}, {10, -4}, {13, -4}, {16, -11}, {19, -4}, {21, -9}, {22, -4}};              // {beat, bass note}
    static final long LONG_MS = (long) (25 * BEAT * 1000) + 700;
    /** They sing it themselves (tools_src/sing_birthday.py: their voices over the music box); without that recording the music box plays alone. */
    private static void play() {
        for (String end : new String[]{"wav", "m4a"}) { File f = new File("./voice/birthday." + end); if (f.isFile() && AudioOut.playFile(Party.class, f)) return; }
        AudioOut.playWavBytes(Party.class, song());
    }
    static synchronized byte[] song() {
        if (made != null) return made;
        int sr = 22050, n = (int) (sr * LONG_MS / 1000); double[] v = new double[n]; double at = 0;
        for (double[] k : TUNE) { bell(v, sr, at * BEAT, 880 * Math.pow(2, k[0] / 12), 0.30, 2.6 / Math.sqrt(k[1])); at += k[1]; }
        for (int[] k : CHORDS) { double f0 = 220 * Math.pow(2, k[1] / 12.0); bell(v, sr, k[0] * BEAT, f0, 0.20, 2.2); for (int q = 1; q < 3; q++) { bell(v, sr, (k[0] + q) * BEAT, 2 * f0 * Math.pow(2, 4 / 12.0), 0.085, 3.4); bell(v, sr, (k[0] + q) * BEAT, 2 * f0 * Math.pow(2, 7 / 12.0), 0.085, 3.4); } }
        byte[] pcm = new byte[n * 2]; for (int i = 0; i < n; i++) { int x = (int) (Math.tanh(v[i]) * Math.min(1, (n - i) / (sr * 0.3)) * 30000); pcm[2 * i] = (byte) x; pcm[2 * i + 1] = (byte) (x >> 8); }
        return made = AudioOut.wav(pcm, sr);
    }
    private static void bell(double[] v, int sr, double at, double f, double loud, double fade) {
        int a = (int) (at * sr); for (int i = a; i < v.length && i < a + sr * 3; i++) { double t = (i - a) / (double) sr, e = Math.min(1, t / 0.003) * Math.exp(-t * fade); v[i] += loud * e * (Math.sin(2 * Math.PI * f * t) + 0.3 * Math.exp(-t * 5) * Math.sin(2 * Math.PI * f * 2.005 * t) + 0.12 * Math.exp(-t * 14) * Math.sin(2 * Math.PI * f * 4.02 * t)); }
    }

    // ------------------------------------------------------------ how it looks

    private static EffectWindow w;
    /** For films: {picture, x, y}; null when there is no cake. */
    static Object[] shot() { if (up == 0) return null; double s = Songs.scaling(); int a = (int) Math.ceil(W * s), b = (int) Math.ceil(H * s); BufferedImage i = new BufferedImage(a, b, BufferedImage.TYPE_INT_ARGB_PRE); Graphics2D g = i.createGraphics(); g.scale(s, s); draw(g, System.currentTimeMillis()); g.dispose(); return new Object[]{i, px - a / 2, py - (int) (FLOOR * s)}; }
    /** Test hook: where the flame of a candle is on the screen. */
    static Point flame(int i) { double s = Songs.scaling(); Candle c = candles.get(i); return new Point((int) (px + c.x * s), (int) (py - (CAKE_H * STAND + c.high + 5) * s)); }
    private static final double STAND = 0.66;                                                                    // so high in the cake end the sticks
    static void press(Point at) {
        if (!ready) return; double s = Songs.scaling(), best = 26 * s; Candle hit = null; boolean cake = Math.abs(at.x - px) < CAKE * s / 2 && at.y > py - (CAKE_H + 6) * s;
        for (int i = 0; i < candles.size(); i++) { Candle c = candles.get(i); if (!c.on()) continue; Point f = flame(i); double d = cake ? Math.abs(at.x - f.x) * 0.1 : Math.hypot(at.x - f.x, (at.y - f.y) * 0.6); if (d < best) { best = d; hit = c; } }
        if (hit == null) return; hit.out = System.currentTimeMillis(); AudioOut.playWavBytes("blow", puff()); tell("blow " + lit());
    }
    private static byte[] breath;
    static byte[] puff() { if (breath == null) { int sr = 22050, n = (int) (sr * 0.24); byte[] p = new byte[n * 2]; java.util.Random r = new java.util.Random(3); double y = 0; for (int i = 0; i < n; i++) { double t = i / (double) sr; y += 0.22 * (r.nextDouble() * 2 - 1 - y); int x = (int) (y * Math.sin(Math.PI * Math.min(1, t / 0.24)) * 21000); p[2 * i] = (byte) x; p[2 * i + 1] = (byte) (x >> 8); } breath = AudioOut.wav(p, sr); } return breath; }

    static void draw(Graphics2D g, long now) {
        if (up == 0) return; g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        double t = (now - up) / 1000.0, grow = t < 0.22 ? 0.3 + 0.8 * t / 0.22 : t < 0.36 ? 1.1 - 0.1 * (t - 0.22) / 0.14 : 1, alpha = Math.min(1, t / 0.12) * (gone == 0 ? 1 : Math.max(0, 1 - (now - gone) / 600.0));
        if (alpha <= 0) return; Graphics2D q = (Graphics2D) g.create(); q.setComposite(AlphaComposite.SrcOver.derive((float) alpha)); q.translate(MID, FLOOR); q.scale(grow, grow);
        put(q, "cake", 0, 0, CAKE_H);
        for (int i = 0; i < candles.size(); i++) {
            Candle c = candles.get(i); double foot = -CAKE_H * STAND, top = foot - c.high; put(q, c.file, c.x, foot, c.high);
            if (c.on()) { double a = now / 1000.0 + i * 1.7, in = Math.min(1, (now - c.lit) / 220.0), k = in * (1 + 0.07 * Math.sin(a * 9.3) + 0.04 * Math.sin(a * 17.1)); Graphics2D f = (Graphics2D) q.create(); f.translate(c.x, top + 4); f.shear(0.09 * Math.sin(a * 5.1), 0); f.scale(in, k); put(f, "flame", 0, 0, 14); f.dispose(); }
            else if (c.out > 0 && now - c.out < 1300) for (int k = 0; k < 4; k++) { double z = (now - c.out - k * 130) / 900.0; if (z < 0 || z > 1) continue; double R = 1.6 + 3.4 * z; q.setColor(new Color(238, 238, 244, (int) (150 * (1 - z) * alpha))); q.fill(new Ellipse2D.Double(c.x + 3.5 * Math.sin(z * 5 + k) - R, top - 3 - 24 * z - R, 2 * R, 2 * R)); }
        }
        if (tune > 0) notes(q, (now - tune) / 1000.0);
        q.dispose();
    }
    private static void put(Graphics2D g, String name, double x, double foot, double high) { double s = g.getTransform().getScaleY(); BufferedImage i = Props.picture(name, Math.max(4, (int) Math.round(high * Songs.scaling() * 1.0))); double w = high * i.getWidth() / i.getHeight(); java.awt.geom.AffineTransform a = new java.awt.geom.AffineTransform(); a.translate(x - w / 2, foot - high); a.scale(w / i.getWidth(), high / i.getHeight()); g.drawImage(i, a, null); }
    /** A note rises over the head of one of them with every beat. */
    private static void notes(Graphics2D g, double t) {
        int last = (int) (t / BEAT); for (int k = Math.max(0, last - 3); k <= last && k < 24; k++) {
            double z = (t - k * BEAT) / (BEAT * 3.2); if (z < 0 || z > 1) continue; boolean l = k % 2 == 0; double x = (l ? -SIDE - 4 : SIDE - 4) + 7 * Math.sin(z * 4 + k) + (k % 3 - 1) * 9, y = -118 - 52 * z; float a = (float) (Math.min(1, z * 6) * Math.min(1, (1 - z) * 3));
            Graphics2D q = (Graphics2D) g.create(); q.setComposite(AlphaComposite.SrcOver.derive(a)); q.translate(x, y); q.rotate(0.16 * Math.sin(z * 6 + k)); Path2D p = new Path2D.Double(); p.append(new Ellipse2D.Double(-4.6, -3, 7.4, 5.8), false);
            q.setStroke(new BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)); q.setColor(Color.WHITE); stem(q, p); q.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)); q.setColor(l ? new Color(240, 96, 156) : new Color(206, 40, 66)); stem(q, p); q.fill(p); q.dispose();
        }
    }
    private static void stem(Graphics2D q, Path2D head) { q.draw(head); Path2D s = new Path2D.Double(); s.moveTo(2.4, 0); s.lineTo(2.4, -13); s.quadTo(4, -9.5, 7.6, -8.4); q.draw(s); }

    private static void open() {
        SwingUtilities.invokeLater(() -> {
            try {
                double s = Songs.scaling();
                Dimension d = new Dimension((int) Math.ceil(W * s), (int) Math.ceil(H * s));
                JComponent face = new JComponent() { private static final long serialVersionUID = 1L; @Override protected void paintComponent(Graphics g0) { Graphics2D g = (Graphics2D) g0.create(); g.scale(getWidth() / (double) W, getHeight() / (double) H); draw(g, System.currentTimeMillis()); g.dispose(); } };
                face.setPreferredSize(d); face.addMouseListener(new java.awt.event.MouseAdapter() { @Override public void mousePressed(java.awt.event.MouseEvent e) { press(e.getLocationOnScreen()); } });
                EffectWindow v = new EffectWindow("NeuroCake", face, true);
                v.setBounds(new Rectangle(px - d.width / 2, py - (int) (FLOOR * s), d.width, d.height));
                w = v;
                if (!Bubble.mockUnseen) v.setVisible(true);
                javax.swing.Timer timer = new javax.swing.Timer(40, e -> {
                    if (w != v) { ((javax.swing.Timer) e.getSource()).stop(); return; }
                    face.setCursor(ready ? java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR) : null);
                    if (v.isVisible()) v.redraw();
                });
                timer.start();
            } catch (Throwable t) { log.log(Level.WARNING, "cake", t); }
        });
    }
    private static void close() { SwingUtilities.invokeLater(() -> { EffectWindow v = w; w = null; if (v != null) { v.setVisible(false); v.dispose(); } }); }

    // ------------------------------------------------------------ by word

    private static final Pattern WISH = Pattern.compile("(?:給|拿|來|端|要|吃|看)?.{0,4}生日蛋糕|(?:幫我|一起|來)(?:慶生|過生日)|\\bbirthday (?:cake|party)\\b|誕生日(?:ケーキ|パーティー)|생일 ?(?:케이크|파티)", Pattern.CASE_INSENSITIVE), NOT = Pattern.compile("不|沒|別|昨|什麼|哪|誰|怎麼|嗎|\\?|？|\\b(?:don'?t|not|no|yesterday|last|how|what|who|when)\\b|ない|안 ", Pattern.CASE_INSENSITIVE);
    static boolean wish(String text) { if (text == null || text.length() > 30) return false; String s = S2T.convert(When.half(text)); return WISH.matcher(s).find() && !NOT.matcher(s).find(); }
}
