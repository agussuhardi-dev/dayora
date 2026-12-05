#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
export CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER=x86_64-w64-mingw32-gcc
# Keep the bundled SQLite C build within smaller cross-builder memory limits.
export CFLAGS_x86_64_pc_windows_gnu="${CFLAGS_x86_64_pc_windows_gnu:--O1}"
cargo build --release --locked --target x86_64-pc-windows-gnu
build_dir=${CARGO_TARGET_DIR:-target}
mkdir -p target/installers
staging=$(mktemp -d "$(pwd)/target/installers/.windows.XXXXXX")
trap 'rm -rf -- "$staging"' EXIT
makensis "-DBINARY=$(cd "$build_dir" && pwd)/x86_64-pc-windows-gnu/release/dayora-agent.exe" \
  "-DOUTPUT=$staging/Dayora-Agent-Windows-x64.exe" packaging/windows/DayoraAgent.nsi
mv "$staging/Dayora-Agent-Windows-x64.exe" target/installers/
