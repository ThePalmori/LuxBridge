#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
root=${1:?Usage: stage-linux.sh DESTDIR [SYSTEMD_USER_UNIT_DIR]}
unit_dir=${2:-/usr/lib/systemd/user}
install -Dm644 linux/daemon.py "$root/usr/lib/luxbridge/daemon.py"
install -Dm644 linux/gui.py "$root/usr/lib/luxbridge/gui.py"
install -Dm644 linux/ru.luxbridge.Desktop.desktop "$root/usr/share/applications/ru.luxbridge.Desktop.desktop"
install -Dm644 linux/ru.luxbridge.Desktop.png "$root/usr/share/icons/hicolor/128x128/apps/ru.luxbridge.Desktop.png"
install -Dm644 README.md "$root/usr/share/doc/luxbridge/README.md"
install -Dm644 README.ru.md "$root/usr/share/doc/luxbridge/README.ru.md"
install -Dm644 NOTICE "$root/usr/share/doc/luxbridge/NOTICE"

install -d "$root/usr/bin" "$root$unit_dir"
sed 's|"$HOME/.local/lib/luxbridge/gui.py"|/usr/lib/luxbridge/gui.py|' linux/luxbridge > "$root/usr/bin/luxbridge"
chmod 755 "$root/usr/bin/luxbridge"
sed 's|%h/.local/lib/luxbridge/daemon.py|/usr/lib/luxbridge/daemon.py|' linux/luxbridge.service > "$root$unit_dir/luxbridge.service"
