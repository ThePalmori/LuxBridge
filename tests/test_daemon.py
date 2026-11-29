import asyncio
import json
import os
import ssl
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "linux"))
import daemon


class LightTest(unittest.TestCase):
    def test_median_ignores_single_spike_and_tracks_a_sustained_change(self):
        light = daemon.Light()
        light.add(20, 0)
        light.add(15000, 9)
        self.assertIsNone(light.filtered)
        light.add(20, 18)
        dim = light.target(10, 90)
        for now in (27, 36, 45):
            light.add(20, now)
        self.assertEqual(light.target(10, 90), dim)
        for now in range(54, 145, 9):
            light.add(650, now)
        self.assertGreaterEqual(light.target(10, 90), 88)

    def test_hardware_identifiers_are_independent_of_connector_name(self):
        for display_id, display in daemon.detect().items():
            self.assertEqual(display_id, daemon.sha256(bytes.fromhex(display.edid)).hexdigest())


class AddressTest(unittest.TestCase):
    def test_pairing_uses_lan_addresses_and_omits_tunnel_interfaces(self):
        interfaces = [
            {"ifname": "tun0", "link_type": "none", "addr_info": [{"scope": "global", "local": "172.19.0.1"}]},
            {"ifname": "tap0", "link_type": "ether", "linkinfo": {"info_kind": "tun"},
             "addr_info": [{"scope": "global", "local": "172.20.0.1"}]},
            {"ifname": "eth0", "link_type": "ether", "addr_info": [{"scope": "global", "local": "192.168.0.10"}]},
        ]
        with patch.object(daemon.subprocess, "run") as run:
            run.return_value.stdout = json.dumps(interfaces)
            self.assertEqual(daemon.addresses(), ["192.168.0.10"])


class ProtocolTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name)
        tls, pin = daemon.tls_context(self.path)
        self.controller = daemon.Controller(self.path, pin, 0)
        self.server = await asyncio.start_server(self.controller.remote, "127.0.0.1", 0, ssl=tls, limit=2048)
        self.addAsyncCleanup(self.stop)
        self.client_tls = ssl.create_default_context(cafile=self.path / "server.pem")
        self.client_tls.check_hostname = False
        self.port = self.server.sockets[0].getsockname()[1]

    async def stop(self):
        self.server.close()
        await self.server.wait_closed()

    async def connect(self):
        reader, writer = await asyncio.open_connection("127.0.0.1", self.port, ssl=self.client_tls)
        self.addAsyncCleanup(self.close, writer)
        return reader, writer

    async def close(self, writer):
        writer.close()
        await writer.wait_closed()

    async def exchange(self, connection, data):
        reader, writer = connection
        await daemon.send(writer, data)
        return await daemon.receive(reader)

    async def test_pairing_reconnect_pause_and_manual_override(self):
        with patch.object(daemon, "addresses", return_value=["192.168.1.1"]):
            pairing = await self.controller.desktop({"op": "pair_code"})
        code = pairing["code"].split("|")[4]
        for invalid in ({"op": "mode", "auto": True}, {"op": "hello", "key": "incorrect"},
                        {"op": "pair", "code": "incorrect"}):
            self.assertFalse((await self.exchange(await self.connect(), invalid))["ok"])

        paired = await self.exchange(await self.connect(), {"op": "pair", "code": code})
        key = paired["key"]
        self.assertEqual(self.controller.status(True)["pairing_revision"], 1)
        self.assertFalse((await self.exchange(await self.connect(), {"op": "pair", "code": code}))["ok"])
        phone = await self.connect()
        self.assertTrue((await self.exchange(phone, {"op": "hello", "key": key}))["connected"])
        stale_revision = self.controller.phone_status()["revision"]
        await self.controller.mode(True)
        for _ in range(3):
            result = await self.exchange(phone, {"op": "sample", "lux": 24})
        self.assertTrue(result["active"])
        with patch.object(daemon, "elapsed", return_value=daemon.elapsed() + daemon.LEASE + 1):
            self.assertFalse(self.controller.status()["active"])
        await self.close(phone[1])
        await asyncio.sleep(0.1)
        self.assertFalse(self.controller.status()["active"])
        self.assertTrue(self.controller.status()["auto"])

        phone = await self.connect()
        await self.exchange(phone, {"op": "hello", "key": key})
        for _ in range(3):
            result = await self.exchange(phone, {"op": "sample", "lux": 24})
        self.assertTrue(result["active"])
        result = await self.exchange(phone, {"op": "mode", "auto": False, "revision": stale_revision})
        self.assertTrue(result["auto"])
        result = await self.exchange(phone, {"op": "mode", "auto": False, "revision": result["revision"]})
        self.assertFalse(result["auto"])
        await self.close(phone[1])

        phone = await self.connect()
        await self.exchange(phone, {"op": "hello", "key": key})
        for _ in range(3):
            result = await self.exchange(phone, {"op": "sample", "lux": 75})
        self.assertFalse(result["active"])
        self.assertFalse(json.loads((self.path / "settings.json").read_text())["auto"])
        restored = daemon.Controller(self.path, self.controller.fingerprint, 0)
        self.assertFalse(restored.status()["auto"])
        self.assertFalse(restored.status()["connected"])
        self.assertEqual(restored.config["device_key"], key)
        await self.controller.desktop({"op": "forget"})
        self.assertFalse((await self.exchange(await self.connect(), {"op": "hello", "key": key}))["ok"])


if __name__ == "__main__":
    os.umask(0o077)
    unittest.main()
