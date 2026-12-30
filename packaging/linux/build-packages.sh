#!/bin/sh
# Builds Linux packages of NeuroPet: AppImage, .deb, .rpm and Arch pkg.tar.{zst,xz,gz}.
#
# Usage:
#   packaging/linux/build-packages.sh <NeuroPet_lite.zip | extracted NeuroPet folder> [out-dir]
#
# Needs: a JDK 8 to build the jar (JAVA_HOME or JDK8_HOME), a Linux x64 Java 8 JRE
# tarball to bundle (JRE_TAR, default: downloaded from Adoptium/Temurin),
# python3, dpkg-deb, rpmbuild, zstd, xz, and appimagetool (downloaded if missing).
# Set FORMATS to a subset, e.g. FORMATS="deb arch" (default: all).
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
SRC=$REPO/source
LITE=${1:?"give NeuroPet_lite.zip or an extracted NeuroPet folder"}
OUT=${2:-$REPO/dist}
FORMATS=${FORMATS:-"appimage deb rpm arch"}
PKGREL=${PKGREL:-1}
WORK=${WORK:-$REPO/build-linux-${TARGET_ARCH:-x86_64}}
VERSION=$(tr -d ' \r\n' < "$SRC/resources/neuro_version.txt")
# Package managers do not like '-' in versions: 2026.12.29-3 -> 2026.12.29.3
PKGVER=$(echo "$VERSION" | tr '-' '.')
TARGET_ARCH=${TARGET_ARCH:-x86_64}            # x86_64 or aarch64
case $TARGET_ARCH in
    x86_64)  ARCH_DEB=amd64; ARCH_RPM=x86_64;  ARCH_PAC=x86_64;  JRE_ARCH=x64 ;;
    aarch64) ARCH_DEB=arm64; ARCH_RPM=aarch64; ARCH_PAC=aarch64; JRE_ARCH=aarch64 ;;
    *) echo "unsupported TARGET_ARCH $TARGET_ARCH" >&2; exit 1 ;;
esac

echo "== NeuroPet $VERSION (package version $PKGVER-$PKGREL, $TARGET_ARCH)"
rm -rf "$WORK"; mkdir -p "$WORK" "$OUT"

# ---------------------------------------------------------------- 1. jar
JDK=${JDK8_HOME:-${JAVA_HOME:-}}
JAVA_HOME=$JDK sh "$SRC/build.sh"

# ---------------------------------------------------------------- 2. game files
GAME=$WORK/game
mkdir -p "$GAME"
if [ -d "$LITE" ]; then
    cp -a "$LITE/." "$GAME/"
else
    python3 - "$LITE" "$GAME" <<'PY'
import os, sys, zipfile
src, dst = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(src) as z:
    for m in z.infolist():
        name = m.filename
        if not name.startswith("NeuroPet/"):
            continue
        rel = name[len("NeuroPet/"):]
        if not rel:
            continue
        path = os.path.normpath(os.path.join(dst, rel))
        if not path.startswith(os.path.abspath(dst) + os.sep):
            raise SystemExit("unsafe path in zip: " + name)
        if name.endswith("/"):
            os.makedirs(path, exist_ok=True)
            continue
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with z.open(m) as f, open(path, "wb") as o:
            o.write(f.read())
PY
fi
# Windows-only parts are not shipped.
rm -rf "$GAME/jre" "$GAME/source" "$GAME/Start.bat" "$GAME/update"
cp "$SRC/Neurolings.jar" "$GAME/Neurolings.jar"
find "$GAME" -type d -exec chmod 755 {} +
find "$GAME" -type f -exec chmod 644 {} +

# ---------------------------------------------------------------- 3. Java 8 runtime
JRE_TAR=${JRE_TAR:-$WORK/jre8.tar.gz}
if [ ! -f "$JRE_TAR" ]; then
    echo "== downloading Temurin 8 JRE"
    curl -fsSL -o "$JRE_TAR" "https://api.adoptium.net/v3/binary/latest/8/ga/linux/$JRE_ARCH/jre/hotspot/normal/eclipse"
