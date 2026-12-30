"""Run with dbus-run-session -- python3 tests/linux-tray-smoke.py."""
import os
import select
import subprocess
import sys
import threading
from pathlib import Path
import dbus
import dbus.service
from dbus.mainloop.glib import DBusGMainLoop
from gi.repository import GLib

SNI = "org.kde.StatusNotifierItem"
MENU = "com.canonical.dbusmenu"
WATCHER = "org.kde.StatusNotifierWatcher"
PROPS = "org.freedesktop.DBus.Properties"
ROOT = Path(__file__).resolve().parent.parent
DBusGMainLoop(set_as_default=True)
bus = dbus.SessionBus()
loop = GLib.MainLoop()
result = []


class Watcher(dbus.service.Object):
    def __init__(self):
        super().__init__(dbus.service.BusName(WATCHER, bus=bus), "/StatusNotifierWatcher")
        self.name = None

    @dbus.service.method(WATCHER, in_signature="s", out_signature="")
    def RegisterStatusNotifierItem(self, name):
        self.name = str(name)


watcher = Watcher()


def read_line(process):
    assert select.select([process.stdout], [], [], 6)[0], "timed out waiting for tray event"
    return process.stdout.readline().strip()


def run():
    helper = subprocess.Popen([sys.executable, "-u", str(ROOT / "resources/linux_tray.py"),
                               "/nonexistent-icon.png", "Settings", "Summon", "Pause", "Exit"],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    try:
        assert read_line(helper) == "READY"
        service = watcher.name
        assert service and service.startswith("org.kde.StatusNotifierItem-")
        client = dbus.SessionBus(private=True)
        item = client.get_object(service, "/StatusNotifierItem")
        props = dbus.Interface(item, PROPS)
        menu_only = os.environ.get("NEUROPET_TRAY_MENU_ONLY") == "1"
        assert str(props.Get(SNI, "Menu")) == "/Menu"
        assert props.Get(SNI, "Title") == "NeuroPet"
        assert bool(props.Get(SNI, "ItemIsMenu")) == menu_only
        menu_obj = client.get_object(service, "/Menu")
        menu = dbus.Interface(menu_obj, MENU)
        revision, layout = menu.GetLayout(0, -1, [])
        assert revision == 1
        entries = {int(child[0]): child[1] for child in layout[2]}
        assert entries[1]["label"] == "NeuroPet controls"
        assert entries[2]["label"] == "Settings"
        assert entries[6]["label"] == "Exit"
        assert entries[5]["type"] == "separator"
        menu.Event(2, "clicked", dbus.Int32(0), dbus.UInt32(0))
        assert read_line(helper) == "SETTINGS"
        dbus.Interface(item, SNI).ContextMenu(0, 0)
        if menu_only:
            assert not select.select([helper.stdout], [], [], 0.2)[0], "opening the tray menu showed controls"
        else:
            assert read_line(helper) == "OPEN"
        menu.Event(1, "clicked", dbus.Int32(0), dbus.UInt32(0))
        assert read_line(helper) == "OPEN"
        dbus.Interface(item, SNI).Activate(0, 0)
        assert read_line(helper) == "OPEN"
        menu.Event(6, "clicked", dbus.Int32(0), dbus.UInt32(0))
        assert read_line(helper) == "EXIT"
        helper.stdin.close()
        assert helper.wait(timeout=5) == 0
        result.append("Native tray menu and lifecycle passed")
    except BaseException as exc:
        result.append(exc)
    finally:
        if helper.poll() is None:
            helper.terminate()
            helper.wait(timeout=3)
        GLib.idle_add(loop.quit)


threading.Thread(target=run, daemon=True).start()
loop.run()
assert result, "native tray test exited early"
if isinstance(result[0], BaseException):
    raise result[0]
print(result[0])
