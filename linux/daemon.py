#!/usr/bin/env python3
import argparse
import asyncio
import hmac
import ipaddress
import json
import logging
import math
import os
import secrets
import socket
import ssl
import subprocess
import time
from collections import Counter, deque
from contextlib import suppress
from dataclasses import asdict, dataclass
from hashlib import sha256
from pathlib import Path
from statistics import median

APP = "luxbridge"
ACCENT_CHOICES = ("blue", "violet", "teal", "amber", "system")
PORT = 42861
LEASE = 28
PAIR_TTL = 180
LAN = tuple(map(ipaddress.ip_network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16")))
RUNTIME = Path(os.environ.get("XDG_RUNTIME_DIR", "/run/user/" + str(os.getuid()))) / APP
STATE = Path(os.environ.get("XDG_STATE_HOME", str(Path.home() / ".local/state"))) / APP
SOCKET = RUNTIME / "control.sock"


def elapsed():
    # Count time spent asleep as well, so readings expire across PC suspend.
    return time.clock_gettime(time.CLOCK_BOOTTIME)


def read_json(path):
    try:
        return json.loads(path.read_text())
    except FileNotFoundError:
        return {}


def store_json(path, value):
    tmp = path.with_suffix(".tmp")
    with tmp.open("w") as stream:
        json.dump(value, stream, ensure_ascii=False, indent=2)
        stream.flush()
        os.fsync(stream.fileno())
    tmp.replace(path)


def lan_address(address):
    ip = ipaddress.ip_address(address)
    return ip.is_loopback or any(ip in network for network in LAN)


def addresses():
    result = subprocess.run(["ip", "-j", "-d", "-4", "addr", "show", "up"],
                            capture_output=True, text=True, check=True)
    interfaces = [interface for interface in json.loads(result.stdout)
                  if interface.get("link_type") == "ether"
                  and interface.get("linkinfo", {}).get("info_kind") not in {"tun", "veth"}]

    def wifi_first(interface):
        path = Path("/sys/class/net") / interface["ifname"]
        return not ((path / "wireless").exists() or (path / "phy80211").exists())

    return [address["local"] for interface in sorted(interfaces, key=wifi_first)
            for address in interface.get("addr_info", [])
            if address["scope"] == "global" and lan_address(address["local"])]


def tls_context(state):
    cert = state / "server.pem"
    key = state / "server-key.pem"
    if not cert.exists() or not key.exists():
        subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256",
                        "-noenc", "-days", "3650", "-subj", "/CN=LuxBridge", "-keyout", key,
                        "-out", cert], check=True, capture_output=True)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(cert, key)
    return context, sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).hexdigest()


def percentage(value):
    if type(value) is not int or not 0 <= value <= 100:
        raise ValueError("Укажите целое значение от 0 до 100")
    return value


def authentic(candidate, secret):
    return isinstance(candidate, str) and bool(secret) and hmac.compare_digest(candidate.encode(), secret.encode())


class Light:
    def __init__(self):
        self.reset()

    def reset(self):
        self.samples = deque(maxlen=3)
        self.filtered = None
        self.updated = None

    def add(self, lux, now):
        self.samples.append((now, math.log1p(lux)))
        while self.samples[0][0] < now - 22:
            self.samples.popleft()
        # Wait for enough samples to reject one isolated spike, including at startup.
        if len(self.samples) < 3:
            return
        value = median(value for _, value in self.samples)
        if self.filtered is None:
            self.filtered = value
        else:
            self.filtered += (1 - math.exp(-(now - self.updated) / 1.5)) * (value - self.filtered)
        self.updated = now

    def target(self, low, high, phone=None):
        fraction = max(0, min(1, (self.filtered - math.log1p(2)) /
                             (math.log1p(220) - math.log1p(2))))
        target = round(low + fraction * (high - low))
        return target if phone is None else min(high, max(target, round(phone * 0.85)))


@dataclass
class Display:
    id: str
    name: str
    connector: str
    edid: str
    present: bool = True
    ambiguous: bool = False
    raw: int | None = None
    maximum: int | None = None
    error: str = "Проверка DDC/CI…"
    probe_at: float = 0

    @property
    def brightness(self):
        return None if self.raw is None else round(100 * self.raw / self.maximum)


