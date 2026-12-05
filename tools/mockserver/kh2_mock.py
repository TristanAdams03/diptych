"""Protocol v0 mock of the Diptych KH2 mod (dev tool, binds 127.0.0.1 only).

Mirrors protocol/kh2/PROTOCOL.md so the Android app can be tested without the game.
"""
import argparse
import asyncio
import json
import time
from http import HTTPStatus

from websockets.asyncio.server import serve as ws_serve
from websockets.exceptions import ConnectionClosed

IMAGE_SIZE = 0x3000000
MAX_DEPTH = 32
MAX_ARGS_BYTES = 65536
ALLOWED_HOSTS = {"127.0.0.1", "localhost"}
PLUGIN_VERSION = "0.2.0"
STARTUP_LINES = [f"diptych_kh2 {PLUGIN_VERSION} loaded"]

SAVE_BASE = 0x09A98B0
CHEST_FLAGS = SAVE_BASE + 0x23A0  # Save + 0x23A0..0x23DF (64 bytes)
WATCH_MAX_REGIONS, WATCH_MAX_LENGTH, WATCH_MAX_TOTAL = 16, 256, 2048

FAKE_BYTES = {
    SAVE_BASE + 0: ord("K"),
    SAVE_BASE + 1: ord("H"),
    SAVE_BASE + 2: ord("2"),
    SAVE_BASE + 3: ord("J"),
    SAVE_BASE + 0x2440: 12450 & 0xFF,
    SAVE_BASE + 0x2441: (12450 >> 8) & 0xFF,
    SAVE_BASE + 0x2442: 0,
    SAVE_BASE + 0x2443: 0,
    SAVE_BASE + 0x24F0: 499 & 0xFF,
    SAVE_BASE + 0x24F1: (499 >> 8) & 0xFF,
    SAVE_BASE + 0x24FF: 55,
    SAVE_BASE + 0x32F6: 5,
    SAVE_BASE + 0x332E: 4,
    SAVE_BASE + 0x3366: 6,
    SAVE_BASE + 0x339E: 7,
    SAVE_BASE + 0x33D6: 2,
    SAVE_BASE + 0x3534 + 4 * 4: 0,
    SAVE_BASE + 0x3534 + 4 * 4 + 1: 1,
    SAVE_BASE + 0x3534 + 4 * 4 + 2: 2,
    SAVE_BASE + 0x3534 + 4 * 4 + 3: 18,
    SAVE_BASE + 0x3594: 3,
    SAVE_BASE + 0x3595: 2,
    SAVE_BASE + 0x3596: 3,
    SAVE_BASE + 0x3597: 3,
    SAVE_BASE + 0x3598: 3,
    SAVE_BASE + 0x35CF: 2,
    SAVE_BASE + 0x35D0: 3,
    SAVE_BASE + 0x36B2: 1,
    SAVE_BASE + 0x36B3: 1,
    SAVE_BASE + 0x36B4: 0,
    SAVE_BASE + 0x36C0: 0x01 | 0x02 | 0x04 | 0x08 | 0x40,
    SAVE_BASE + 0x36C4: 0x10 | 0x40 | 0x80,  # Genie + Reports 1, 2
    SAVE_BASE + 0x36C5: 0x29,  # Reports 3, 6, 8
    SAVE_BASE + 0x36C6: 0x00,
    SAVE_BASE + 0x36CA: 0x08,
}


class Fail(Exception):
    pass


def is_int(v):
    return isinstance(v, int) and not isinstance(v, bool)


def int_arg(obj, key, lo, hi):
    v = obj.get(key)
    if not is_int(v):
        raise Fail("bad command")
    if not lo <= v <= hi:
        raise Fail("out of range")
    return v


def too_deep(raw):
    depth = 0
    in_str = esc = False
    for ch in raw:
        if in_str:
            esc = (not esc) and ch == "\\"
            in_str = esc or ch != '"'
        elif ch == '"':
            in_str = True
        elif ch in "{[":
            depth += 1
            if depth > MAX_DEPTH:
                return True
        elif ch in "}]":
            depth -= 1
    return False


def parse_watch(args):
    regs = args.get("regions")
    if not isinstance(regs, list):
        raise Fail("bad command")
    if len(regs) > WATCH_MAX_REGIONS:
        raise Fail("out of range")
    out, total = [], 0
    for r in regs:
        if not isinstance(r, dict):
            raise Fail("bad command")
        off = int_arg(r, "offset", 0, 2**63 - 1)
        n = int_arg(r, "length", 1, WATCH_MAX_LENGTH)
        total += n
        if off >= IMAGE_SIZE or n > IMAGE_SIZE - off or total > WATCH_MAX_TOTAL:
            raise Fail("out of range")
        out.append((off, n))
    return out


