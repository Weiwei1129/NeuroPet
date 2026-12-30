#!/bin/sh
# Install standalone Nashorn and its runtime dependencies in an extracted NeuroPet folder.
set -eu
release=${1:-.}
if [ ! -d "$release/lib" ] || [ ! -d "$release/conf" ]; then
    echo "Pass the extracted NeuroPet folder to prepare-wayland.sh." >&2
    exit 1
fi
destination="$release/lib/wayland"
mkdir -p "$destination"
download=
trap 'if [ -n "$download" ] && [ -f "$download" ]; then rm -- "$download"; fi' EXIT

while read -r checksum path; do
    name=${path##*/}
    target="$destination/$name"
    if [ -f "$target" ] && printf '%s  %s\n' "$checksum" "$target" | sha256sum -c --status; then
        continue
    fi
    download=$(mktemp "$destination/.download.XXXXXX")
    curl --fail --silent --show-error --location --max-time 60 \
        "https://repo.maven.apache.org/maven2/$path" -o "$download"
    printf '%s  %s\n' "$checksum" "$download" | sha256sum -c --status
    chmod 644 "$download"
    mv -- "$download" "$target"
    download=
done <<'DEPENDENCIES'
3f2b62e55b5458ba2e8a0cc4599aa3abe81b1422e31c38bb8294a7096ceee6f2 org/openjdk/nashorn/nashorn-core/15.7/nashorn-core-15.7.jar
2f67e11ceec819ebd88ddee5300aba699b1cbab2e20c22e97cf027d3be93959b org/ow2/asm/asm/7.3.1/asm-7.3.1.jar
46b8a8efd4b94facb5ab4b35afe30ee0546ae7a43d2c64e6def56c2f168fefa5 org/ow2/asm/asm-analysis/7.3.1/asm-analysis-7.3.1.jar
87cd8bb3c6bf6bcbb33fca48060c5065f66ebf6a3d7de9bf18bff51bcf156ebc org/ow2/asm/asm-commons/7.3.1/asm-commons-7.3.1.jar
f91a4a8aa868c5c4665bb4fd134019a91f9f8b9216527fba295e3c8b5422b78b org/ow2/asm/asm-tree/7.3.1/asm-tree-7.3.1.jar
182128592742ed4883ac82bf205f137b6bfbe1234c68e6feb13759e75a85b729 org/ow2/asm/asm-util/7.3.1/asm-util-7.3.1.jar
DEPENDENCIES
