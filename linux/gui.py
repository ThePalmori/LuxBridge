#!/usr/bin/env python3
import json
import socket
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, Gio, GLib, GObject, Gtk

from daemon import SOCKET


def request(message):
    with socket.socket(socket.AF_UNIX) as connection:
        connection.settimeout(12)
        connection.connect(str(SOCKET))
        connection.sendall(json.dumps(message).encode() + b"\n")
        with connection.makefile("rb") as stream:
            result = json.loads(stream.readline())
    if not result["ok"]:
        raise ValueError(result["error"])
    return result


def button(label, callback, suggested=False):
    control = Gtk.Button(label=label, valign=Gtk.Align.CENTER)
    control.connect("clicked", callback)
    if suggested:
        control.add_css_class("suggested-action")
    return control


def spin():
    return Gtk.SpinButton.new_with_range(0, 100, 1)


class MonitorCard:
    def __init__(self, app, display):
        self.app, self.id = app, display["id"]
        self.config = None
        self.group = Adw.PreferencesGroup(title=display["name"])
        self.brightness = Adw.ActionRow(title="Аппаратная яркость")
        self.slider = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, 0, 100, 1)
        self.slider.set_size_request(132, -1)
        self.slider.set_valign(Gtk.Align.CENTER)
        self.slider.set_draw_value(True)
        self.slider.set_digits(0)
        self.slider.connect("value-changed", self.slider_changed)
        self.edited = False
        self.loading = False
        self.apply = button("Применить", self.set_brightness)
        self.brightness.add_suffix(self.slider)
        self.brightness.add_suffix(self.apply)
        self.group.add(self.brightness)
        self.auto = Adw.SwitchRow(title="Учитывать освещённость")
        self.group.add(self.auto)
        self.low, self.high = spin(), spin()
        for title, field in (("Минимальная яркость, %", self.low), ("Максимальная яркость, %", self.high)):
            row = Adw.ActionRow(title=title)
            field.set_valign(Gtk.Align.CENTER)
            row.add_suffix(field)
            row.set_activatable_widget(field)
            self.group.add(row)
        row = Adw.ActionRow(title="Диапазон автояркости")
        row.add_suffix(button("Сохранить", self.save))
        self.group.add(row)

    def slider_changed(self, *_):
        if not self.loading:
            self.edited = True

    def set_brightness(self, *_):
        value = round(self.slider.get_value())

        def completed(data):
            self.edited = False
            self.app.render(data)
        self.app.call({"op": "brightness", "id": self.id, "value": value}, completed)

    def save(self, *_):
        self.app.call({"op": "settings", "id": self.id, "min": self.low.get_value_as_int(),
                       "max": self.high.get_value_as_int(), "auto": self.auto.get_active()},
                      lambda data: (self.app.render(data), self.app.toast("Настройки сохранены")))

    def render(self, display, auto):
        self.group.set_description(display["connector"])
        current = display["brightness"]
        error = display["error"]
        self.brightness.set_subtitle(error or ("Восстанавливаем прежнюю яркость"
                                               if display.get("restoring") else f"Сейчас {current}%"))
        cfg = display["settings"]
        if cfg != self.config:
            self.config = cfg
            self.auto.set_active(cfg["auto"])
            self.low.set_value(cfg["min"])
            self.high.set_value(cfg["max"])
        eligible = not error and current is not None and not (auto and cfg["auto"])
        self.slider.set_sensitive(eligible)
        self.apply.set_sensitive(eligible)
        if current is not None and (not self.edited or not eligible):
            self.loading = True
            self.slider.set_value(current)
            self.loading = False
            self.edited = False


