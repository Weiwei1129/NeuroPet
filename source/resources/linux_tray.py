"""Native Linux StatusNotifierItem / D-Bus menu, invoked by the Java app.

Only fixed UI actions are emitted on stdout. No shell, network, or downloads.
The session service dies when Java closes its stdin pipe.
"""
import os
import sys
import dbus
import dbus.service
from dbus.mainloop.glib import DBusGMainLoop
import gi
gi.require_version("GdkPixbuf", "2.0")
from gi.repository import GLib, GdkPixbuf

SNI = "org.kde.StatusNotifierItem"
MENU = "com.canonical.dbusmenu"
PROPS = "org.freedesktop.DBus.Properties"


def emit(action):
    print(action, flush=True)


def pixmaps(path):
    result = []
    try:
        for size in (22, 32, 48):
            pix = GdkPixbuf.Pixbuf.new_from_file_at_scale(path, size, size, True)
            if not pix.get_has_alpha():
                pix = pix.add_alpha(False, 0, 0, 0)
            w, h, stride = pix.get_width(), pix.get_height(), pix.get_rowstride()
            pixels = pix.get_pixels()
            argb = bytearray()
            for y in range(h):
                for x in range(w):
                    offset = y * stride + x * 4
                    r, g, b, a = pixels[offset:offset + 4]
                    argb.extend((a, r, g, b))
            result.append(dbus.Struct((dbus.Int32(w), dbus.Int32(h),
                                       dbus.ByteArray(bytes(argb))), signature="iiay"))
    except (GLib.Error, OSError, ValueError):
        pass
    return dbus.Array(result, signature="(iiay)")


class Properties(dbus.service.Object):
    def properties(self, interface):
        return {}

    @dbus.service.method(PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, interface):
        return dbus.Dictionary(self.properties(interface), signature="sv")

    @dbus.service.method(PROPS, in_signature="ss", out_signature="v")
    def Get(self, interface, name):
        try:
            return self.properties(interface)[name]
        except KeyError:
            raise dbus.exceptions.DBusException("Unknown property",
                name="org.freedesktop.DBus.Error.UnknownProperty")


class Item(Properties):
    def __init__(self, name, icon):
        super().__init__(name, "/StatusNotifierItem")
        self.icons = pixmaps(icon)
        self.menu_only = os.environ.get("NEUROPET_TRAY_MENU_ONLY") == "1"

    def properties(self, interface):
        if interface != SNI:
            return {}
        empty = dbus.Array([], signature="(iiay)")
        return {
            "Category": "ApplicationStatus", "Id": "neuropet", "Title": "NeuroPet",
            "Status": "Active", "WindowId": dbus.UInt32(0),
            "IconName": "" if self.icons else "applications-games",
            "IconPixmap": self.icons, "IconThemePath": "",
            "OverlayIconName": "", "OverlayIconPixmap": empty,
            "AttentionIconName": "", "AttentionIconPixmap": empty,
            "AttentionMovieName": "", "ItemIsMenu": dbus.Boolean(self.menu_only),
            "Menu": dbus.ObjectPath("/Menu"),
            "ToolTip": dbus.Struct(("", self.icons, "NeuroPet", "Desktop pets"),
                                    signature="sa(iiay)ss"),
        }

    @dbus.service.method(SNI, in_signature="ii", out_signature="")
    def Activate(self, x, y):
        emit("OPEN")

    @dbus.service.method(SNI, in_signature="ii", out_signature="")
    def SecondaryActivate(self, x, y):
        emit("OPEN")

    @dbus.service.method(SNI, in_signature="ii", out_signature="")
    def ContextMenu(self, x, y):
        # Menu-aware hosts read /Menu and show the native context menu.
        # Legacy hosts can still open the regular controls.
        if not self.menu_only:
            emit("OPEN")

    @dbus.service.method(SNI, in_signature="is", out_signature="")
    def Scroll(self, delta, orientation):
        pass


