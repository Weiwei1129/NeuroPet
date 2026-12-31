"""Request one interactive screenshot from the user's desktop portal."""

import sys
import uuid
from pathlib import Path
from urllib.parse import unquote, urlsplit

import dbus
from dbus.mainloop.glib import DBusGMainLoop
from gi.repository import GLib

SERVICE = "org.freedesktop.portal.Desktop"
DESKTOP = "/org/freedesktop/portal/desktop"
REQUEST = "org.freedesktop.portal.Request"
SCREENSHOT = "org.freedesktop.portal.Screenshot"


def screenshot():
    DBusGMainLoop(set_as_default=True)
    bus = dbus.SessionBus()
    loop = GLib.MainLoop()
    handle = None
    uri = None

    def response(code, result, path):
        nonlocal uri
        if path != handle:
            return
        if code == 0:
            uri = result.get("uri")
        loop.quit()

    def timeout():
        try:
            request = bus.get_object(SERVICE, handle, introspect=False)
            request.Close(dbus_interface=REQUEST, timeout=2)
        except dbus.DBusException:
            pass
        loop.quit()
        return False

    # Subscribe before sending the call, including for portals with an older
    # request-path format. The response is dispatched only after handle is set.
    bus.add_signal_receiver(response, "Response", REQUEST, SERVICE, path_keyword="path")
    desktop = bus.get_object(SERVICE, DESKTOP, introspect=False)
    portal = dbus.Interface(desktop, SCREENSHOT)
    handle = str(portal.Screenshot("", {
        "handle_token": dbus.String("neuropet_" + uuid.uuid4().hex, variant_level=1),
        "interactive": dbus.Boolean(True, variant_level=1),
    }, timeout=10))
    GLib.timeout_add_seconds(60, timeout)
    loop.run()
    return uri


def review(uri, title, explanation, accept, cancel):
    path = urlsplit(str(uri))
    if path.scheme != "file" or path.netloc:
        return False
    image = Path(unquote(path.path))
    if not image.is_file() or image.stat().st_size > 64 * 1024 * 1024:
        return False

    import gi
    gi.require_version("Gdk", "3.0")
    gi.require_version("Gtk", "3.0")
    gi.require_version("GdkPixbuf", "2.0")
    from gi.repository import Gdk, GdkPixbuf, Gtk

    if not Gtk.init_check()[0]:
        return False
    display = Gdk.Display.get_default()
    monitor = display.get_primary_monitor() or display.get_monitor(0)
    work = monitor.get_workarea()
    thumbnail = GdkPixbuf.Pixbuf.new_from_file_at_scale(str(image),
        max(1, int(work.width * 0.72)), max(1, int(work.height * 0.58)), True)
    dialog = Gtk.Dialog(title=title, modal=True)
    dialog.add_button(cancel, Gtk.ResponseType.CANCEL)
    dialog.add_button(accept, Gtk.ResponseType.OK)
    dialog.set_default_response(Gtk.ResponseType.CANCEL)
    panel = dialog.get_content_area()
    panel.set_border_width(12)
    panel.set_spacing(10)
    panel.add(Gtk.Label(label=explanation))
    panel.add(Gtk.Image.new_from_pixbuf(thumbnail))
    panel.show_all()

    def escape(_dialog, event):
        if event.keyval != Gdk.KEY_Escape:
            return False
        dialog.response(Gtk.ResponseType.CANCEL)
        return True

    def expire():
        dialog.response(Gtk.ResponseType.CANCEL)
        return True

    dialog.connect("key-press-event", escape)
    timer = GLib.timeout_add_seconds(60, expire)
    try:
        return dialog.run() == Gtk.ResponseType.OK
    finally:
        GLib.source_remove(timer)
        dialog.destroy()


if __name__ == "__main__":
    try:
        result = screenshot()
        if result and review(result, *sys.argv[1:]):
            print(result)
    except (dbus.DBusException, GLib.Error, OSError, ImportError) as error:
        print("NeuroPet screenshot portal: " + str(error), file=sys.stderr)
