#!/bin/bash
# Makes the Windows, macOS and Linux downloads, each with its own small Java runtime.
# Usage (on Linux x64): build-packages.sh <folder with the unpacked JDK 21 of: win-x64 mac-x64 mac-arm64 linux-x64> <new output folder>
set -euo pipefail
JDKS=$(realpath "$1"); mkdir -p "$2"; OUT=$(realpath "$2"); ROOT=$(cd "$(dirname "$0")/.." && pwd)
JAR="$ROOT/build/libs/mobile-ai-coder-desktop.jar"; V=$(tr -d '[:space:]' < "$ROOT/src/main/resources/version.txt")
MODS=java.base,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.scripting,java.security.jgss,java.sql,java.xml,jdk.crypto.ec,jdk.httpserver,jdk.jsobject,jdk.management,jdk.unsupported,jdk.unsupported.desktop,jdk.xml.dom
JLINK="$JDKS/linux-x64/bin/jlink"
home() { case $1 in mac-*) echo "$JDKS/$1/Contents/Home";; *) echo "$JDKS/$1";; esac; }

pack() {
  local t=$1 w="$OUT/work-$1" rt
  mkdir -p "$w"
  case $t in
    mac-*) local app="$w/Mobile AI Coder.app/Contents"; mkdir -p "$app/MacOS" "$app/Resources"; rt="$app/Resources/runtime"; cp "$JAR" "$app/Resources/app.jar"; echo "$V" > "$app/Resources/VERSION" ;;
    *) mkdir -p "$w/MobileAICoder"; rt="$w/MobileAICoder/runtime"; cp "$JAR" "$w/MobileAICoder/app.jar"; echo "$V" > "$w/MobileAICoder/VERSION" ;;
  esac
  "$JLINK" --module-path "$(home "$t")/jmods" --add-modules "$MODS" --strip-java-debug-attributes --no-header-files --no-man-pages --compress zip-6 --output "$rt"
  case $t in mac-*)   # jlink takes differently signed copies; use the publisher's signed and notarized files (same build) instead
    (cd "$rt" && find bin lib -type f) | while read -r f; do
      if [ -f "$(home "$t")/$f" ] && [[ $f == bin/* || $f == *.dylib || $f == lib/jspawnhelper ]]; then cp -f "$(home "$t")/$f" "$rt/$f"; chmod u+w "$rt/$f"; fi
    done ;;
  esac
  case $t in
    win-*)
      python3 -c 'import sys; from PIL import Image; Image.open(sys.argv[1]).convert("RGBA").save(sys.argv[2], sizes=[(s, s) for s in (16, 32, 48, 256)])' "$ROOT/../docs/icon.png" "$w/MobileAICoder/icon.ico"
      printf '@echo off\r\ncd /d "%%~dp0"\r\nstart "" "runtime\\bin\\javaw.exe" -jar "app.jar"\r\n' > "$w/MobileAICoder/Mobile AI Coder.bat" ;;
    linux-*)
      cp "$ROOT/../docs/icon.png" "$w/MobileAICoder/icon.png"
      cat > "$w/MobileAICoder/mobile-ai-coder" <<'S'
#!/bin/sh
D=$(dirname "$(readlink -f "$0")")
exec "$D/runtime/bin/java" -jar "$D/app.jar" "$@"
S
      cat > "$w/MobileAICoder/add-to-menu.sh" <<'S'
#!/bin/sh
# Adds the app to your start menu (only for your user; no admin rights needed).
D=$(dirname "$(readlink -f "$0")"); A="${XDG_DATA_HOME:-$HOME/.local/share}/applications"; mkdir -p "$A"
printf '[Desktop Entry]\nType=Application\nName=Mobile AI Coder\nExec="%s/mobile-ai-coder"\nIcon=%s/icon.png\nCategories=Development;\n' "$D" "$D" > "$A/mobile-ai-coder.desktop"
cat > "$D/update.sh" <<'U'
#!/bin/bash
curl -fsSL https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/install.sh | bash
echo; read -r -p "Press Enter to close."
U
chmod +x "$D/update.sh"
printf '[Desktop Entry]\nType=Application\nName=Update Mobile AI Coder\nExec="%s/update.sh"\nIcon=%s/icon.png\nTerminal=true\nCategories=Development;\n' "$D" "$D" > "$A/mobile-ai-coder-update.desktop"
echo "Added to your menu. Keep this folder where it is."
S
      chmod +x "$w/MobileAICoder/mobile-ai-coder" "$w/MobileAICoder/add-to-menu.sh" ;;
    mac-*)
      cat > "$app/MacOS/launcher" <<'S'
#!/bin/sh
D=$(cd "$(dirname "$0")/../Resources" && pwd)
export PATH="$PATH:/usr/local/bin:/opt/homebrew/bin"
exec "$D/runtime/bin/java" -Dapple.awt.UIElement=true -jar "$D/app.jar"
S
      chmod +x "$app/MacOS/launcher"
      cat > "$app/Info.plist" <<S
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleName</key><string>Mobile AI Coder</string><key>CFBundleIdentifier</key><string>com.mobileaicoder.desktop</string>
<key>CFBundleExecutable</key><string>launcher</string><key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>$V</string><key>CFBundleVersion</key><string>$V</string><key>LSMinimumSystemVersion</key><string>11.0</string>
</dict></plist>
S
      ;;
  esac
  case $t in
    linux-*) tar -C "$w" -czf "$OUT/mobile-ai-coder-$t.tar.gz" MobileAICoder ;;
    *) python3 - "$w" "$OUT/mobile-ai-coder-$t.zip" <<'P'
import os, sys, zipfile
src, out = sys.argv[1:]
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:   # keeps the "may run" bit that macOS needs
    for d, _, fs in os.walk(src):
        for f in sorted(fs):
            p = os.path.join(d, f); z.write(p, os.path.relpath(p, src))
P
    ;;
  esac
  echo "packed $t"
}
pids=(); for t in win-x64 mac-x64 mac-arm64 linux-x64; do pack $t & pids+=($!); done
for p in "${pids[@]}"; do wait "$p"; done
ls -l "$OUT"/mobile-ai-coder-*