class Menu(Properties):
    def __init__(self, name, labels):
        super().__init__(name, "/Menu")
        settings, summon, pause, exit_label = labels
        self.entries = {
            0: {"children-display": "submenu"},
            1: {"label": "NeuroPet controls", "enabled": True, "visible": True},
            2: {"label": settings, "enabled": True, "visible": True},
            3: {"label": summon, "enabled": True, "visible": True},
            4: {"label": pause, "enabled": True, "visible": True},
            5: {"type": "separator", "visible": True},
            6: {"label": exit_label, "enabled": True, "visible": True},
        }
        self.actions = {1: "OPEN", 2: "SETTINGS", 3: "SUMMON", 4: "PAUSE", 6: "EXIT"}

    def properties(self, interface):
        if interface != MENU:
            return {}
        return {"Version": dbus.UInt32(4), "TextDirection": "ltr",
                "Status": "normal", "IconThemePath": dbus.Array([], signature="s")}

    def selected(self, ident, names):
        return dbus.Dictionary({k: v for k, v in self.entries.get(int(ident), {}).items()
                               if not names or k in names}, signature="sv")

    def layout(self, ident, depth, names, variant=False):
        children = []
        if int(ident) == 0 and int(depth) != 0:
            children = [self.layout(i, 0, names, True) for i in range(1, 7)]
        return dbus.Struct((dbus.Int32(ident), self.selected(ident, names),
                            dbus.Array(children, signature="v")),
                           signature="ia{sv}av", variant_level=1 if variant else 0)

    @dbus.service.method(MENU, in_signature="iias", out_signature="u(ia{sv}av)")
    def GetLayout(self, parent, depth, properties):
        return dbus.UInt32(1), self.layout(parent, depth, properties)

    @dbus.service.method(MENU, in_signature="aias", out_signature="a(ia{sv})")
    def GetGroupProperties(self, ids, properties):
        return [(dbus.Int32(i), self.selected(i, properties))
                for i in (ids or self.entries) if int(i) in self.entries]

    @dbus.service.method(MENU, in_signature="is", out_signature="v")
    def GetProperty(self, ident, name):
        return self.entries[int(ident)][name]

    @dbus.service.method(MENU, in_signature="isvu", out_signature="")
    def Event(self, ident, event, data, timestamp):
        if event == "clicked" and int(ident) in self.actions:
            emit(self.actions[int(ident)])

    @dbus.service.method(MENU, in_signature="a(isvu)", out_signature="ai")
    def EventGroup(self, events):
        for event in events:
            self.Event(*event)
        return dbus.Array([], signature="i")

    @dbus.service.method(MENU, in_signature="i", out_signature="b")
    def AboutToShow(self, ident):
        return False

    @dbus.service.method(MENU, in_signature="ai", out_signature="aiai")
    def AboutToShowGroup(self, ids):
        return dbus.Array([], signature="i"), dbus.Array([], signature="i")


def main():
    if len(sys.argv) != 6:
        raise ValueError("expected icon and four labels")
    DBusGMainLoop(set_as_default=True)
    bus = dbus.SessionBus()
    watcher_name = "org.kde.StatusNotifierWatcher"
    if not bus.name_has_owner(watcher_name):
        raise RuntimeError("No KDE-compatible StatusNotifierWatcher")
    service = "org.kde.StatusNotifierItem-%d-1" % os.getpid()
    name = dbus.service.BusName(service, bus=bus, do_not_queue=True)
    item = Item(name, sys.argv[1])
    menu = Menu(name, sys.argv[2:])
    watcher = dbus.Interface(bus.get_object(watcher_name, "/StatusNotifierWatcher"),
                             watcher_name)
    watcher.RegisterStatusNotifierItem(service, timeout=4)
    loop = GLib.MainLoop()

    def parent_closed(_source, _condition):
        loop.quit()
        return False

    GLib.io_add_watch(sys.stdin, GLib.PRIORITY_DEFAULT, GLib.IO_HUP | GLib.IO_ERR,
                     parent_closed)
    emit("READY")
    loop.run()


if __name__ == "__main__":
    main()
