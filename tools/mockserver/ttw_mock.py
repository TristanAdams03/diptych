"""Protocol v0 mock game server for TTW DualScreen (dev tool, binds 127.0.0.1 only)."""
import argparse
import asyncio
import json
import time
from http import HTTPStatus

from websockets.asyncio.server import serve as ws_serve
from websockets.exceptions import ConnectionClosed

WORLDS = {
    "dc": dict(
        dc=1, nv=0, worldspace="Wasteland", cell="Megaton", ttw=True,
        pos=[-4113.5, 5291.0, 1024.25], rot_z=0.75, radio="Galaxy News Radio",
        markers=[
            {"name": "Megaton", "type": 1, "x": -4110.0, "y": 5300.0, "canTravel": True},
            {"name": "Springvale", "type": 2, "x": -5200.0, "y": 6400.0, "canTravel": True},
            {"name": "Vault 101", "type": 14, "x": -6100.0, "y": 6800.0, "canTravel": True},
            {"name": "Super-Duper Mart", "type": 6, "x": -2400.0, "y": 6900.0, "canTravel": False},
        ],
    ),
    "nv": dict(
        dc=0, nv=1, worldspace="WastelandNV", cell="Goodsprings", ttw=True,
        pos=[-70160.0, 2872.5, 8640.0], rot_z=1.570796, radio="Radio New Vegas",
        markers=[
            {"name": "Goodsprings", "type": 2, "x": -70140.0, "y": 2900.0, "canTravel": True},
            {"name": "Prospector Saloon", "type": 2, "x": -69600.0, "y": 3250.0, "canTravel": True},
            {"name": "Goodsprings Source", "type": 4, "x": -71400.0, "y": 1400.0, "canTravel": True},
        ],
    ),
    "none": dict(
        dc=None, nv=None, worldspace="WastelandNV", cell="Goodsprings", ttw=False,
        pos=[-70160.0, 2872.5, 8640.0], rot_z=0.0, radio="Mojave Music Radio",
        markers=[
            {"name": "Goodsprings", "type": 2, "x": -70140.0, "y": 2900.0, "canTravel": True},
        ],
    ),
}
COLORS = {"hudMain": [255, 182, 66], "hudAlt": [255, 67, 42], "terminal": [33, 231, 121],
          "pipboy": [255, 182, 66], "menu": [255, 182, 66]}
FRAME_HZ = 60
ALLOWED_HOSTS = {"127.0.0.1", "localhost"}