def detect():
    found = []
    for link in sorted(Path("/sys/class/drm").glob("card*-*")):
        try:
            if (link / "status").read_text().strip() != "connected":
                continue
            edid = (link / "edid").read_bytes()[:128]
        except OSError:
            continue
        if len(edid) != 128 or edid[:8] != bytes.fromhex("00ffffffffffff00"):
            continue
        name = next((edid[i + 5:i + 18].decode("ascii", "replace").strip()
                     for i in range(54, 126, 18) if edid[i:i + 5] == b"\0\0\0\xfc\0"), link.name)
        found.append(Display(sha256(edid).hexdigest(), name, link.name, edid.hex()))
    counts = Counter(d.id for d in found)
    unique = {}
    for display in found:
        if counts[display.id] > 1:
            display.ambiguous = True
            display.error = "Совпадающие EDID · управление приостановлено"
            if display.id in unique:
                unique[display.id].connector += ", " + display.connector
                continue
        unique[display.id] = display
    return unique


async def ddc(display, *args):
    proc = await asyncio.create_subprocess_exec("ddcutil", "--edid", display.edid, *args,
                                                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE,
                                                env={**os.environ, "LC_ALL": "C"})
    try:
        out, err = await asyncio.wait_for(proc.communicate(), 6)
    except (TimeoutError, asyncio.CancelledError):
        with suppress(ProcessLookupError):
            proc.kill()
        await proc.communicate()
        raise
    if proc.returncode:
        logging.info("%s: ddcutil %s: %s", display.name, args[0], (out + err).decode(errors="replace").strip())
        raise OSError("Нет ответа по DDC/CI через текущее подключение")
    return out.decode()


async def probe(display):
    line = next((line.split() for line in (await ddc(display, "getvcp", "10", "--terse")).splitlines()
                 if line.startswith("VCP 10 C ")), [])
    if len(line) != 5:
        raise OSError("Монитор не вернул значение VCP 0x10")
    current, maximum = map(int, line[3:])
    if not 0 <= current <= maximum or maximum <= 0:
        raise OSError("Монитор вернул некорректное значение VCP 0x10")
    display.raw, display.maximum, display.error = current, maximum, ""


async def write_raw(display, raw):
    if display.raw != raw:
        await ddc(display, "setvcp", "10", str(raw))
        display.raw = raw


async def receive(reader):
    data = await asyncio.wait_for(reader.readline(), 35)
    if not data:
        raise EOFError()
    message = json.loads(data)
    if not isinstance(message, dict):
        raise ValueError("Ожидался JSON-объект")
    return message


async def send(writer, message):
    writer.write(json.dumps(message, ensure_ascii=False, allow_nan=False).encode() + b"\n")
    await asyncio.wait_for(writer.drain(), 4)


