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

from daemon import ACCENT_CHOICES, SOCKET


# Background and standalone foreground in light and dark appearance.
ACCENT_COLORS = {
    "blue": (("#315FC1", "#244DA3"), ("#ACC7FF", "#ACC7FF")),
    "violet": (("#6747AD", "#55358E"), ("#D2BBFF", "#D2BBFF")),
    "teal": (("#006D74", "#005960"), ("#79D6DD", "#79D6DD")),
    "amber": (("#8A550E", "#754505"), ("#F2C079", "#F2C079")),
}
ACCENT_LABELS = {"blue": "Синий", "violet": "Фиолетовый", "teal": "Бирюзовый",
                 "amber": "Янтарный", "system": "Системный"}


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
        tune = Adw.ExpanderRow(title="Настройки автояркости")
        self.tune = tune
        self.group.add(tune)
        self.auto = Adw.SwitchRow(title="Учитывать освещённость")
        tune.add_row(self.auto)
        self.low, self.high = spin(), spin()
        for title, field in (("Минимальная яркость, %", self.low), ("Максимальная яркость, %", self.high)):
            row = Adw.ActionRow(title=title)
            field.set_valign(Gtk.Align.CENTER)
            row.add_suffix(field)
            row.set_activatable_widget(field)
            tune.add_row(row)
        row = Adw.ActionRow(title="Диапазон яркости")
        row.add_suffix(button("Сохранить", self.save))
        tune.add_row(row)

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
        cfg = display["settings"]
        automatic = auto and cfg["auto"]
        if error:
            status = error
        elif display.get("restoring"):
            status = "Восстанавливаем прежнюю яркость"
        elif current is None:
            status = "Ожидаем данные от монитора"
        elif automatic:
            status = f"Сейчас {current}% · управляет автояркость"
        else:
            status = f"Сейчас {current}% · ручное управление"
        self.brightness.set_subtitle(status)
        self.tune.set_subtitle(f'{cfg["min"]}–{cfg["max"]}% · {"вкл." if cfg["auto"] else "выкл."}')
        if cfg != self.config:
            self.config = cfg
            self.auto.set_active(cfg["auto"])
            self.low.set_value(cfg["min"])
            self.high.set_value(cfg["max"])
        eligible = not error and current is not None and not automatic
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
        self.accent = "blue"
        self.applied_accent = None
        self.accent_provider = Gtk.CssProvider()
        self.replacing = False
        self.paired = False
        self.window = None

    def do_activate(self):
        if self.window:
            self.window.present()
            return
        self.window = Adw.ApplicationWindow(application=self, title="LuxBridge", default_width=690, default_height=680)
        toolbar = Adw.ToolbarView()
        header = Adw.HeaderBar()

        self.pages = Adw.ViewStack()
        toolbar.set_content(self.pages)
        toolbar.add_top_bar(header)
        nav = Adw.ViewSwitcherBar(stack=self.pages, reveal=True)
        toolbar.add_bottom_bar(nav)
        self.overlay = Adw.ToastOverlay()
        self.overlay.set_child(toolbar)
        self.window.set_content(self.overlay)
        Gtk.StyleContext.add_provider_for_display(
            self.window.get_display(), self.accent_provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        self.get_style_manager().connect("notify::dark", self.apply_accent)
        self.apply_accent()

        overview = Adw.PreferencesPage()
        self.pages.add_titled_with_icon(overview, "overview", "Обзор", "view-grid-symbolic")
        light_group = Adw.PreferencesGroup()
        hero = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, halign=Gtk.Align.FILL)
        hero.add_css_class("card")
        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6,
                       margin_top=26, margin_bottom=26, margin_start=22, margin_end=22)
        hero.append(body)
        sun = Gtk.Image.new_from_icon_name("weather-clear-symbolic")
        sun.set_pixel_size(24)
        sun.add_css_class("accent")
        body.append(sun)
        self.lux = Gtk.Label(label="—")
        self.lux.add_css_class("title-1")
        body.append(self.lux)
        light_label = Gtk.Label(label="Освещённость комнаты")
        light_label.add_css_class("dim-label")
        body.append(light_label)
        light_group.add(hero)
        overview.add(light_group)

        controls = Adw.PreferencesGroup(title="Управление")
        self.mode = Adw.SwitchRow(title="Автояркость")
        self.mode.connect("notify::active", self.change_mode)
        controls.add(self.mode)
        self.phone = Adw.ActionRow(title="Телефон", subtitle="Подключаемся к службе…")
        self.connection_icon = Gtk.Image.new_from_icon_name("network-offline-symbolic")
        self.phone.add_prefix(self.connection_icon)
        self.pair = button("Заменить телефон", self.toggle_pairing)
        self.pair.set_visible(False)
        self.phone.add_suffix(self.pair)
        controls.add(self.phone)
        overview.add(controls)
        self.pairing = PairingPanel(self)
        overview.add(self.pairing.group)

        self.monitor_page = Adw.PreferencesPage()
        self.pages.add_titled_with_icon(self.monitor_page, "monitors", "Мониторы", "video-display-symbolic")
        monitor_tools = Adw.PreferencesGroup()
        self.monitor_info = Adw.ActionRow(title="Подключённые мониторы", subtitle="Проверяем подключение…")
        self.scan_button = button("Обновить список", self.scan)
        self.monitor_info.add_suffix(self.scan_button)
        monitor_tools.add(self.monitor_info)
        self.monitor_page.add(monitor_tools)

        preferences = Adw.PreferencesPage()
        self.pages.add_titled_with_icon(preferences, "settings", "Настройки", "preferences-system-symbolic")
        appearance = Adw.PreferencesGroup(title="Оформление")
        self.theme_row = Adw.ComboRow(title="Тема", model=Gtk.StringList.new(["Системная", "Светлая", "Тёмная"]))
        self.theme_row.connect("notify::selected", self.change_theme)
        appearance.add(self.theme_row)
        self.accent_row = Adw.ComboRow(title="Акцентный цвет", model=Gtk.StringList.new(
            [ACCENT_LABELS[key] for key in ACCENT_CHOICES]))
        self.accent_row.connect("notify::selected", self.change_accent)
        appearance.add(self.accent_row)
        preferences.add(appearance)
        connection = Adw.PreferencesGroup(title="Сопряжение")
        forget_row = Adw.ActionRow(title="Удалить сопряжение", subtitle="Для нового подключения понадобится QR-код")
        self.forget_button = button("Забыть телефон", self.forget)
        self.forget_button.add_css_class("destructive-action")
        forget_row.add_suffix(self.forget_button)
        connection.add(forget_row)
        preferences.add(connection)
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
                    self.connection_icon.set_from_icon_name("network-offline-symbolic")
                    self.mode.set_sensitive(False)
                    self.pair.set_sensitive(False)
                    self.theme_row.set_sensitive(False)
                    self.accent_row.set_sensitive(False)
                    self.scan_button.set_sensitive(False)
                    self.forget_button.set_sensitive(False)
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
        self.loading = True
        self.theme_row.set_selected(tuple(schemes).index(theme) if theme in schemes else 0)
        self.theme_row.set_sensitive(True)
        accent = data.get("accent", "blue")
        self.accent = accent if accent in ACCENT_CHOICES else "blue"
        self.accent_row.set_selected(ACCENT_CHOICES.index(self.accent))
        self.accent_row.set_sensitive(True)
        self.apply_accent()
        self.mode.set_sensitive(not self.mode_pending)
        self.pair.set_sensitive(True)
        self.scan_button.set_sensitive(True)
        if not self.mode_pending and data["mode_revision"] >= self.revision:
            self.revision = data["mode_revision"]
            self.mode.set_active(data["auto"])
        self.loading = False
        self.lux.set_text("—" if data["lux"] is None else f'{data["lux"]:g} лк')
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
        self.forget_button.set_sensitive(self.paired)
        self.connection_icon.set_from_icon_name(
            "network-wireless-signal-excellent-symbolic" if data["connected"] else "network-offline-symbolic")
        self.pair.set_label("Отмена" if self.replacing else "Заменить телефон")
        self.phone.set_subtitle(
            "Подключён по Wi-Fi" if data["connected"] else
            "Сопряжён · ожидание подключения" if self.paired else "Ожидаем сопряжение")
        self.pairing.render(not self.paired or self.replacing)
        live_ids = {display["id"] for display in data["displays"]}
        self.monitor_info.set_subtitle(f"Обнаружено: {len(live_ids)}" if live_ids else "Мониторы не обнаружены")
        for display_id in self.cards.keys() - live_ids:
            self.monitor_page.remove(self.cards.pop(display_id).group)
        for display in data["displays"]:
            card = self.cards.get(display["id"])
            if card is None:
                card = MonitorCard(self, display)
                self.cards[display["id"]] = card
                self.monitor_page.add(card.group)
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

    def change_theme(self, row, *_):
        if not self.loading:
            theme = ("system", "light", "dark")[row.get_selected()]
            self.call({"op": "theme", "theme": theme}, self.render)

    def change_accent(self, row, *_):
        if not self.loading:
            self.call({"op": "accent", "accent": ACCENT_CHOICES[row.get_selected()]}, self.render)

    def apply_accent(self, *_):
        dark = self.get_style_manager().get_dark()
        selection = (self.accent, dark)
        if selection == self.applied_accent:
            return

        css = ""
        if self.accent != "system":
            background, foreground = ACCENT_COLORS[self.accent][dark]
            on_accent = "#151923" if dark else "#ffffff"
            if Gtk.check_version(4, 16, 0) is None and (Adw.get_major_version(), Adw.get_minor_version()) >= (1, 6):
                css = (f":root {{ --accent-bg-color: {background}; --accent-color: {foreground}; "
                       f"--accent-fg-color: {on_accent}; }}")
            else:
                css = (f"@define-color accent_bg_color {background}; @define-color accent_color {foreground}; "
                       f"@define-color accent_fg_color {on_accent};")
        self.accent_provider.load_from_data(css.encode())
        self.applied_accent = selection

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
