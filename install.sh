#!/bin/bash
# Mobile AI Coder: installs or updates the computer version on Linux and Mac, for your user only (no admin password).
set -euo pipefail
main() {
  local base="${MAC_BASE:-https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/desktop}" file dir tmp want got url
  case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) file=mobile-ai-coder-linux-x64.tar.gz ;;
    Darwin-arm64) file=mobile-ai-coder-mac-arm64.zip ;;
    Darwin-x86_64) file=mobile-ai-coder-mac-x64.zip ;;
    *) echo "Sorry, there is no version for this computer yet ($(uname -s) $(uname -m))."; exit 1 ;;
  esac
  tmp=$(mktemp -d); trap "rm -rf '$tmp'" EXIT
  echo "1/3  Downloading Mobile AI Coder…"
  curl -fL --retry 3 --progress-bar -o "$tmp/$file" "$base/$file"
  curl -fsSL --retry 3 -o "$tmp/sums" "$base/SHA256SUMS.txt"
  want=$(awk -v f="$file" '$2 == f { print $1 }' "$tmp/sums")
  if command -v sha256sum >/dev/null; then got=$(sha256sum "$tmp/$file"); else got=$(shasum -a 256 "$tmp/$file"); fi
  if [ -z "$want" ] || [ "${got%% *}" != "$want" ]; then echo "The download is not complete or was just updated. Wait 5 minutes and try again."; exit 1; fi

  echo "2/3  Installing…"
  if [ -f "$HOME/.mobileaicoder/running.url" ]; then   # close the old version first
    url=$(cat "$HOME/.mobileaicoder/running.url")
    curl -s -m 3 -o /dev/null -H "Cookie: mac=${url##*t=}" -H 'Content-Type: application/json' -d '{}' "${url%%/\?t=*}/api/quit" || true; sleep 1
  fi
  mkdir "$tmp/new"
  if [ "$(uname -s)" = Darwin ]; then
    ditto -x -k "$tmp/$file" "$tmp/new"; mkdir -p "$HOME/Applications"; dir="$HOME/Applications/Mobile AI Coder.app"
    rm -rf "$dir"; mv "$tmp/new/Mobile AI Coder.app" "$dir"
    "$dir/Contents/Resources/runtime/bin/java" -jar "$dir/Contents/Resources/app.jar" --prepare-window || true
    printf '#!/bin/bash\ncurl -fsSL https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/install.sh | bash\n' > "$HOME/Applications/Update Mobile AI Coder.command"
    chmod +x "$HOME/Applications/Update Mobile AI Coder.command"
    echo "3/3  Done! It is in Applications in your home folder. Opening it now."
    [ -n "${MAC_NO_START:-}" ] || open "$dir"
  else
    tar -xzf "$tmp/$file" -C "$tmp/new"; dir="${XDG_DATA_HOME:-$HOME/.local/share}/mobile-ai-coder-app"
    mkdir -p "$(dirname "$dir")"; rm -rf "$dir"; mv "$tmp/new/MobileAICoder" "$dir"
    "$dir/add-to-menu.sh" >/dev/null; "$dir/mobile-ai-coder" --prepare-window || true
    echo "3/3  Done! Find 'Mobile AI Coder' in your start menu. Opening it now."
    [ -n "${MAC_NO_START:-}" ] || (nohup "$dir/mobile-ai-coder" >/dev/null 2>&1 &)
  fi
}
main
