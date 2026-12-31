#!/bin/sh
# Linux launcher for NeuroPet.
set -eu
cd -- "$(dirname -- "$0")"

if [ "${1:-}" = --install-gnome-extension ]; then
    exec python3 - Neurolings.jar <<'PY'
import os
from pathlib import Path
import sys
import tempfile
from zipfile import ZipFile

uuid = "neuropet-overlay@neuro.pet"
data_home = Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share")
extensions = data_home / "gnome-shell/extensions"
target = extensions / uuid
try:
    with ZipFile(sys.argv[1]) as jar:
        files = {name: jar.read("gnome-extension/" + name) for name in ("metadata.json", "extension.js")}
    extensions.mkdir(parents=True, exist_ok=True)
    if target.exists() or target.is_symlink():
        if target.is_symlink() or not all(
                (target / name).is_file() and (target / name).read_bytes() == data for name, data in files.items()):
            sys.exit("An existing extension differs at " + str(target) + ". Remove it through GNOME Extensions before reinstalling.")
    else:
        with tempfile.TemporaryDirectory(dir=extensions) as staging:
            extension = Path(staging) / uuid
            extension.mkdir()
            for name, data in files.items():
                (extension / name).write_bytes(data)
            extension.rename(target)
except (OSError, KeyError, ValueError) as error:
    sys.exit("Could not install the NeuroPet GNOME Shell extension: " + str(error))
print("Installed NeuroPet Overlay. Start a new GNOME session, then enable " + uuid + ".")
PY
fi

if [ ! -f Neurolings.jar ] || [ ! -d conf ] || [ ! -d img ] || [ ! -d lib ]; then
    echo "Copy Start.sh and the rebuilt Neurolings.jar into the extracted NeuroPet folder." >&2
    exit 1
fi
if [ "${1:-}" = --wayland ]; then
    shift
    if [ -z "${WAYLAND_DISPLAY:-}" ]; then
        echo "Start NeuroPet --wayland from a Wayland session." >&2
        exit 1
    fi
    RUNTIME=${NEUROPET_WAYLAND_JAVA_HOME:-./wayland-jre}
    if [ ! -x "$RUNTIME/bin/java" ] || [ ! -f "$RUNTIME/lib/libawt_wlawt.so" ]; then
        echo "Set NEUROPET_WAYLAND_JAVA_HOME to a JetBrains Runtime with WLToolkit." >&2
        exit 1
    fi
    if [ ! -f lib/wayland/nashorn-core-15.7.jar ]; then
        echo "Run prepare-wayland.sh against this NeuroPet folder to install standalone Nashorn." >&2
        exit 1
    fi
    unset DISPLAY
    exec "$RUNTIME/bin/java" -Xmx512m -Dfile.encoding=UTF-8 -Dawt.toolkit.name=WLToolkit \
        -Dneuropet.wayland=true -cp 'Neurolings.jar:lib/*:lib/wayland/*' com.group_finity.mascot.Main "$@"
fi

if [ -z "${DISPLAY:-}" ]; then
    echo "NeuroPet requires X11 or XWayland (DISPLAY is not set). Use --wayland for native Wayland." >&2
    exit 1
fi

JAVA=java
if [ -n "${JAVA_HOME:-}" ]; then JAVA="$JAVA_HOME/bin/java"; fi
if ! command -v "$JAVA" >/dev/null 2>&1; then
    echo "Install a Java 8 desktop runtime or set JAVA_HOME to one." >&2
    exit 1
fi
# Java 15+ no longer includes the Nashorn engine used by the original animation code.
case $("$JAVA" -version 2>&1) in
    *'version "1.8.'*) ;;
    *) echo "NeuroPet needs Java 8 (the animation engine uses Nashorn)." >&2; exit 1 ;;
esac
exec "$JAVA" -Xmx512m -Dfile.encoding=UTF-8 -Dsun.java2d.opengl=false -Dsun.java2d.xrender=true -jar Neurolings.jar "$@"