fi
mkdir -p "$WORK/jre-x"
tar xzf "$JRE_TAR" -C "$WORK/jre-x"
JRE_DIR=$(find "$WORK/jre-x" -mindepth 1 -maxdepth 1 -type d | head -n1)

# ---------------------------------------------------------------- 4. file tree (/usr)
ROOT=$WORK/root
LIB=$ROOT/usr/lib/neuropet
mkdir -p "$LIB" "$ROOT/usr/bin" "$ROOT/usr/share/applications" "$ROOT/usr/share/metainfo" \
         "$ROOT/usr/share/licenses/neuropet" "$ROOT/usr/share/doc/neuropet"
cp -a "$GAME/." "$LIB/"
cp -a "$JRE_DIR" "$LIB/jre"
echo "$PKGVER-$PKGREL" > "$LIB/.package-version"
install -m 755 "$HERE/neuropet" "$ROOT/usr/bin/neuropet"
install -m 644 "$HERE/neuropet.desktop" "$ROOT/usr/share/applications/neuropet.desktop"
install -m 644 "$HERE/io.github.weiwei1129.NeuroPet.metainfo.xml" "$ROOT/usr/share/metainfo/"
install -m 644 "$REPO/LICENSE" "$ROOT/usr/share/licenses/neuropet/LICENSE"
cp -a "$REPO/licenses/." "$ROOT/usr/share/licenses/neuropet/"
[ -d "$GAME/LICENSES" ] && cp -a "$GAME/LICENSES/." "$ROOT/usr/share/licenses/neuropet/game/" 2>/dev/null || true
install -m 644 "$REPO/README.md" "$ROOT/usr/share/doc/neuropet/README.md"
python3 - "$GAME/ui/pet.ico" "$ROOT/usr/share/icons/hicolor" <<'PY'
import os, sys
from PIL import Image
ico, base = sys.argv[1], sys.argv[2]
im = Image.open(ico)
for s in sorted(im.ico.sizes()):
    if s[0] not in (16, 24, 32, 48, 64, 128, 256): continue
    d = os.path.join(base, "%dx%d" % s, "apps"); os.makedirs(d, exist_ok=True)
    im.ico.getimage(s).convert("RGBA").save(os.path.join(d, "neuropet.png"))
PY
find "$ROOT" -type d -exec chmod 755 {} +
find "$ROOT/usr/share" -type f -exec chmod 644 {} +
SIZE_KB=$(du -sk "$ROOT/usr" | cut -f1)

SUMMARY="Desktop pet with Neuro, Evil and Vedal (fan-made, unofficial)"
URL="https://github.com/Weiwei1129/NeuroPet"
LICENSES="GPL-3.0-only AND CC-BY-NC-SA-4.0 AND CC-BY-3.0"

want() { case " $FORMATS " in *" $1 "*) return 0 ;; esac; return 1; }

# ---------------------------------------------------------------- 5a. .deb
if want deb; then
    echo "== deb"
    D=$WORK/deb; rm -rf "$D"; mkdir -p "$D"; cp -a "$ROOT/." "$D/"
    mkdir -p "$D/DEBIAN"
    cat > "$D/DEBIAN/control" <<EOF
Package: neuropet
Version: $PKGVER-$PKGREL
Architecture: $ARCH_DEB
Maintainer: NeuroPet packaging <https://github.com/Weiwei1129/NeuroPet/issues>
Installed-Size: $SIZE_KB
Depends: libc6, libx11-6, libxext6, libxrender1, libxtst6, libxi6, libfreetype6, fontconfig, libasound2 | libasound2t64
Recommends: python3-dbus, python3-gi, gir1.2-gdkpixbuf-2.0
Section: games
Priority: optional
Homepage: $URL
Description: $SUMMARY
 Neuro, Evil and Vedal walk around your desktop, talk, sing and react to you.
 Linux support is experimental and needs X11 or XWayland.
 Bundles a Java 8 runtime (Eclipse Temurin).
EOF
    cat > "$D/usr/share/doc/neuropet/copyright" <<EOF
Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: NeuroPet
Source: $URL

