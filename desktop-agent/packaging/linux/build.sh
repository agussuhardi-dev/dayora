#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
build_dir=${CARGO_TARGET_DIR:-target}
if [ -n "${DAYORA_LINUX_TARGET:-}" ]; then
    architecture=${DAYORA_LINUX_ARCHITECTURE:?Set the Debian architecture for the Rust target}
    cargo build --release --locked --target "$DAYORA_LINUX_TARGET"
    binary="$build_dir/$DAYORA_LINUX_TARGET/release/dayora-agent"
else
    architecture=$(dpkg --print-architecture)
    cargo build --release --locked
    binary="$build_dir/release/dayora-agent"
fi
staging=$(mktemp -d)
trap 'rm -rf -- "$staging"' EXIT
install -d "$staging/DEBIAN" "$staging/usr/lib/dayora-agent" "$staging/usr/bin" "$staging/usr/share/applications" target/installers
install -m 755 "$binary" "$staging/usr/lib/dayora-agent/dayora-agent"
install -m 755 packaging/linux/launch "$staging/usr/bin/dayora-agent"
cat > "$staging/DEBIAN/control" <<CONTROL
Package: dayora-agent
Version: 0.1.0
Architecture: $architecture
Maintainer: Dayora
Depends: libc6, x11-utils, xprintidle, zenity, xdg-utils
Description: Records desktop application usage for Dayora.
CONTROL
cat > "$staging/usr/share/applications/dev.agussuhardi.dayora.agent.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Dayora Agent
Exec=dayora-agent
Terminal=true
Categories=Utility;
DESKTOP
out="dayora-agent_0.1.0_${architecture}.deb"
output_staging=$(mktemp -d "$(pwd)/target/installers/.linux.XXXXXX")
trap 'rm -rf -- "$staging" "$output_staging"' EXIT
find "$staging" -type d -exec chmod 755 {} +
dpkg-deb --root-owner-group --build "$staging" "$output_staging/$out"
mv "$output_staging/$out" "target/installers/$out"
