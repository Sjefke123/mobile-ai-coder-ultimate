#!/bin/bash
# Mobile AI Coder: installs, updates, repairs or rolls back the computer version on Linux and Mac, for your user only (no admin password).
# Works on its own, also when the app does not open:  install.sh [update|repair|rollback]   (or MAC_MODE=...)
set -euo pipefail
main() {
  local mode="${1:-${MAC_MODE:-update}}" repo="https://github.com/Sjefke123/mobile-ai-coder-ultimate" data="$HOME/.mobileaicoder"
  local file dir prev want got url base version="" part old="" sys
  sys=$(uname -s)
  case "$sys-$(uname -m)" in
    Linux-x86_64) file=mobile-ai-coder-linux-x64.tar.gz ;;
    Darwin-arm64) file=mobile-ai-coder-mac-arm64.zip ;;
    Darwin-x86_64) file=mobile-ai-coder-mac-x64.zip ;;
    *) echo "Sorry, there is no version for this computer yet ($sys $(uname -m))."; exit 1 ;;
  esac
  if [ "$sys" = Darwin ]; then dir="$HOME/Applications/Mobile AI Coder.app"; prev="$HOME/Applications/.Mobile AI Coder previous.app"
  else dir="${XDG_DATA_HOME:-$HOME/.local/share}/mobile-ai-coder-app"; prev="$dir.previous"; fi
  mkdir -p "$data/download" "$(dirname "$dir")"
  old=$(version_of "$dir")

  if [ "$mode" = rollback ]; then
    [ -d "$prev" ] || { echo "There is no previous version to go back to."; exit 1; }
    quit_app
    rm -rf "$dir.swap"; [ ! -d "$dir" ] || mv "$dir" "$dir.swap"
    mv "$prev" "$dir"; [ ! -d "$dir.swap" ] || mv "$dir.swap" "$prev"
    version_of "$prev" > "$data/previous-version"
    history "rollback ${old:-?} -> $(version_of "$dir")  ok"
    echo "Done! You are back on the previous version."; finish; return
  fi

  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
  echo "1/3  Downloading Mobile AI Coder…"
  if [ -n "${MAC_BASE:-}" ]; then base="$MAC_BASE"
  else   # the GitHub Release of the newest version, or the copy in the repository while that release is not there yet
    version=$(curl -fsSL --retry 3 "$repo/raw/main/releases/desktop.json" | sed -n 's/.*"version": *"\([^"]*\)".*/\1/p')
    base="$repo/releases/download/desktop-v$version"
    curl -fsIL -o /dev/null "$base/$file" 2>/dev/null && curl -fsL "$base/SHA256SUMS.txt" 2>/dev/null | grep -q "$file" || base="$repo/raw/main/releases/desktop"
  fi
  curl -fsSL --retry 3 -o "$tmp/sums" "$base/SHA256SUMS.txt"
  want=$(awk -v f="$file" '$2 == f { print $1 }' "$tmp/sums")
  [ -n "$want" ] || fail "The list of checksums is not complete. Wait 5 minutes and try again."
  part="$data/download/${want:0:12}-$file"   # named after its checksum, so a half download of another version is never continued
  if [ "$(sha "$part")" != "$want" ]; then
    curl -fL --retry 3 -C - --progress-bar -o "$part" "$base/$file" || curl -fL --retry 3 --progress-bar -o "$part" "$base/$file" || fail "The download stopped. Run this again: it goes on where it was."
  fi
  if [ "$(sha "$part")" != "$want" ]; then rm -f "$part"; fail "The download is damaged or was just updated. Wait 5 minutes and try again."; fi

  echo "2/3  Installing…"
  mkdir "$tmp/new"
  if [ "$sys" = Darwin ]; then ditto -x -k "$part" "$tmp/new"; got="$tmp/new/Mobile AI Coder.app"
  else tar -xzf "$part" -C "$tmp/new"; got="$tmp/new/MobileAICoder"; fi
  healthy "$got" || fail "The new version does not start on this computer. Nothing was changed."
  quit_app
  rm -rf "$prev"; [ ! -d "$dir" ] || mv "$dir" "$prev"
  if ! mv "$got" "$dir" || ! healthy "$dir"; then
    rm -rf "$dir"; [ ! -d "$prev" ] || mv "$prev" "$dir"
    fail "Installing did not work, so the old version was put back."
  fi
  if [ -d "$prev" ]; then echo "${old:-older}" > "$data/previous-version"; fi
  rm -f "$data/download/"*
  history "$mode ${old:-new} -> $(version_of "$dir")  ok"
  finish
}
version_of() { local f; for f in "$1/VERSION" "$1/Contents/Resources/VERSION"; do if [ -f "$f" ]; then cat "$f"; return; fi; done; }
sha() { [ -f "$1" ] || return 0; local s; if command -v sha256sum >/dev/null; then s=$(sha256sum "$1"); else s=$(shasum -a 256 "$1"); fi; echo "${s%% *}"; }
history() { echo "$(date '+%Y-%m-%d %H:%M')  $1" >> "$HOME/.mobileaicoder/update-history.log"; }
fail() { history "failed: $1"; echo "Not installed: $1"; exit 1; }
healthy() {
  if [ -d "$1/Contents" ]; then "$1/Contents/Resources/runtime/bin/java" -jar "$1/Contents/Resources/app.jar" --self-test >/dev/null 2>&1
  else "$1/runtime/bin/java" -jar "$1/app.jar" --self-test >/dev/null 2>&1; fi
}
quit_app() {
  [ -f "$HOME/.mobileaicoder/running.url" ] || return 0
  local url; url=$(cat "$HOME/.mobileaicoder/running.url")
  curl -s -m 3 -o /dev/null -H "Cookie: mac=${url##*t=}" -H 'Content-Type: application/json' -d '{}' "${url%%/\?t=*}/api/quit" || true; sleep 1
}
finish() {
  local raw="https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main"
  if [ "$(uname -s)" = Darwin ]; then
    local dir="$HOME/Applications/Mobile AI Coder.app"
    "$dir/Contents/Resources/runtime/bin/java" -jar "$dir/Contents/Resources/app.jar" --prepare-window || true
    printf '#!/bin/bash\ncurl -fsSL %s/install.sh | bash\n' "$raw" > "$HOME/Applications/Update Mobile AI Coder.command"
    chmod +x "$HOME/Applications/Update Mobile AI Coder.command"
    echo "3/3  Done! It is in Applications in your home folder. Opening it now."
    [ -n "${MAC_NO_START:-}" ] || open "$dir"
  else
    local dir="${XDG_DATA_HOME:-$HOME/.local/share}/mobile-ai-coder-app"
    "$dir/add-to-menu.sh" >/dev/null; "$dir/mobile-ai-coder" --prepare-window || true
    echo "3/3  Done! Find 'Mobile AI Coder' in your start menu. Opening it now."
    [ -n "${MAC_NO_START:-}" ] || (nohup "$dir/mobile-ai-coder" >/dev/null 2>&1 &)
  fi
}
main "$@"