class PairingPanel:
    def __init__(self, app):
        self.app = app
        self.generation = 0
        self.busy = False
        self.refresh_at = 0
        self.code = ""
        self.group = Adw.PreferencesGroup(title="Подключите телефон", visible=False)
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10, halign=Gtk.Align.CENTER)
        self.group.add(box)
        self.info = Gtk.Label(wrap=True, justify=Gtk.Justification.CENTER, max_width_chars=43)
        box.append(self.info)
        self.qr = Gtk.Picture(content_fit=Gtk.ContentFit.CONTAIN, can_shrink=False)
        self.qr.set_size_request(246, 246)
        box.append(self.qr)
        self.choice = Gtk.DropDown()
        self.choice.set_tooltip_text("IP-адрес компьютера")
        self.choice.connect("notify::selected", self.address_changed)
        box.append(self.choice)
        actions = Gtk.Box(spacing=8, halign=Gtk.Align.CENTER)
        box.append(actions)
        self.copy = button("Скопировать код", self.copy_code)
        actions.append(self.copy)
        actions.append(button("Обновить QR-код", lambda _: self.refresh(self.selected_address())))

    def selected_address(self):
        selected = self.choice.get_selected_item()
        return selected.get_string() if selected is not None else None

    def address_changed(self, *_):
        if not self.busy and self.group.get_visible():
            self.refresh(self.selected_address())

    def copy_code(self, *_):
        if self.code:
            self.group.get_clipboard().set(GObject.Value(str, self.code))

    def render(self, visible):
        was_visible = self.group.get_visible()
        self.group.set_visible(visible)
        if not visible and was_visible:
            self.generation += 1
            self.refresh_at = 0
            self.busy = False
            self.code = ""
            self.qr.set_paintable(None)
            self.choice.set_model(None)
        if visible and not self.busy and time.monotonic() >= self.refresh_at:
            self.refresh(self.selected_address())

    def refresh(self, address=None):
        if self.busy:
            return
        self.busy = True
        generation = self.generation
        self.code = ""
        self.copy.set_sensitive(False)
        self.choice.set_sensitive(False)
        self.qr.set_paintable(None)
        self.info.set_text("Подготавливаем QR-код…")

        def failed(message):
            if generation != self.generation:
                return
            self.choice.set_model(None)
            self.busy = False
            self.refresh_at = time.monotonic() + 10
            self.info.set_text(message)

        def complete(data):
            if generation != self.generation:
                return
            try:
                image = subprocess.run(["qrencode", "-s", "5", "-o", "-"], input=data["code"].encode(),
                                       check=True, capture_output=True)
                self.qr.set_paintable(Gdk.Texture.new_from_bytes(GLib.Bytes.new(image.stdout)))
            except (OSError, subprocess.CalledProcessError, GLib.Error):
                failed("Не удалось создать QR-код. Проверьте, установлен ли qrencode.")
                return
            self.code = data["code"]
            self.choice.set_model(Gtk.StringList.new(data["addresses"]))
            self.choice.set_selected(data["addresses"].index(data["address"]))
            self.choice.set_sensitive(len(data["addresses"]) > 1)
            self.copy.set_sensitive(True)
            self.info.set_text("В LuxBridge на телефоне нажмите «Сканировать QR-код». Телефон и компьютер должны быть в одной сети.")
            self.refresh_at = time.monotonic() + data["ttl"]
            self.busy = False

        self.app.call({"op": "pair_code", "address": address}, complete, failed=failed)


