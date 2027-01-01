package com.group_finity.mascot.generic;

import com.group_finity.mascot.environment.Area;
import com.group_finity.mascot.environment.Environment;
import com.group_finity.mascot.environment.MonitorGeometry;
import com.group_finity.mascot.wayland.WaylandDesktop;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Linux generic desktop environment. The virtual desktop bounding box is not
 * a usable rectangle when monitors have different sizes or offsets.
 * Original engine: Shimeji-ee Group / Group Finity.
 */
public class GenericEnvironment extends Environment {
    private final Area activeIE = new Area();
    private final Map<String, Area> workAreas = new LinkedHashMap<String, Area>();
    private final Map<String, Area> physicalAreas = new LinkedHashMap<String, Area>();
    private Map<String, Rectangle> physical = new LinkedHashMap<String, Rectangle>();
    private Map<String, Rectangle> work = new LinkedHashMap<String, Rectangle>();
    private String primary;
    private final Map<GraphicsDevice, String> displayKeys = new IdentityHashMap<>();
    private int nextDisplayKey;
    private long nextRefresh;

    /** Poll AWT screen configuration at a bounded rate; do not wait for the engine's background cache. */
    private void readDisplays() {
        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        Map<String, Rectangle> newPhysical = new LinkedHashMap<String, Rectangle>();
        Map<String, Rectangle> newWork = new LinkedHashMap<String, Rectangle>();
        GraphicsDevice defaultDevice = ge.getDefaultScreenDevice();
        GraphicsDevice[] devices = ge.getScreenDevices();
        displayKeys.keySet().retainAll(Arrays.asList(devices));
        String newPrimary = null;
        for (GraphicsDevice device : devices) {
            GraphicsConfiguration gc = device.getDefaultConfiguration();
            Rectangle r = gc.getBounds();
            if (r.width <= 0 || r.height <= 0) continue;
            Insets insets;
            try { insets = Toolkit.getDefaultToolkit().getScreenInsets(gc); }
            catch (RuntimeException e) { insets = new Insets(0, 0, 0, 0); }
            Rectangle shellArea = WaylandDesktop.workArea(r);
            if (shellArea != null) {
                insets = new Insets(shellArea.y - r.y, shellArea.x - r.x,
                        r.y + r.height - shellArea.y - shellArea.height,
                        r.x + r.width - shellArea.x - shellArea.width);
            }
            // WLToolkit can report the same make and model as the ID for different outputs.
            String key = displayKeys.computeIfAbsent(device, ignored -> Integer.toString(++nextDisplayKey));
            if (device == defaultDevice) newPrimary = key;
            newPhysical.put(key, new Rectangle(r));
            newWork.put(key, MonitorGeometry.workArea(r, insets));
        }
        if (!newPhysical.isEmpty()) {
            physical = newPhysical;
            work = newWork;
            primary = newPrimary != null ? newPrimary : newWork.keySet().iterator().next();
        }
    }

    private static void updateAreas(Map<String, Area> areas, Map<String, Rectangle> rectangles) {
        areas.keySet().retainAll(rectangles.keySet());
        for (Map.Entry<String, Rectangle> e : rectangles.entrySet()) {
            Area area = areas.get(e.getKey());
            if (area == null) { area = new Area(); areas.put(e.getKey(), area); }
            // Reset geometry deltas on every tick; otherwise a hotplug could repeatedly move a mascot.
            area.set(e.getValue());
        }
    }

    @Override
    public synchronized void tick() {
        long now = System.nanoTime();
        if (physical.isEmpty() || now >= nextRefresh) {
            readDisplays();
            nextRefresh = now + 1_000_000_000L;
        }
        updateAreas(physicalAreas, physical);
        updateAreas(workAreas, work);
        screen.set(MonitorGeometry.bounds(new ArrayList<Rectangle>(physical.values())));
        complexScreen.set(physical);
        Point p;
        if (WaylandDesktop.enabled()) p = WaylandDesktop.pointer();
        else {
            PointerInfo pointer = MouseInfo.getPointerInfo();
            p = pointer == null ? null : pointer.getLocation();
        }
        if (p != null && containsPhysical(p)) cursor.set(p);
        else cursor.set(new Point(cursor.getX(), cursor.getY()));
        activeIE.setVisible(false);
    }

    @Override public void dispose() {}
    @Override public void moveActiveIE(Point point) {}
    @Override public void restoreIE() {}
    @Override public Area getActiveIE() { return activeIE; }
    @Override public String getActiveIETitle() { return null; }
    @Override public synchronized void refreshCache() { nextRefresh = 0; }

    @Override
    public synchronized Area getWorkArea() {
        Area area = workAreas.get(primary);
        return area == null ? getScreen() : area;
    }

    @Override
    public synchronized Collection<Area> getScreens() {
        return new ArrayList<Area>(physicalAreas.values());
    }

    private List<String> keys() { return new ArrayList<String>(work.keySet()); }
    private List<Rectangle> workRectangles() { return new ArrayList<Rectangle>(work.values()); }
    private int previousIndex(List<String> keys, Area old) {
        if (old != null) for (int i = 0; i < keys.size(); i++) if (workAreas.get(keys.get(i)) == old) return i;
        return -1;
    }

    /** A per-mascot monitor, not the virtual bounding box. Keep its identity across ticks. */
    public synchronized Area workAreaAt(Point anchor, Area previous, boolean multiscreen) {
        List<String> ids = keys();
        int i = MonitorGeometry.select(workRectangles(), anchor, previousIndex(ids, previous),
                ids.indexOf(primary), multiscreen);
        return i < 0 ? getWorkArea() : workAreas.get(ids.get(i));
    }

    public synchronized Area physicalAreaFor(Area area) {
        for (String id : keys()) if (workAreas.get(id) == area) return physicalAreas.get(id);
        return getScreen();
    }

    public synchronized boolean containsPhysical(Point p) {
        for (Rectangle r : physical.values()) if (r.contains(p)) return true;
        return false;
    }

    public synchronized boolean openEdge(Area area, Point p, MonitorGeometry.Side side) {
        return MonitorGeometry.opens(workRectangles(), area.toRectangle(), p, side);
    }

    /** Restore anchors stranded in gaps or on a disconnected monitor, while preserving intentional offscreen spawning. */
    public synchronized Point recover(Point anchor, Area previous, boolean multiscreen) {
        List<String> ids = keys();
        int old = previousIndex(ids, previous);
        boolean changed = previous != null && (old < 0 || previous.getDleft() != 0
                || previous.getDright() != 0 || previous.getDtop() != 0 || previous.getDbottom() != 0);
        return MonitorGeometry.recover(workRectangles(), getScreen().toRectangle(), anchor,
                old, ids.indexOf(primary), multiscreen, changed);
    }
}