class Kh2Mock:
    def __init__(self, unsupported=False, stall_after=None, chests=b"", world=4, room=26):
        self.unsupported = unsupported
        self.stall_after = stall_after
        self.chests = bytes(chests)
        self.world = world
        self.room = room
        self.door = 4660
        self.t0 = time.monotonic()
        self.seq = 0
        self.extra_log = []
        self.mem = {}

    def stalled(self):
        return self.stall_after is not None and time.monotonic() - self.t0 >= self.stall_after

    def ms(self):
        return int((time.monotonic() - self.t0) * 1000) + 205750

    def build(self):
        return "unknown" if self.unsupported else "steam-1.0.0.10"

    def byte(self, off):
        if off in self.mem:
            return self.mem[off]
        if 0 <= off - CHEST_FLAGS < len(self.chests):
            return self.chests[off - CHEST_FLAGS]
        if off in FAKE_BYTES:
            return FAKE_BYTES[off]
        return (off * 31 + 7) & 0xFF if off < 0x1000000 else 0

    def read(self, off, n):
        return bytes(self.byte(off + i) for i in range(n))

    def welcome(self):
        return {
            "type": "welcome",
            "plugin": PLUGIN_VERSION,
            "protocol": 0,
            "gameId": "kh2",
            "gameBuild": self.build(),
            "supported": not self.unsupported,
            "features": ["spike", "watch"],
        }

    def state(self, watch=None):
        self.seq += 1
        d = {"seq": self.seq, "ms": self.ms()}
        if self.unsupported:
            d.update(
                dict.fromkeys(
                    (
                        "worldId",
                        "roomId",
                        "doorId",
                        "saveReady",
                        "inCutscene",
                        "battleType",
                        "pauseMenu",
                        "openMenu",
                        "loading",
                        "munny",
                        "tornPages",
                        "sora",
                        "allies",
                        "forms",
                        "magic",
                        "summons",
                        "reportsMask",
                        "proofs",
                    )
                )
            )
        else:
            bits1 = self.byte(SAVE_BASE + 0x36C0)
            bits5 = self.byte(SAVE_BASE + 0x36C4)
            bits6 = self.byte(SAVE_BASE + 0x36C5)
            bits7 = self.byte(SAVE_BASE + 0x36C6)
            bits11 = self.byte(SAVE_BASE + 0x36CA)
            munny_b = self.read(SAVE_BASE + 0x2440, 4)
            wep_b = self.read(SAVE_BASE + 0x24F0, 2)
            party_b = self.read(SAVE_BASE + 0x3534 + self.world * 4, 4) if self.world < 19 else None
            reports_mask = ((bits5 >> 6) & 0x03) | (bits6 << 2) | ((bits7 & 0x07) << 10)
            d.update(
                worldId=self.world,
                roomId=self.room,
                doorId=self.door,
                saveReady=True,
                inCutscene=False,
                battleType=2,
                pauseMenu=0,
                openMenu=255,
                loading=False,
                munny=int.from_bytes(munny_b, "little"),
                tornPages=self.byte(SAVE_BASE + 0x3598),
                sora={
                    "hp": 90,
                    "maxHp": 120,
                    "mp": 100,
                    "maxMp": 140,
                    "driveCharge": 65,
                    "drive": 4,
                    "maxDrive": 7,
                    "level": self.byte(SAVE_BASE + 0x24FF),
                    "weaponId": int.from_bytes(wep_b, "little"),
                },
                allies=[
                    {"hp": 80, "maxHp": 95, "mp": 50, "maxMp": 110, "charId": party_b[1] if party_b else None},
                    {"hp": 110, "maxHp": 130, "mp": 70, "maxMp": 90, "charId": party_b[2] if party_b else None},
                ],
                forms={
                    "valor": {"unlocked": bool(bits1 & 0x02), "level": self.byte(SAVE_BASE + 0x32F6)},
                    "wisdom": {"unlocked": bool(bits1 & 0x04), "level": self.byte(SAVE_BASE + 0x332E)},
                    "limit": {"unlocked": bool(bits11 & 0x08), "level": self.byte(SAVE_BASE + 0x3366)},
                    "master": {"unlocked": bool(bits1 & 0x40), "level": self.byte(SAVE_BASE + 0x339E)},
                    "final": {"unlocked": bool(bits1 & 0x10), "level": self.byte(SAVE_BASE + 0x33D6)},
                },
                magic={
                    "fire": self.byte(SAVE_BASE + 0x3594),
                    "blizzard": self.byte(SAVE_BASE + 0x3595),
                    "thunder": self.byte(SAVE_BASE + 0x3596),
                    "cure": self.byte(SAVE_BASE + 0x3597),
                    "magnet": self.byte(SAVE_BASE + 0x35CF),
                    "reflect": self.byte(SAVE_BASE + 0x35D0),
                },
                summons={
                    "stitch": bool(bits1 & 0x01),
                    "chickenLittle": bool(bits1 & 0x08),
                    "genie": bool(bits5 & 0x10),
                    "peterPan": bool(bits5 & 0x20),
                },
                reportsMask=reports_mask,
                proofs={
                    "connection": self.byte(SAVE_BASE + 0x36B2),
                    "nonexistence": self.byte(SAVE_BASE + 0x36B3),
                    "peace": self.byte(SAVE_BASE + 0x36B4),
                },
            )
            if watch:
                d["regions"] = [{"offset": off, "hex": self.read(off, n).hex()} for off, n in watch]
        return {"type": "state", "topic": "kh2.spike", "data": d}

    def log_lines(self):
        tail = [
            f"build {self.build()} " + ("not supported" if self.unsupported else "supported"),
            "server listening on 127.0.0.1:7971",
        ]
        return STARTUP_LINES + tail + self.extra_log

    def command(self, msg, ctx=None):
        ctx = {} if ctx is None else ctx
        cid = msg.get("id")
        cid = cid if isinstance(cid, str) else ""

        def res(ok, error=None, data=None):
            return {"type": "result", "id": cid, "ok": ok, "error": error, "data": data}

        name, args = msg.get("name"), msg.get("args")
        if (
            not isinstance(msg.get("id"), str)
            or not isinstance(name, str)
            or not isinstance(args, dict)
            or len(json.dumps(args, separators=(",", ":"), ensure_ascii=False).encode()) > MAX_ARGS_BYTES
        ):
            return res(False, "bad command")
        if name not in ("kh2.probe", "kh2.log", "kh2.watch"):
            return res(False, "unknown command")
        if name == "kh2.log":
            return res(True, data={"lines": self.log_lines()})
        if self.unsupported:
            return res(False, "unsupported build")
        try:
            if name == "kh2.watch":
                w = parse_watch(args)
                ctx["watch"] = w
                return res(True, data={"count": len(w)})
            off = int_arg(args, "offset", 0, 2**63 - 1)
            n = int_arg(args, "length", 1, 256)
            if off >= IMAGE_SIZE or n > IMAGE_SIZE - off:
                raise Fail("out of range")
            return res(True, data={"offset": off, "hex": self.read(off, n).hex()})
        except Fail as f:
            return res(False, str(f))

    async def stream(self, ws, rate, ctx):
        try:
            while True:
                await asyncio.sleep(1.0 / rate)
                if not self.stalled():
                    await ws.send(json.dumps(self.state(ctx.get("watch"))))
        except ConnectionClosed:
            pass

    def reply(self, raw, ctx):
        err = lambda m: {"type": "error", "message": m}
        if too_deep(raw):
            return err("invalid json")
        try:
            msg = json.loads(raw)
        except (ValueError, RecursionError):
            return err("invalid json")
        t = msg.get("type") if isinstance(msg, dict) else None
        if t == "hello":
            return self.welcome()
        if t == "ping":
            tv = msg.get("t")
            return {"type": "pong", "t": tv if is_int(tv) else 0}
        if t == "command":
            return self.command(msg, ctx)
        if t == "subscribe":
            tp = msg.get("topics")
            ctx["spike"] = isinstance(tp, list) and "kh2.spike" in tp
            rh = msg.get("rateHz")
            if isinstance(rh, (int, float)) and not isinstance(rh, bool):
                ctx["rate"] = int(max(1.0, min(10.0, float(rh))))
            return None
        return err("unknown type")

    async def handler(self, ws):
        task = None
        ctx = {"rate": 5}
        try:
            async for raw in ws:
                if isinstance(raw, bytes):
                    raw = raw.decode("utf-8", "replace")
                ctx.pop("spike", None)
                out = self.reply(raw, ctx)
                if "spike" in ctx:
                    if task:
                        task.cancel()
                        task = None
                    if ctx["spike"]:
                        task = asyncio.create_task(self.stream(ws, ctx["rate"], ctx))
                if out is not None:
                    await ws.send(json.dumps(out))
        except ConnectionClosed:
            pass
        finally:
            if task:
                task.cancel()


