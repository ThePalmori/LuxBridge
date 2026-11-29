"""Exercise a temporary daemon with a monitor’s VCP 0x10; restore its initial level."""
import argparse
import asyncio
import os
import re
import ssl
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "linux"))
import daemon


async def main(connector):
    display = next((display for display in daemon.detect().values() if display.connector == connector), None)
    if display is None or display.ambiguous:
        raise SystemExit("Choose an attached display with a unique EDID using --connector.")
    await daemon.probe(display)
    original = display.raw
    print(f"{display.name} before test: {original}/{display.maximum}", flush=True)
    env = {**os.environ, "PYTHONDONTWRITEBYTECODE": "1"}
    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary)
        proc = subprocess.Popen([sys.executable, daemon.__file__, "--state", str(root / "state"),
                                 "--runtime", str(root / "run"), "--listen", "127.0.0.1", "--port", "42864"],
                                env=env, stderr=subprocess.DEVNULL)
        try:
            for _ in range(30):
                if (root / "run/control.sock").exists():
                    break
                await asyncio.sleep(0.1)

            async def exchange(reader, writer, command):
                await daemon.send(writer, command)
                return await daemon.receive(reader)

            async def local(**message):
                reader, writer = await asyncio.open_unix_connection(root / "run/control.sock")
                try:
                    result = await exchange(reader, writer, message)
                    assert result["ok"], result
                    return result
                finally:
                    writer.close()
                    await writer.wait_closed()

            tls = ssl.create_default_context(cafile=root / "state/server.pem")
            tls.check_hostname = False
            code = (await local(op="pair_code"))["code"].split("|")[4]
            reader, writer = await asyncio.open_connection("127.0.0.1", 42864, ssl=tls)
            paired = await exchange(reader, writer, {"op": "pair", "code": code})
            writer.close()
            await writer.wait_closed()
            reader, writer = await asyncio.open_connection("127.0.0.1", 42864, ssl=tls)
            await exchange(reader, writer, {"op": "hello", "key": paired["key"]})
            await asyncio.sleep(2)
            target = 92 if display.brightness > 70 else 76
            manual = await local(op="brightness", id=display.id, value=target)
            assert next(d for d in manual["displays"] if d["id"] == display.id)["brightness"] == target
            await daemon.probe(display)
            assert display.brightness == target
            print(f"Manual via service, verified by getvcp: {display.brightness}%", flush=True)
            goal = target - 8
            await local(op="settings", id=display.id, min=goal, max=goal, auto=True)
            await local(op="mode", auto=True)
            for _ in range(3):
                result = await exchange(reader, writer, {"op": "sample", "lux": 25})
            assert result["active"]
            await asyncio.sleep(1.5)
            await local(op="mode", auto=False)
            await daemon.probe(display)
            stopped = display.brightness
            assert goal < stopped < target, (goal, stopped, target)
            writer.close()
            await writer.wait_closed()
            await asyncio.sleep(2)
            await daemon.probe(display)
            assert display.brightness == stopped
            print(f"Automatic stepped down to {stopped}%, then stayed there after manual OFF and disconnect", flush=True)
        finally:
            proc.terminate()
            proc.wait(timeout=8)
            subprocess.run(["ddcutil", "--edid", display.edid, "setvcp", "10", str(original)], check=True)
            await daemon.probe(display)
            assert display.raw == original
            print(f"Restored: {display.raw}/{display.maximum}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Exercise hardware brightness and restore the original level.")
    parser.add_argument("--connector", required=True, help="DRM connector name, as shown in the desktop app")
    asyncio.run(main(parser.parse_args().connector))