Files: *
Copyright: NeuroPet contributors (see README.md and /usr/share/licenses/neuropet)
License: GPL-3.0-only AND CC-BY-NC-SA-4.0 AND CC-BY-3.0
 Code GPL-3.0-only, character sprites CC-BY-NC-SA-4.0 (non-commercial),
 ChaosFerret artwork CC-BY-3.0. Full texts in /usr/share/licenses/neuropet.

Files: usr/lib/neuropet/jre/*
Copyright: Eclipse Adoptium, Oracle and OpenJDK contributors
License: GPL-2.0-with-classpath-exception
 See /usr/lib/neuropet/jre/LICENSE and /usr/lib/neuropet/jre/legal.
EOF
    (cd "$D" && find usr -type f -print0 | sort -z | xargs -0 md5sum) > "$D/DEBIAN/md5sums"
    dpkg-deb --root-owner-group -Zxz -b "$D" "$OUT/neuropet_${PKGVER}-${PKGREL}_${ARCH_DEB}.deb" >/dev/null
fi

# ---------------------------------------------------------------- 5b. .rpm
if want rpm; then
    echo "== rpm"
    R=$WORK/rpm; rm -rf "$R"; mkdir -p "$R/SPECS" "$R/BUILD" "$R/RPMS" "$R/BUILDROOT"
    sed -e "s|@VERSION@|$PKGVER|g" -e "s|@RELEASE@|$PKGREL|g" -e "s|@SUMMARY@|$SUMMARY|g" \
        -e "s|@URL@|$URL|g" -e "s|@LICENSE@|$LICENSES|g" -e "s|@ROOT@|$ROOT|g" -e "s|@ARCH@|$ARCH_RPM|g" \
        "$HERE/neuropet.spec.in" > "$R/SPECS/neuropet.spec"
    rpmbuild --quiet -bb --target "$ARCH_RPM" --define "_topdir $R" --define "_dbpath $R/rpmdb" --define "_buildhost neuropet-build" \
        --define "_binary_payload w19.zstdio" "$R/SPECS/neuropet.spec"
    cp "$R"/RPMS/*/*.rpm "$OUT/"
fi

# ---------------------------------------------------------------- 5c. Arch
if want arch; then
    echo "== arch"
    ARCH_PAC=$ARCH_PAC python3 "$HERE/make-pacman-pkg.py" "$ROOT" "$OUT" "$PKGVER" "$PKGREL" "$SIZE_KB" \
        "$SUMMARY" "$URL" "$LICENSES"
fi

# ---------------------------------------------------------------- 5d. AppImage
if want appimage; then
    echo "== AppImage"
    A=$WORK/NeuroPet.AppDir; rm -rf "$A"; mkdir -p "$A"; cp -a "$ROOT/usr" "$A/usr"
    cp "$HERE/neuropet.desktop" "$A/neuropet.desktop"
    cp "$ROOT/usr/share/icons/hicolor/256x256/apps/neuropet.png" "$A/neuropet.png"
    ln -s neuropet.png "$A/.DirIcon"
    cat > "$A/AppRun" <<'EOF'
#!/bin/sh
APPDIR=${APPDIR:-$(cd "$(dirname "$0")" && pwd)}
export APPDIR
exec "$APPDIR/usr/bin/neuropet" "$@"
EOF
    chmod 755 "$A/AppRun"
    TOOL=${APPIMAGETOOL:-$WORK/appimagetool}
    if [ ! -x "$TOOL" ]; then
        curl -fsSL -o "$TOOL" https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage
        chmod +x "$TOOL"
    fi
    ARCH=$TARGET_ARCH APPIMAGE_EXTRACT_AND_RUN=1 "$TOOL" --no-appstream -n "$A" "$OUT/NeuroPet-${PKGVER}-${TARGET_ARCH}.AppImage" >/dev/null
fi

(cd "$OUT" && rm -f SHA256SUMS && sha256sum -- * > SHA256SUMS)
echo "== done:"
ls -la "$OUT"
