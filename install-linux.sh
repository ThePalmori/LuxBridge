#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
for executable in python3 ddcutil openssl ip qrencode systemctl; do
    command -v "$executable" >/dev/null || { printf 'Не найдено: %s\n' "$executable" >&2; exit 1; }
done
python3 -c 'import gi; gi.require_version("Gtk", "4.0"); gi.require_version("Adw", "1"); from gi.repository import Adw; assert Adw.get_major_version() > 1 or Adw.get_minor_version() >= 5'
install -Dm644 linux/daemon.py "$HOME/.local/lib/luxbridge/daemon.py"
install -Dm644 linux/gui.py "$HOME/.local/lib/luxbridge/gui.py"
install -Dm644 linux/luxbridge.service "${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/luxbridge.service"
install -Dm644 linux/ru.luxbridge.Desktop.desktop "${XDG_DATA_HOME:-$HOME/.local/share}/applications/ru.luxbridge.Desktop.desktop"
install -Dm644 linux/ru.luxbridge.Desktop.png "${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor/128x128/apps/ru.luxbridge.Desktop.png"
install -Dm755 linux/luxbridge "$HOME/.local/bin/luxbridge"
systemctl --user daemon-reload
systemctl --user enable luxbridge.service
systemctl --user restart luxbridge.service