class App(Adw.Application):
    def __init__(self):
        super().__init__(application_id="ru.luxbridge.Desktop")
        self.pool = ThreadPoolExecutor(max_workers=1)
        self.cards = {}
        self.busy = False
        self.loading = False
        self.mode_pending = False
        self.revision = -1
        self.pairing_revision = None
        self.replacing = False
        self.paired = False
        self.window = None

    def do_activate(self):
        if self.window:
            self.window.present()
            return
        self.window = Adw.ApplicationWindow(application=self, title="LuxBridge", default_width=630, default_height=740)
        toolbar = Adw.ToolbarView()
        header = Adw.HeaderBar()
        menu = Gio.Menu()
        menu.append("Проверить мониторы", "app.scan")
        menu.append("Забыть телефон", "app.forget")
        themes = Gio.Menu()
        for key, label in (("system", "Системная"), ("light", "Светлая"), ("dark", "Тёмная")):
            item = Gio.MenuItem.new(label, None)
            item.set_action_and_target_value("app.theme", GLib.Variant.new_string(key))
            themes.append_item(item)
        menu.append_submenu("Тема", themes)
        self.theme_action = Gio.SimpleAction.new_stateful(
            "theme", GLib.VariantType.new("s"), GLib.Variant.new_string("system"))
        self.theme_action.connect("activate", self.change_theme)
        self.add_action(self.theme_action)
        for name, callback in (("scan", self.scan), ("forget", self.forget)):
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", callback)
            self.add_action(action)
        header.pack_end(Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu))
        toolbar.add_top_bar(header)
        self.overlay = Adw.ToastOverlay()
        self.overlay.set_child(toolbar)
        self.window.set_content(self.overlay)
        self.page = Adw.PreferencesPage()
        toolbar.set_content(self.page)
        general = Adw.PreferencesGroup(title="Освещение")
        self.mode = Adw.SwitchRow(title="Автояркость")
        self.mode.connect("notify::active", self.change_mode)
        general.add(self.mode)
        self.lux = Adw.ActionRow(title="Освещённость комнаты", subtitle="—")
        general.add(self.lux)
        self.phone = Adw.ActionRow(title="Телефон", subtitle="Подключение к службе…")
        self.pair = button("Заменить телефон", self.toggle_pairing)
        self.pair.set_visible(False)
        self.phone.add_suffix(self.pair)
        general.add(self.phone)
        self.page.add(general)
        self.pairing = PairingPanel(self)
        self.page.add(self.pairing.group)
        self.window.present()
        self.periodic()
        GLib.timeout_add_seconds(2, self.periodic)

    def periodic(self):
        if not self.busy:
            self.busy = True
            self.call({"op": "status"}, self.render, quiet=True)
        return GLib.SOURCE_CONTINUE

    def call(self, message, done=None, quiet=False, failed=None):
        future = self.pool.submit(request, message)

        def deliver():
            if quiet:
                self.busy = False
            try:
                data = future.result()
            except (OSError, ValueError) as error:
                if quiet:
                    self.phone.set_subtitle("Служба недоступна")
                    self.mode.set_sensitive(False)
                    self.pair.set_sensitive(False)
                elif failed is None:
                    self.toast(str(error))
                if failed:
                    failed(str(error) or "Служба недоступна")
            else:
                if done:
                    done(data)
            return GLib.SOURCE_REMOVE
        future.add_done_callback(lambda _: GLib.idle_add(deliver))

    def toast(self, message):
        self.overlay.add_toast(Adw.Toast.new(message))

    def render(self, data):
        theme = data.get("theme", "system")
        schemes = {"system": Adw.ColorScheme.DEFAULT, "light": Adw.ColorScheme.FORCE_LIGHT,
                   "dark": Adw.ColorScheme.FORCE_DARK}
        self.get_style_manager().set_color_scheme(schemes.get(theme, Adw.ColorScheme.DEFAULT))
        self.theme_action.set_state(GLib.Variant.new_string(theme))
        self.loading = True
        self.mode.set_sensitive(True)
        self.pair.set_sensitive(True)
        if not self.mode_pending and data["mode_revision"] >= self.revision:
            self.revision = data["mode_revision"]
            self.mode.set_active(data["auto"])
        self.loading = False
        self.lux.set_subtitle("—" if data["lux"] is None else f'{data["lux"]:g} лк')
        self.mode.set_subtitle(
            "Регулировка активна" if data["active"] else
            "Пауза · ожидание показаний датчика" if data["auto"] else
            "Восстанавливаем прежнюю яркость" if data.get("restoring") else "Ручной режим")
        self.paired = data["paired"]
        pairing_revision = data["pairing_revision"]
        if self.paired and self.pairing_revision is not None and pairing_revision != self.pairing_revision:
            self.replacing = False
            self.toast("Телефон сопряжён")
        self.pairing_revision = pairing_revision
        self.pair.set_visible(self.paired)
        self.pair.set_label("Отмена" if self.replacing else "Заменить телефон")
        self.phone.set_subtitle(
            "Подключён по Wi-Fi" if data["connected"] else
            "Сопряжён · ожидание подключения" if self.paired else "Ожидаем сопряжение")
        self.pairing.render(not self.paired or self.replacing)
        live_ids = {display["id"] for display in data["displays"]}
        for display_id in self.cards.keys() - live_ids:
            self.page.remove(self.cards.pop(display_id).group)
        for display in data["displays"]:
            card = self.cards.get(display["id"])
            if card is None:
                card = MonitorCard(self, display)
                self.cards[display["id"]] = card
                self.page.add(card.group)
            card.render(display, data["auto"])

    def change_mode(self, *_):
        if not self.loading:
            self.mode_pending = True
            self.mode.set_sensitive(False)

            def complete(data=None):
                self.mode_pending = False
                if data:
                    self.render(data)
                else:
                    self.periodic()
            self.call({"op": "mode", "auto": self.mode.get_active()}, complete, failed=lambda _: complete())

    def change_theme(self, _, value):
        self.call({"op": "theme", "theme": value.get_string()}, self.render)

    def scan(self, *_):
        self.call({"op": "scan"}, lambda _: self.toast("Проверяем DDC/CI"))

    def forget(self, *_):
        dialog = Adw.AlertDialog(heading="Забыть телефон?", body="Для повторного подключения понадобится новый QR-код.")
        dialog.add_response("cancel", "Отмена")
        dialog.add_response("forget", "Забыть")
        dialog.set_response_appearance("forget", Adw.ResponseAppearance.DESTRUCTIVE)
        dialog.connect("response", lambda _, response: self.call({"op": "forget"}, self.render)
                       if response == "forget" else None)
        dialog.present(self.window)

    def toggle_pairing(self, *_):
        self.replacing = not self.replacing
        self.pair.set_label("Отмена" if self.replacing else "Заменить телефон")
        self.pairing.render(self.replacing)


if __name__ == "__main__":
    App().run()
