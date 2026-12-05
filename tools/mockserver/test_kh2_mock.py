import asyncio
import json
from pathlib import Path

import pytest
from websockets.asyncio.client import connect
from websockets.exceptions import InvalidStatus

from kh2_mock import CHEST_FLAGS, IMAGE_SIZE, SAVE_BASE, serve

FIX = Path(__file__).resolve().parents[2] / "protocol" / "kh2" / "fixtures"
pytestmark = pytest.mark.asyncio


def fixture(name):
    return json.loads((FIX / name).read_text())


async def start(**kw):
    server = await serve(0, **kw)
    port = server.sockets[0].getsockname()[1]
    return server, f"ws://127.0.0.1:{port}"


async def rpc(ws, obj):
    await ws.send(json.dumps(obj))
    return json.loads(await asyncio.wait_for(ws.recv(), 2))


async def test_hello_welcome_matches_fixtures():
    server, url = await start()
    async with server, connect(url) as ws:
        w = await rpc(ws, fixture("hello.json"))
        assert w == fixture("welcome_steam.json")

    server_u, url_u = await start(unsupported=True)
    async with server_u, connect(url_u) as ws:
        w = await rpc(ws, fixture("hello.json"))
        assert w == fixture("welcome_unsupported.json")


async def test_subscribe_streams_kh2_states():
    server, url = await start()
    async with server, connect(url) as ws:
        await ws.send(json.dumps(fixture("subscribe.json")))
        msg = json.loads(await asyncio.wait_for(ws.recv(), 2))
        assert msg["type"] == "state"
        assert msg["topic"] == "kh2.spike"
        assert set(msg["data"]) == set(fixture("state_spike.json")["data"])
        assert msg["data"]["worldId"] == 4
        assert msg["data"]["roomId"] == 26
        assert msg["data"]["munny"] == 12450
        assert msg["data"]["tornPages"] == 3
        assert msg["data"]["sora"]["weaponId"] == 499
        assert msg["data"]["allies"][0]["charId"] == 1
        assert msg["data"]["allies"][1]["charId"] == 2
        assert msg["data"]["magic"]["reflect"] == 3
        assert msg["data"]["summons"]["stitch"] is True
        assert msg["data"]["summons"]["genie"] is True
        assert msg["data"]["reportsMask"] == 167
        assert msg["data"]["forms"]["valor"] == {"unlocked": True, "level": 5}


async def test_watch_probe_and_log_commands():
    server, url = await start(chests=bytes.fromhex("01020304"))
    async with server, connect(url) as ws:
        w_res = await rpc(ws, {"type": "command", "id": "w1", "name": "kh2.watch", "args": {"regions": [{"offset": CHEST_FLAGS, "length": 4}]}})
        assert w_res == {"type": "result", "id": "w1", "ok": True, "error": None, "data": {"count": 1}}

        await ws.send(json.dumps(fixture("subscribe.json")))
        st = json.loads(await asyncio.wait_for(ws.recv(), 2))
        assert st["data"]["regions"] == [{"offset": CHEST_FLAGS, "hex": "01020304"}]

        p_res = await rpc(ws, {"type": "command", "id": "p1", "name": "kh2.probe", "args": {"offset": SAVE_BASE, "length": 4}})
        assert p_res == {"type": "result", "id": "p1", "ok": True, "error": None, "data": {"offset": SAVE_BASE, "hex": "4b48324a"}}

        l_res = await rpc(ws, fixture("command_log.json"))
        assert l_res["ok"] is True
        assert any("diptych_kh2" in line for line in l_res["data"]["lines"])


async def test_unsupported_and_rejects_bad_origin():
    server, url = await start(unsupported=True)
    async with server, connect(url) as ws:
        p = await rpc(ws, {"type": "command", "id": "p1", "name": "kh2.probe", "args": {"offset": 0, "length": 4}})
        assert p["ok"] is False and p["error"] == "unsupported build"
        l = await rpc(ws, fixture("command_log.json"))
        assert l["ok"] is True

        await ws.send(json.dumps(fixture("subscribe.json")))
        st = json.loads(await asyncio.wait_for(ws.recv(), 2))
        assert set(st["data"]) == set(fixture("state_unsupported.json")["data"])
        assert st["data"]["worldId"] is None

        with pytest.raises(InvalidStatus):
            async with connect(url, origin="https://evil.example"):
                pass

    server2, url2 = await start()
    async with server2, connect(url2) as ws:
        bad = await rpc(ws, {"type": "command", "id": "b1", "name": "kh2.probe", "args": {"offset": IMAGE_SIZE, "length": 1}})
        assert bad["ok"] is False and bad["error"] == "out of range"