class Controller:
    def __init__(self, state, fingerprint, port):
        self.file = state / "settings.json"
        self.config = read_json(self.file)
        self.config.setdefault("displays", {})
        self.config.setdefault("auto", False)
        self.manual_levels = self.config.setdefault("manual_levels", {})
        self.fingerprint, self.port = fingerprint, port
        self.displays = {}
        self.workers = {}
        self.locks = {}
        self.light = Light()
        self.link_at = self.lux_at = float("-inf")
        self.lux = None
        self.phone_brightness = None
        self.code = None
        self.expires = 0
        self.scan = asyncio.Event()
        self.reset_at = 0
        self.client = None
        self.client_lock = asyncio.Lock()

    def save(self):
        store_json(self.file, self.config)

    def live(self):
        return elapsed() - self.link_at < LEASE

    def fresh(self):
        return self.live() and elapsed() - self.lux_at < LEASE

    def auto_active(self):
        return self.config["auto"] and self.fresh() and self.light.filtered is not None

    def settings(self, display_id):
        return self.config["displays"].get(display_id, {"min": 15, "max": 85, "auto": True})

    def status(self, desktop=False):
        reply = {"ok": True, "auto": self.config["auto"], "connected": self.live(),
                 "active": self.auto_active(), "lux": self.lux if self.fresh() else None}
        if desktop:
            reply["theme"] = self.config.get("theme", "system")
            reply["accent"] = self.config.get("accent", "blue")
            reply["restoring"] = any(level["restore"] for level in self.manual_levels.values())
            reply["paired"] = bool(self.config.get("device_key"))
            reply["pairing_revision"] = self.config.get("pairing_revision", 0)
            reply["mode_revision"] = self.config.get("mode_revision", 0)
            reply["displays"] = [
                {**{key: value for key, value in asdict(display).items()
                    if key not in {"edid", "probe_at", "raw", "maximum"}},
                 "brightness": display.brightness, "settings": self.settings(display.id),
                 "restoring": self.manual_levels.get(display.id, {}).get("restore", False)}
                for display in self.displays.values() if display.present
            ]
        return reply

    def reset_link(self):
        self.link_at = self.lux_at = float("-inf")
        self.lux = None
        self.phone_brightness = None
        self.light.reset()

    def sample(self, value, phone_brightness=None):
        was_fresh = self.fresh()
        self.link_at = elapsed()
        if value is None:
            self.lux_at = float("-inf")
            self.lux = None
            self.phone_brightness = None
            self.light.reset()
            return
        if type(value) not in {int, float} or not 0 <= value <= 1_000_000:
            raise ValueError("Некорректное значение освещённости")
        if not was_fresh:
            self.light.reset()
        self.lux_at = self.link_at
        self.lux = value
        self.light.add(value, self.link_at)
        self.phone_brightness = (phone_brightness if type(phone_brightness) is int
                                 and 0 <= phone_brightness <= 100 else None)

    async def mode(self, enabled):
        if type(enabled) is not bool:
            raise ValueError("Некорректный режим")
        if self.config["auto"] != enabled:
            self.config["auto"] = enabled
            self.config["mode_revision"] = self.config.get("mode_revision", 0) + 1
            if not enabled:
                for level in self.manual_levels.values():
                    level["restore"] = True
                for display_id in self.manual_levels.keys() & self.displays.keys():
                    self.displays[display_id].probe_at = 0
            self.save()

    async def update_brightness(self, display, now):
        probed = now >= display.probe_at
        if probed:
            await probe(display)
            display.probe_at = elapsed() + 35
        if display.error:
            return
        cfg = self.settings(display.id)
        level = self.manual_levels.get(display.id)
        if level and level["restore"]:
            await write_raw(display, round(display.maximum * level["raw"] / level["maximum"]))
            del self.manual_levels[display.id]
            self.save()
            return
        if not (self.config["auto"] and cfg["auto"]):
            return
        if level is None:
            if not probed:
                await probe(display)
                if not self.config["auto"]:
                    return
            self.manual_levels[display.id] = {"raw": display.raw, "maximum": display.maximum, "restore": False}
            self.save()

        if not self.auto_active():
            return
        target = self.light.target(cfg["min"], cfg["max"], self.phone_brightness)
        delta = target - display.brightness
        if abs(delta) >= 2 or (delta and target in {cfg["min"], cfg["max"]}):
            target_raw = round(display.maximum * target / 100)
            step = max(1, round(display.maximum * 0.15))
            raw_delta = target_raw - display.raw
            await write_raw(display, display.raw + max(-step, min(step, raw_delta)))

    async def discover(self):
        while True:
            self.scan.clear()
            detected = detect()
            for display_id, display in self.displays.items():
                present = display_id in detected
                if present and not display.present:
                    display.probe_at = 0
                display.present = present
            for display_id, detected_display in detected.items():
                display = self.displays.get(display_id)
                if display is None or (display.connector, display.ambiguous) != (
                        detected_display.connector, detected_display.ambiguous):
                    if display_id in self.workers:
                        self.workers[display_id].cancel()
                        await asyncio.gather(self.workers[display_id], return_exceptions=True)
                    self.displays[display_id] = detected_display
                    self.locks[display_id] = asyncio.Lock()
                    self.workers[display_id] = asyncio.create_task(self.monitor(detected_display))
            with suppress(TimeoutError):
                await asyncio.wait_for(self.scan.wait(), 8)

    async def monitor(self, display):
        while True:
            await asyncio.sleep(1)
            if not display.present or display.ambiguous:
                continue
            now = elapsed()
            async with self.locks[display.id]:
                try:
                    await self.update_brightness(display, now)
                except (OSError, TimeoutError, ValueError) as error:
                    self.ddc_error(display, error)

    def ddc_error(self, display, error):
        display.error = str(error) or "Монитор не ответил на команду DDC/CI"
        display.probe_at = elapsed() + 120

    async def desktop(self, request):
        action = request.get("op")
        if action == "status":
            return self.status(True)
        if action == "mode":
            await self.mode(request.get("auto"))
        elif action == "theme":
            theme = request.get("theme")
            if theme not in ("system", "light", "dark"):
                raise ValueError("Некорректная тема")
            self.config["theme"] = theme
            self.save()
        elif action == "accent":
            accent = request.get("accent")
            if accent not in ACCENT_CHOICES:
                raise ValueError("Некорректный акцентный цвет")
            self.config["accent"] = accent
            self.save()
        elif action == "scan":
            for display in self.displays.values():
                display.probe_at = 0
            self.scan.set()
        elif action == "pair_code":
            available = addresses()
            if not available:
                raise ValueError("Компьютер пока не получил адрес локальной сети")
            address = request.get("address") or available[0]
            if address not in available:
                raise ValueError("Этот адрес компьютера больше не доступен")
            host = socket.gethostname().split(".")[0]
            self.code = secrets.token_urlsafe(18)
            self.expires = elapsed() + PAIR_TTL
            return {"ok": True, "code": f"LB1|{address}|{self.port}|{self.fingerprint}|{self.code}|{host}.local",
                    "addresses": available, "address": address, "ttl": PAIR_TTL}
        elif action == "forget":
            self.code = None
            self.config.pop("device_key", None)
            self.save()
            if self.client:
                self.client.close()
                self.client = None
            self.reset_link()
        elif action in {"settings", "brightness"}:
            display = self.displays.get(request.get("id"))
            if display is None or not display.present:
                raise ValueError("Монитор отключён")
            if action == "settings":
                low, high = percentage(request.get("min")), percentage(request.get("max"))
                auto = request.get("auto")
                if low > high or type(auto) is not bool:
                    raise ValueError("Минимум должен быть не выше максимума")
                async with self.locks[display.id]:
                    self.config["displays"][display.id] = {"min": low, "max": high, "auto": auto}
                    if not auto and display.id in self.manual_levels:
                        self.manual_levels[display.id]["restore"] = True
                        display.probe_at = 0
                    self.save()
            else:
                value = percentage(request.get("value"))
                async with self.locks[display.id]:
                    if self.config["auto"] and self.settings(display.id)["auto"]:
                        raise ValueError("Выключите автояркость для этого монитора")
                    if display.error or display.ambiguous:
                        raise ValueError(display.error)
                    try:
                        await write_raw(display, round(display.maximum * value / 100))
                        if self.manual_levels.pop(display.id, None) is not None:
                            self.save()
                    except (OSError, TimeoutError) as error:
                        self.ddc_error(display, error)
                        raise ValueError(display.error) from error
        else:
            raise ValueError("Неизвестная команда")
        return self.status(True)

    async def local(self, reader, writer):
        try:
            await send(writer, await self.desktop(await receive(reader)))
        except (ValueError, TypeError, OSError, EOFError, TimeoutError) as error:
            with suppress(OSError, TimeoutError):
                await send(writer, {"ok": False, "error": str(error)})
        finally:
            writer.close()

    async def remote(self, reader, writer):
        try:
            if not lan_address(writer.get_extra_info("peername")[0]):
                return
            auth = await asyncio.wait_for(receive(reader), 6)
            if auth.get("op") == "pair" and elapsed() < self.expires and authentic(auth.get("code"), self.code):
                self.code = None
                self.config["device_key"] = secrets.token_urlsafe(32)
                self.config["pairing_revision"] = self.config.get("pairing_revision", 0) + 1
                self.save()
                if self.client:
                    self.client.close()
                    self.client = None
                self.reset_link()
                await send(writer, {"ok": True, "key": self.config["device_key"]})
                return
            if auth.get("op") != "hello" or not authentic(auth.get("key"), self.config.get("device_key")):
                await send(writer, {"ok": False, "error": "Требуется сопряжение"})
                return
            async with self.client_lock:
                if self.client:
                    self.client.close()
                self.client = writer
                self.reset_link()
                self.link_at = elapsed()
            await send(writer, self.phone_status())
            while self.client is writer:
                request = await receive(reader)
                async with self.client_lock:
                    if self.client is not writer:
                        break
                    if request.get("op") == "sample":
                        self.sample(request.get("lux"), request.get("screen_brightness"))
                    elif request.get("op") == "mode":
                        if request.get("revision") == self.config.get("mode_revision", 0):
                            await self.mode(request.get("auto"))
                    else:
                        raise ValueError("Неизвестная команда")
                    await send(writer, self.phone_status())
        except (OSError, ValueError, EOFError, TimeoutError):
            pass
        finally:
            if self.client is writer:
                self.client = None
                self.reset_link()
            writer.close()

    def phone_status(self):
        return {**self.status(), "revision": self.config.get("mode_revision", 0)}


async def run(state, runtime, host, port):
    state.mkdir(parents=True, exist_ok=True, mode=0o700)
    runtime.mkdir(parents=True, exist_ok=True, mode=0o700)
    path = runtime / "control.sock"
    ssl_context, fingerprint = tls_context(state)
    controller = Controller(state, fingerprint, port)
    remote = await asyncio.start_server(controller.remote, host, port, ssl=ssl_context,
                                        ssl_handshake_timeout=5, ssl_shutdown_timeout=1, limit=2048)
    path.unlink(missing_ok=True)
    local = await asyncio.start_unix_server(controller.local, path=path, limit=2048)
    logging.info("LuxBridge слушает TCP %s:%s и %s", host, port, path)
    async with local, remote:
        await controller.discover()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--state", type=Path, default=STATE)
    parser.add_argument("--runtime", type=Path, default=RUNTIME)
    parser.add_argument("--listen", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=PORT)
    args = parser.parse_args()
    os.umask(0o077)
    logging.basicConfig(level=logging.INFO)
    asyncio.run(run(args.state, args.runtime, args.listen, args.port))