class Mock:
    def __init__(self, stall_after, world, no_save, hardcore=False):
        self.stall_after = stall_after
        self.world = WORLDS[world]
        self.no_save = no_save
        self.hardcore = hardcore
        self.t0 = time.monotonic()
        self.hp = 245.0
        self.rads = 12.0
        self.dt = 14.0
        self.equipped_id = "0001A6B9"
        self.equipped_armor_id = "0001CB5D"
        self.active_quest = "The Power of the Atom"
        self.weapons = [
            {"formId": "0001A6B9", "name": "Lincoln's Repeater", "count": 1, "condition": 92.5, "hotkey": 1,
             "ammo": ".44 Magnum Round", "ammoCount": 24, "clip": 15},
            {"formId": "00004347", "name": "10mm Pistol", "count": 1, "condition": 84.0, "hotkey": 2,
             "ammo": "10mm Round", "ammoCount": 48, "clip": 12},
            {"formId": "0000433C", "name": "Hunting Rifle", "count": 1, "condition": 78.0,
             "ammo": ".308 Round", "ammoCount": 14, "clip": 5},
        ]
        self.armor = [
            {"formId": "0001CB5D", "name": "Leather Armor", "count": 1, "dt": 10.0, "condition": 88.0},
            {"formId": "00023030", "name": "Armored Vault 101 Jumpsuit", "count": 1, "dt": 6.0, "condition": 95.0},
        ]
        self.aid = [
            {"formId": "00015169", "name": "Stimpak", "count": 6, "hotkey": 4},
            {"formId": "00015167", "name": "RadAway", "count": 2},
            {"formId": "000151A3", "name": "Purified Water", "count": 3},
        ]
        self.ammo = [
            {"formId": "00004241", "name": "10mm Round", "count": 48},
            {"formId": "0007EA27", "name": ".44 Magnum Round", "count": 24},
        ]
        self.misc = [
            {"formId": "0000000A", "name": "Bobby Pin", "count": 8},
            {"formId": "000211DD", "name": "Scrap Metal", "count": 2},
        ]

    def elapsed(self):
        return time.monotonic() - self.t0

    def stalled(self):
        return self.stall_after is not None and self.elapsed() >= self.stall_after

    def welcome(self):
        return {"type": "welcome", "plugin": "0.0.1-spike", "protocol": 0,
                "game": "FalloutNV 1.4.0.525", "xnvse": "6.4.9",
                "ttw": self.world["ttw"], "features": ["spike"]}

    def state(self):
        e = self.elapsed()
        w = self.world
        data = {"frame": int(e * FRAME_HZ), "ms": int(e * 1000) + 205750,
                "snapUs": None if self.no_save else 180,
                "saveLoaded": not self.no_save}
        if self.no_save:
            data.update(hp=None, hpMax=None, ap=None, apMax=None, rads=None, weight=None,
                        carryMax=None, level=None, hardcore=None, h2o=None, fod=None, slp=None,
                        dt=None, dr=None, karma=None, xp=None, caps=None, equippedWeapon=None,
                        equippedWeaponCondition=None, equippedWeaponAmmo=None,
                        equippedWeaponAmmoCount=None, equippedWeaponClip=None,
                        activeQuest=None, gameTime=None, limbs=None,
                        bInDCWasteland=None, bInNVWasteland=None, worldspace=None, cell=None,
                        interior=None, pos=None, rotZ=None, radioStation=None, radioPower=None,
                        colors=None)
        else:
            needs = dict(h2o=120.0, fod=80.0, slp=45.0) if self.hardcore else dict(h2o=None, fod=None, slp=None)
            eq = next((item for item in self.weapons if item["formId"] == self.equipped_id), None)
            eq_name = eq["name"] if eq else None
            data.update(hp=self.hp, hpMax=280.0, ap=85.0, apMax=85.0, rads=self.rads, weight=142.0,
                        carryMax=230.0, level=14, hardcore=self.hardcore, **needs,
                        dt=self.dt, dr=0.0, karma=150, xp=12450, caps=482, equippedWeapon=eq_name,
                        equippedWeaponCondition=eq.get("condition") if eq else None,
                        equippedWeaponAmmo=eq.get("ammo") if eq else None,
                        equippedWeaponAmmoCount=eq.get("ammoCount") if eq else None,
                        equippedWeaponClip=eq.get("clip") if eq else None,
                        activeQuest=self.active_quest,
                        gameTime="14:30 \xC2\xB7 08.17.2277",
                        limbs={"head": 100, "torso": 92, "lArm": 100, "rArm": 100, "lLeg": 88, "rLeg": 100},
                        bInDCWasteland=w["dc"], bInNVWasteland=w["nv"], worldspace=w["worldspace"],
                        cell=w["cell"], interior=False, pos=list(w["pos"]), rotZ=w["rot_z"],
                        radioStation=w["radio"], radioPower=95, colors=COLORS)
        return {"type": "state", "topic": "spike", "data": data}

    def command(self, msg):
        cid, name = msg.get("id"), msg.get("name")
        args = msg.get("args") or {}
        def res(ok, error=None, data=None):
            return {"type": "result", "id": cid, "ok": ok, "error": error, "data": data}
        if name not in (
            "spike.equipFirstWeapon", "spike.dumpWorld", "spike.inventory",
            "spike.equipItem", "spike.character", "spike.quests", "spike.action",
        ):
            return res(False, "unknown command")
        if self.no_save:
            return res(False, "no save loaded")
        if name == "spike.equipFirstWeapon":
            return res(True, data={"formId": "0001A6B9", "name": "Lincoln's Repeater"})
        if name == "spike.inventory":
            weapons = [{"formId": x["formId"], "name": x["name"],
                        "equipped": x["formId"] == self.equipped_id, "count": x["count"],
                        "condition": x["condition"],
                        **({"hotkey": x["hotkey"]} if "hotkey" in x else {})} for x in self.weapons]
            armor = [{"formId": x["formId"], "name": x["name"],
                      "equipped": x["formId"] == self.equipped_armor_id, "count": x["count"],
                      "dt": x["dt"], "condition": x["condition"]} for x in self.armor]
            aid = [{"formId": x["formId"], "name": x["name"], "count": x["count"],
                    **({"hotkey": x["hotkey"]} if "hotkey" in x else {})}
                   for x in self.aid if x["count"] > 0]
            ammo = [dict(x) for x in self.ammo if x["count"] > 0]
            misc = [dict(x) for x in self.misc if x["count"] > 0]
            return res(True, data={"weapons": weapons, "armor": armor, "aid": aid, "ammo": ammo, "misc": misc, "caps": 482})
        if name == "spike.equipItem":
            fid = str(args.get("formId", "")).upper()
            w_match = next((x for x in self.weapons if x["formId"] == fid), None)
            if w_match:
                self.equipped_id = fid
                return res(True, data={"formId": fid, "name": w_match["name"], "kind": "weapon", "equipped": True})
            ar_match = next((x for x in self.armor if x["formId"] == fid), None)
            if ar_match:
                now_worn = self.equipped_armor_id != fid
                self.equipped_armor_id = fid if now_worn else None
                self.dt = (4.0 + ar_match["dt"]) if now_worn else 4.0
                return res(True, data={"formId": fid, "name": ar_match["name"], "kind": "armor", "equipped": now_worn})
            a_match = next((x for x in self.aid if x["formId"] == fid and x["count"] > 0), None)
            if a_match:
                a_match["count"] -= 1
                if fid == "00015169":
                    self.hp = min(280.0, self.hp + 30.0)
                elif fid == "00015167":
                    self.rads = max(0.0, self.rads - 12.0)
                return res(True, data={"formId": fid, "name": a_match["name"], "kind": "aid"})
            return res(False, "item not in inventory")
        if name == "spike.character":
            return res(True, data={
                "special": [
                    {"name": "Strength", "val": 6, "base": 6},
                    {"name": "Perception", "val": 7, "base": 6},
                    {"name": "Endurance", "val": 7, "base": 7},
                    {"name": "Charisma", "val": 4, "base": 4},
                    {"name": "Intelligence", "val": 8, "base": 8},
                    {"name": "Agility", "val": 7, "base": 7},
                    {"name": "Luck", "val": 6, "base": 6},
                ],
                "skills": [
                    {"name": "Barter", "val": 42, "base": 40},
                    {"name": "Energy Weapons", "val": 35, "base": 35},
                    {"name": "Explosives", "val": 30, "base": 30},
                    {"name": "Guns", "val": 82, "base": 80},
                    {"name": "Lockpick", "val": 75, "base": 75},
                    {"name": "Medicine", "val": 60, "base": 60},
                    {"name": "Melee Weapons", "val": 28, "base": 28},
                    {"name": "Repair", "val": 70, "base": 70},
                    {"name": "Science", "val": 65, "base": 65},
                    {"name": "Sneak", "val": 68, "base": 65},
                    {"name": "Speech", "val": 55, "base": 55},
                    {"name": "Survival", "val": 45, "base": 45},
                    {"name": "Unarmed", "val": 25, "base": 25},
                ],
                "perks": [
                    {"name": "Educated", "rank": 1, "trait": False},
                    {"name": "Toughness", "rank": 2, "trait": False},
                    {"name": "Small Frame", "rank": 1, "trait": True},
                ],
                "reputations": [
                    {"name": "Megaton", "famePct": 0.65, "infamyPct": 0.0, "standing": "Liked"},
                    {"name": "Goodsprings", "famePct": 1.0, "infamyPct": 0.0, "standing": "Idolized"},
                    {"name": "NCR", "famePct": 0.35, "infamyPct": 0.1, "standing": "Accepted"},
                    {"name": "Caesar's Legion", "famePct": 0.0, "infamyPct": 0.6, "standing": "Hated"},
                ],
            })
        if name == "spike.quests":
            return res(True, data={
                "activeQuestId": "00014E86",
                "quests": [
                    {
                        "formId": "00014E86",
                        "name": "The Power of the Atom",
                        "active": True,
                        "completed": False,
                        "stage": 20,
                        "objectives": [
                            {"id": 10, "text": "Talk to Sheriff Lucas Simms in Megaton", "completed": True},
                            {"id": 20, "text": "Disarm the unexploded bomb in Megaton", "completed": False},
                        ],
                    },
                    {
                        "formId": "00014EA3",
                        "name": "Following in His Footsteps",
                        "active": True,
                        "completed": False,
                        "stage": 10,
                        "objectives": [
                            {"id": 10, "text": "Travel to Galaxy News Radio", "completed": False},
                        ],
                    },
                    {
                        "formId": "00014E83",
                        "name": "Escape!",
                        "active": False,
                        "completed": True,
                        "stage": 100,
                        "objectives": [
                            {"id": 50, "text": "Leave Vault 101", "completed": True},
                        ],
                    },
                ],
            })
        if name == "spike.action":
            action = str(args.get("action", ""))
            if action != "quicksave":
                return res(False, "unknown action")
            return res(True, data={"action": "quicksave"})
        w = self.world
        # Same shape as the plugin (plugin/src/game/commands.cpp NvseGame::dumpWorld).
        return res(True, data={"worldspace": w["worldspace"], "parentWorldspace": None,
                               "cell": w["cell"], "interior": False, "pos": list(w["pos"]),
                               "rotZ": w["rot_z"], "markers": list(w["markers"])})

    async def stream(self, ws, rate):
        try:
            while True:
                await asyncio.sleep(1.0 / rate)
                if not self.stalled():
                    await ws.send(json.dumps(self.state()))
        except ConnectionClosed:
            pass

    async def handler(self, ws):
        task = None
        try:
            async for raw in ws:
                try:
                    msg = json.loads(raw)
                    if not isinstance(msg, dict):
                        raise ValueError
                except ValueError:
                    await ws.send(json.dumps({"type": "error", "message": "invalid json"}))
                    continue
                t = msg.get("type")
                if t == "hello":
                    out = self.welcome()
                elif t == "ping":
                    out = {"type": "pong", "t": msg.get("t")}
                elif t == "command":
                    out = self.command(msg)
                elif t == "subscribe":
                    try:
                        rate = max(1, min(10, int(msg.get("rateHz", 1))))
                    except (TypeError, ValueError):
                        rate = 1
                    if task:
                        task.cancel()
                    task = asyncio.create_task(self.stream(ws, rate))
                    continue  # no ack
                else:
                    out = {"type": "error", "message": "unknown type"}
                await ws.send(json.dumps(out))
        except ConnectionClosed:
            pass
        finally:
            if task:
                task.cancel()


def process_request(connection, request):
    host = (request.headers.get("Host") or "").rsplit(":", 1)[0]
    if "Origin" in request.headers or host not in ALLOWED_HOSTS:
        return connection.respond(HTTPStatus.FORBIDDEN, "forbidden\n")
    return None


async def serve(port=7960, stall_after=None, world="dc", no_save=False, hardcore=False):
    mock = Mock(stall_after, world, no_save, hardcore)
    return await ws_serve(mock.handler, "127.0.0.1", port, process_request=process_request)


async def main():
    p = argparse.ArgumentParser()
    p.add_argument("--port", type=int, default=7960)
    p.add_argument("--stall-after", type=float, default=None)
    p.add_argument("--world", choices=list(WORLDS), default="dc")
    p.add_argument("--no-save", action="store_true")
    p.add_argument("--hardcore", action="store_true")
    a = p.parse_args()
    server = await serve(a.port, a.stall_after, a.world, a.no_save, a.hardcore)
    print(f"mock listening on ws://127.0.0.1:{a.port}")
    await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
