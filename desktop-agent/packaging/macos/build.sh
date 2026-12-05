#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."

origin=${DAYORA_BUILD_ORIGIN:-https://dayora.mocking.biz.id}
export DAYORA_BUILD_ORIGIN="$origin"
cargo build --release --locked
build="$(pwd)/target/macos-package"
payload="$(mktemp -d)"
trap 'rm -rf -- "$payload"' EXIT
app="$payload/Dayora Agent.app"
mkdir -p "$build" "$app/Contents/MacOS" "$app/Contents/Resources"
swiftc -O -target "$(uname -m)-apple-macos13.0" -module-cache-path "$build/module-cache" -framework AppKit -framework ServiceManagement packaging/macos/AgentMenu.swift -o "$app/Contents/MacOS/DayoraAgent"
install -m 755 target/release/dayora-agent "$app/Contents/Resources/dayora-agent"
cat > "$app/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>dev.agussuhardi.dayora.agent</string>
  <key>CFBundleName</key><string>Dayora Agent</string>
  <key>CFBundleExecutable</key><string>DayoraAgent</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>0.1.0</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>LSUIElement</key><true/>
  <key>NSAppleEventsUsageDescription</key><string>Dayora reads the active browser tab’s domain to record website usage.</string>
</dict></plist>
PLIST
/usr/libexec/PlistBuddy -c "Add :DayoraOrigin string $origin" "$app/Contents/Info.plist"
codesign --force --sign "${DAYORA_APP_SIGN_IDENTITY:--}" "$app/Contents/Resources/dayora-agent"
codesign --force --sign "${DAYORA_APP_SIGN_IDENTITY:--}" "$app"
codesign --verify --deep --strict "$app"
out="$build/Dayora-Agent-macOS-$(uname -m).pkg"
set -- --root "$payload" --install-location /Applications --identifier dev.agussuhardi.dayora.agent --version 0.1.0
if [[ -n "${DAYORA_INSTALLER_SIGN_IDENTITY:-}" ]]; then
  set -- "$@" --sign "$DAYORA_INSTALLER_SIGN_IDENTITY"
fi
pkgbuild "$@" "$out"
printf 'Installer: %s\n' "$out"