def process_request(connection, request):
    hosts = request.headers.get_all("Host")
    host = hosts[0].rsplit(":", 1)[0] if len(hosts) == 1 else None
    if "Origin" in request.headers or host not in ALLOWED_HOSTS:
        return connection.respond(HTTPStatus.FORBIDDEN, "forbidden\n")
    return None


async def serve(port=7971, unsupported=False, host="127.0.0.1", stall_after=None, chests=b"", world=4, room=26):
    mock = Kh2Mock(unsupported=unsupported, stall_after=stall_after, chests=chests, world=world, room=room)
    server = await ws_serve(mock.handler, host, port, process_request=process_request)
    server.mock = mock
    return server


async def main():
    p = argparse.ArgumentParser()
    p.add_argument("--port", type=int, default=7971)
    p.add_argument("--unsupported", action="store_true")
    p.add_argument("--stall-after", type=float, default=None)
    p.add_argument("--chests", type=bytes.fromhex, default=b"", metavar="HEX")
    p.add_argument("--world", type=int, default=4)
    p.add_argument("--room", type=int, default=26)
    p.add_argument("--host", default="127.0.0.1", help=argparse.SUPPRESS)
    a = p.parse_args()
    server = await serve(a.port, a.unsupported, a.host, a.stall_after, a.chests, a.world, a.room)
    print(f"kh2 mock listening on ws://{a.host}:{a.port}", flush=True)
    await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
