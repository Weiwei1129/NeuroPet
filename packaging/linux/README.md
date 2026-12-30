# Linux packages

`build-packages.sh` turns a release's `NeuroPet_lite.zip` plus this source tree into:

| File | For |
|---|---|
| `NeuroPet-<ver>-x86_64.AppImage` (and `-aarch64`) | any distro, no install (make executable, run) |
| `neuropet_<ver>-1_amd64.deb` | Debian, Ubuntu, Mint, Pop!_OS … |
| `neuropet-<ver>-1.x86_64.rpm` | Fedora, openSUSE, Nobara … |
| `neuropet-<ver>-1-x86_64.pkg.tar.zst` (`.xz`, `.gz`) | Arch, CachyOS, EndeavourOS, Manjaro … |

All packages bundle an Eclipse Temurin **Java 8** runtime, because the animation
engine needs Nashorn and most distros no longer ship Java 8. Nothing else from
the Windows package (bundled Windows JRE, `Start.bat`, updater) is included.

## Build

```sh
JDK8_HOME=/path/to/jdk8 sh packaging/linux/build-packages.sh NeuroPet_lite.zip dist
```

Optional: `TARGET_ARCH=x86_64|aarch64` (default x86_64; ARM64 builds work from an
x86_64 machine because only a matching Java runtime is bundled), `JRE_TAR=`
(Java 8 JRE tarball for that architecture, otherwise downloaded from Adoptium),
`FORMATS="deb rpm arch appimage"`, `PKGREL=1`.
Tools: python3 with Pillow, dpkg-deb, rpmbuild, zstd, xz, gzip; appimagetool is
downloaded when missing. The included GitHub workflow
(`.github/workflows/linux-packages.yml`) runs this for every published release
and attaches the packages.

## How the installed program runs

Files go to `/usr/lib/neuropet` (read-only), the launcher to `/usr/bin/neuropet`,
plus a desktop entry, icons and AppStream metadata.

NeuroPet writes settings, memory, song lists and generated voice lines into its
own folder. So on start the launcher prepares a per-user folder,
`~/.local/share/neuropet` (`$XDG_DATA_HOME/neuropet`, or `$NEUROPET_HOME`):
large files are symlinked to the package, small text files are copied. Your
`conf/settings.properties` and `conf/theme.properties` are never replaced, and
files you add (songs, voices) stay when the package is updated.
Delete that folder to reset the pet.

## Limits (same as the Linux port)

X11/XWayland only, Windows-only features are missing, no automatic updates
(update through your package manager or a new AppImage).
