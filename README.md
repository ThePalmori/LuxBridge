# LuxBridge

> I’m actively working on the next LuxBridge update.

[Русская инструкция](README.ru.md) · [Downloads](https://github.com/ThePalmori/LuxBridge/releases/latest)

Danation: https://www.donationalerts.com/r/thepalmori
For bag report: thepalmoribags@gmail.com

LuxBridge uses the ambient-light sensor of an Android phone to adjust external monitor brightness over your local Wi-Fi. The Linux service sends hardware brightness commands over DDC/CI. The GTK application shows the current light level, the phone connection, and per-monitor brightness controls.

## Install

Download the Android APK and the Linux package for your distribution from [GitHub Releases](https://github.com/ThePalmori/LuxBridge/releases/latest). Install the Linux package from its download directory.

| Distribution | Install |
| --- | --- |
| Debian 13 or Ubuntu 24.04 and newer | `sudo apt install ./luxbridge_1.5.0-1_all.deb` |
| Fedora | `sudo dnf install ./luxbridge-1.5.0-1.noarch.rpm` |
| Arch Linux and compatible distributions | `sudo pacman -U ./luxbridge-1.5.0-1-any.pkg.tar.zst` |

Start the service as your desktop user, then open **LuxBridge** from the application menu.

```sh
systemctl --user enable --now luxbridge.service
```

If you upgraded from the manual installer and want the packaged service to take over, move its custom unit aside, then reload systemd. Your settings and phone pairing are stored separately.

```sh
systemctl --user stop luxbridge.service
mv ~/.config/systemd/user/luxbridge.service ~/.config/systemd/user/luxbridge.service.manual
systemctl --user daemon-reload
systemctl --user reenable luxbridge.service
systemctl --user start luxbridge.service
```

A manual launcher at `~/.local/bin/luxbridge` may take precedence over the system package. You can launch the packaged UI explicitly with `/usr/bin/luxbridge`.

## Pair and use

1. Install `LuxBridge.apk` on the phone and connect both devices to the same Wi-Fi network.
2. Open LuxBridge on Linux. When no phone is paired, the QR code appears in the main window. Use **Replace phone** (Russian **Заменить телефон**) to create a code for another phone.
3. On Android open **Connection** (**Связь**) and tap **Scan QR code** (**Сканировать QR-код**). To paste a code from Linux, use **Enter code manually** (**Ввести код вручную**). Each code expires after three minutes.
4. Turn on automatic brightness and set the minimum and maximum for each display under **Monitors** (**Мониторы**) on Linux. Save each monitor’s settings. To set brightness manually, turn off automatic brightness globally or for that monitor.
5. Add the LuxBridge widget under **Settings** (**Настройки**) or from the home screen. Long-press it and use the launcher's resize handles. The compact layout toggles automatic brightness by tapping the whole tile. The wider layouts have a separate switch. Available sizes depend on the launcher grid.

On a narrow screen the app uses one column. A wide window, such as the inner display of a foldable, shows the light reading beside the brightness controls. The phone keeps its pairing when the layout changes. The current interface labels are in Russian.

Turning off automatic brightness restores each monitor’s brightness from before automatic adjustment. Losing the connection holds the last brightness. Automatic brightness resumes after reconnection only if it was left enabled. Pairing uses TLS with a certificate fingerprint in the QR code and a device-specific key.

Open **Settings** (**Настройки**) on either platform to choose the theme and accent color.

## Keep your pairing when updating or reinstalling

On Android, install an update over the existing app using an APK signed with the same key. The update preserves the paired computer and app settings.

Before uninstalling, open **Settings** and tap **Save backup** (**Сохранить копию**), choose a password of at least 12 characters, and save the encrypted `LuxBridge.lbx` file in Downloads. After reinstalling, tap **Restore from file** (**Восстановить из файла**), select that file and enter its password. This restores the computer, theme, accent color and screen-off option. For the connection to work, the original computer must still recognize that pairing. If the pairing was revoked or replaced on the computer, pair again.

On Linux, install the newer package over the old one and restart the user service.

```sh
systemctl --user daemon-reload
systemctl --user restart luxbridge.service
```

Keep the state directory `~/.local/state/luxbridge/` (or the equivalent under `XDG_STATE_HOME`). It holds the pairing, certificates, theme and monitor settings.

## Troubleshooting

- Run `ddcutil detect` as your desktop user. Enable DDC/CI in the monitor’s own menu if available. A direct video cable can help when an adapter forwards display identification but drops control commands.
- If the phone cannot reach the PC, check that the VPN allows a route to the PC's LAN address, that guest Wi-Fi is not isolating clients, and that the PC accepts inbound TCP `42861` from the home subnet. Keep the firewall rule scoped to that subnet and interface.
- If Android repeatedly suspends transmission, check the app’s background battery settings. LuxBridge offers a screen-off mode for non-wakeup sensors, which may increase battery use. After a reboot or force-stop on Android, open LuxBridge and tap **Connect** (**Подключиться**).
- Check the user service with `systemctl --user status luxbridge.service` and `journalctl --user -u luxbridge.service`.

## Build from source

Linux requires Python 3.10 or later, PyGObject, GTK 4, libadwaita 1.5 or later, ddcutil, OpenSSL, iproute2, qrencode and user systemd.

```sh
./install-linux.sh
python3 -m unittest discover -s tests -v
./packaging/build-linux.sh deb    # dpkg-deb
./packaging/build-linux.sh rpm    # rpmbuild
./packaging/build-linux.sh arch   # makepkg, fakeroot, zstd
```

Android requires JDK 21, Android SDK Platform 36, Build Tools 36.0.0, Python 3, OpenSSL and curl. Set `ANDROID_HOME` to the SDK directory, then run `./android/build.sh`. The script stores your signing key outside the checkout. Keep it for upgrades and share only the signed APK.

See [NOTICE](NOTICE) for third-party attribution and licensing status.
