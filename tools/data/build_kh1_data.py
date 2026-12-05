#!/usr/bin/env python3
"""Build the KH1 map assets from the research drafts and the hand-authored layouts.

Inputs:
  docs/research/kh1-data-draft/rooms.json, chests.json, story_flags.json (research drafts, with citations)
  docs/research/kh1-live-check-2026-11-04.md                             (party addresses; authoritative)
  tools/data/layouts/kh1_layouts.json                                    (hand-authored grid cells)
Outputs (committed; CI fails if regenerating changes them):
  app/app/src/main/assets/kh1/worlds.json
  app/app/src/main/assets/kh1/party.json

Run from anywhere: python3 tools/data/build_kh1_data.py
"""

import json
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DRAFT = ROOT / "docs/research/kh1-data-draft"
LAYOUTS = Path(__file__).resolve().parent / "layouts/kh1_layouts.json"
OUT = ROOT / "app/app/src/main/assets/kh1"

WORLDS = [
    "Dive into the Heart",
    "Destiny Islands",
    "Disney Castle",
    "Traverse Town",
    "Wonderland",
    "Deep Jungle",
    "100 Acre Wood",
    "Agrabah",
    "Atlantica",
    "Halloween Town",
    "Olympus Coliseum",
    "Monstro",
    "Neverland",
    "Hollow Bastion",
    "End of the World",
]
MAX_SPAN = 256

# Research labels -> the four confidence values the data files use.
_CONF = {"source": "source", "derived": "derived", "guess": "guess", "live": "live",
         "inferred": "inferred", "ambiguous": "guess"}

SOURCES_WORLDS = [
    "Rooms: AmirulAndalib/MultiPresence@81cf9ac2 MultiPresence/Models/KH1/Rooms.cs lines 10-286 (MIT); "
    "room byte == list index, confirmed live for Deep Jungle 12/14",
    "World ids: AmirulAndalib/MultiPresence@81cf9ac2 MultiPresence/Models/KH1/Worlds.cs lines 14-86 (MIT); "
    "sagezaugg/kh-tracker@bb0dda01 src/games/kh1/data/constants.ts (MIT)",
    "Chest names: ArchipelagoMW/Archipelago@c835bff5 worlds/kh1/Locations.py (MIT)",
    "Chest bit flags: gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua lines 723-727 and 1652-1673 (MIT); "
    "opened = (u8[offset] >> bit) & 1, confirmed live by pattern 2026-11-04",
    "Atlantica Clams: gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua lines 829-850 and 1763-1773 (MIT)",
    "Olympus Coliseum Olympia Chest: gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua line 993 (MIT)",
    "Neverland Hold Aero Chest: gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua line 967 (MIT)",
    "Hollow Bastion Emblem Piece (Chest): gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua line 1013 (MIT); "
    "collected when u8[offset] >= atLeast",
    "Chest contents: Denhonator/KHPCSpeedrunTools@aeb4972e 1FMMods/scripts/io_packages/Rando/chests.lua "
    "and rewards.lua (Unlicense)",
    "Story progress bytes and thresholds: gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua lines 623-718, "
    "784-794 and 1fmAPFixWarps.lua lines 10-338 (MIT); Denhonator/KHPCSpeedrunTools@aeb4972e "
    "1fmRandoSomeLogic.lua lines 236, 1960-2486 (Unlicense); gaithern/KH1-LUA-LIBRARY@e387282a "
    "SteamGlobal_1_0_0_2.lua lines 9, 199 (MIT)",
    "Story hints (text, nextRoom, lockedRooms): hand-written. A step is 'source' only when its threshold cites "
    "a line (Neverland, Hollow Bastion, End of the World tables in story_flags.json); all other steps are 'guess'",
    "Edges: guesses from game knowledge (docs/research/kh1-data-draft/rooms.json adjacency); not sourced",
    "Layout: hand-authored, tools/data/layouts/kh1_layouts.json",
    "Per-row citations: docs/research/kh1-data-draft/*.json and docs/research/kh1-late-worlds.md",
]

SOURCES_PARTY = [
    "Battle block and party slots: live check on Steam 1.0.0.2, docs/research/kh1-live-check-2026-11-04.md",
    "Battle block layout: AmirulAndalib/MultiPresence@81cf9ac2 Presence/KH1.cs (MIT); "
    "Julumisan/kh-qol-manager@f35bfef6 KH_QoL/docs/FEATURE_RESEARCH.md lines 32-35 (MIT)",
    "Party slot ids (0 Sora .. 9 Beast, 0xFF empty): Denhonator/KHPCSpeedrunTools@aeb4972e "
    "SteamGlobal_1_0_0_2.lua line 237 and 1fmRandoSomeLogic.lua lines 2284-2292 (Unlicense); "
    "gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPFixWarps.lua line 266 (MIT); "
    "Xeeynamo/KingdomSaveEditor KHSave.Lib1/Types/PlayableCharacterType.cs (documented enum values only)",
    "Sora character struct, magic unlock bitmask (0x2DE93D4), magic levels (0x2DE97F2) and inventory counts (0x2DE97F9): "
    "gaithern/KH1-LUA-LIBRARY@e387282a SteamGlobal_1_0_0_2.lua lines 51, 183, 191, 244 (MIT); "
    "gaithern/KH-1FM-AP-LUA@4fe14a54 1fmAPConnector.lua lines 730-753, 899 (MIT); "
    "sagezaugg/kh-tracker@bb0dda01 src/games/kh1/data/constants.ts lines 68-160 (MIT)",
    "M3 shortcuts (0x2DE9BA4, 3 slots, spell index or 0xFF), A/B swap (0x4D8632), and command menu "
    "(0x2852790..+0x28: 0 field, 1 Magic, 2 Items, 4 target picker, 5 shortcut bar; cursor 0x2852794, "
    "party hover 0x28527A4, item hover 0x28527B4): verified live on AYN Thor Steam 1.0.0.2 (2026-12-03, "
    "docs/spike/M3-CHECKLIST.md)",
    "M3 buttons: PS2 masks of the kh1.pressInput table in protocol/kh1/PROTOCOL.md (LB 0x04 opens shortcuts, "
    "then LB+Y 0x14 / LB+X 0x84 / LB+A 0x44 on byte 1; down 0x40 on byte 0): verified live on AYN Thor "
    "Steam 1.0.0.2 (2026-12-03). Which face button confirms under swap == 1 (B 0x20) is inferred",
]


def load_draft(name):
    return json.loads((DRAFT / name).read_text(encoding="utf-8"))


def load_layouts():
    return json.loads(LAYOUTS.read_text(encoding="utf-8"))


def conf(label):
    """Map a research confidence label ("source (MultiPresence ...)", "derived", ...) to one value."""
    word = label.split()[0].strip("(:,").lower()
    if word not in _CONF:
        raise ValueError(f"unknown confidence label: {label!r}")
    return _CONF[word]


def cover_spans(offsets):
    """The fewest spans of at most MAX_SPAN bytes that cover every offset (greedy is optimal on a line).

    Each span starts and ends on a covered byte."""
    spans = []
    for off in sorted(set(offsets)):
        if spans and off < spans[-1]["offset"] + MAX_SPAN:
            spans[-1]["length"] = off - spans[-1]["offset"] + 1
        else:
            spans.append({"offset": off, "length": 1})
    return spans


def _rooms(name, draft_rooms, cells):
    ids = [r["id"] for r in draft_rooms]
    if sorted(map(int, cells)) != sorted(ids):
        raise ValueError(f"{name}: layout cells {sorted(map(int, cells))} != draft rooms {sorted(ids)}")
    same = Counter(r["name"] for r in draft_rooms)
    rooms = []
    for r in draft_rooms:
        col, row = cells[str(r["id"])]
        label = f'{r["name"]} ({r["id"]})' if same[r["name"]] > 1 else r["name"]
        rooms.append({"id": r["id"], "name": label, "col": col, "row": row,
                      "confidence": conf(r["confidence"])})
    return rooms


def _chest(c):
    flag = c["flag"]
    out = {"name": c["name"], "room": c["room_ids"][0], "offset": int(flag["address"], 16)}
    if "bit" in flag:
        out["bit"] = flag["bit"]
    else:
        # Value rule, e.g. "collected when u8[0x2DEB20F] >= 2".
        rule = flag["rule"]
        if ">=" not in rule:
            raise ValueError(f"{c['name']}: flag has neither a bit nor a >= rule: {rule!r}")
        out["atLeast"] = int(rule.split(">=")[1].strip(), 0)
    contents = c.get("vanilla_contents") or {}
    out["contents"] = contents.get("item")
    if out["contents"] is not None:
        out["contentsConfidence"] = conf(contents["confidence"])
    reqs = [r for r in contents.get("den_requirements", []) if r]
    if reqs:
        out["requirements"] = reqs
    out["confidence"] = conf(flag["confidence"])
    # Several candidate rooms means the sub-room is unknown, whatever the draft label says.
    out["roomConfidence"] = "guess" if len(c["room_ids"]) > 1 else conf(c["room_confidence"])
    return out


def _story(name, story_draft, room_ids):
    sd = story_draft.get(name)
    if sd is None:
        return None
    steps = []
    for s in sd["steps"]:
        nr = s.get("nextRoom")
        if nr is not None and nr not in room_ids:
            raise ValueError(f"{name}: story nextRoom {nr} not in rooms")
        locked = sorted(set(s.get("lockedRooms", [])))
        if not set(locked).issubset(room_ids):
            raise ValueError(f"{name}: story lockedRooms {locked} not in rooms")
        step = {
            "below": s["below"],
            "hint": s["hint"],
            "nextRoom": nr,
            "lockedRooms": locked,
            # Hint text and rooms are hand-written; "source" means the threshold cites a source line.
            "confidence": conf(s["confidence"]),
        }
        if step["confidence"] == "source":
            if not s.get("source"):
                raise ValueError(f"{name}: story step below {s['below']} is 'source' without a citation")
            step["source"] = s["source"]
        steps.append(step)
    return {
        "offset": int(sd["address"], 16),
        "confidence": conf(sd["confidence"]),
        "steps": steps,
    }


def build_worlds():
    rooms_draft = load_draft("rooms.json")
    chests_draft = load_draft("chests.json")
    story_draft = load_draft("story_flags.json").get("worlds", {})
    layouts = load_layouts()["worlds"]
    worlds = []
    for name in WORLDS:
        rd, cd = rooms_draft[name], chests_draft[name]
        if rd["world_id"] != cd["world_id"]:
            raise ValueError(f"{name}: world id mismatch")
        rooms = _rooms(name, rd["rooms"], layouts[name]["cells"])
        room_ids = {r["id"] for r in rooms}
        adj = rd["adjacency"]
        edges = sorted({tuple(sorted(e)) for e in adj["edges"]})
        chests = sorted((_chest(c) for c in cd["chests"]),
                        key=lambda c: (c["offset"], c.get("bit", -1), c["name"]))
        if len(chests) != cd["count"]:
            raise ValueError(f"{name}: {len(chests)} chests, draft count {cd['count']}")
        story = _story(name, story_draft, room_ids)
        watch_offsets = [c["offset"] for c in chests]
        if story is not None:
            watch_offsets.append(story["offset"])
        w_entry = {
            "id": rd["world_id"],
            "name": name,
            "rooms": rooms,
            "edges": [list(e) for e in edges],
            "edgesConfidence": conf(adj["confidence"]),
            "chests": chests,
            "watch": cover_spans(watch_offsets),
        }
        if story is not None:
            w_entry["story"] = story
        worlds.append(w_entry)
    return {"version": 1, "sources": SOURCES_WORLDS, "worlds": worlds}


def build_party():
    # Values from docs/research/kh1-live-check-2026-11-04.md (authoritative) + KH1-LUA-LIBRARY / kh-tracker.
    return {
        "version": 1,
        "sources": SOURCES_PARTY,
        "battleBlock": {
            "offset": 0x2D5CC4C,
            "stride": 0x100,
            "members": 3,
            "fields": {
                "hp": {"at": 0x0, "width": 4},
                "maxHp": {"at": 0x4, "width": 4},
                "mp": {"at": 0x8, "width": 4},
                "maxMp": {"at": 0xC, "width": 4},
            },
            "confidence": "live",
        },
        "slots": {"offset": 0x2DE97EF, "length": 2, "confidence": "live",
                  "empty": 0xFF, "emptyConfidence": "source"},
        "names": {
            "0": "Sora",
            "1": "Donald",
            "2": "Goofy",
            "3": "Tarzan",
            "4": "Pooh",
            "5": "Aladdin",
            "6": "Ariel",
            "7": "Jack",
            "8": "Peter Pan",
            "9": "Beast",
        },
        "namesConfidence": {
            "0": "live",
            "1": "live",
            "2": "live",
            "3": "source",
            "4": "source",
            "5": "source",
            "6": "source",
            "7": "source",
            "8": "source",
            "9": "source",
        },
        "soraStats": {
            "offset": 0x2DE9364,
            "length": 113,
            "levelAt": 0,
            "apAt": 5,
            "strengthAt": 6,
            "defenseAt": 7,
            "accessoryCountAt": 24,
            "accessoriesAt": 25,
            "accessoriesMax": 8,
            "itemCountAt": 33,
            "itemsAt": 34,
            "itemsMax": 8,
            "weaponAt": 50,
            "magicUnlockAt": 112,
            "confidence": "source",
        },
        "sharedAbilities": {
            "offset": 0x2DE98F9,
            "length": 9,
            "names": {
                "1": "High Jump",
                "2": "Mermaid Kick",
                "3": "Glide",
                "4": "Superglide",
            },
            "confidence": "source",
        },
        "puppies": {
            "offset": 0x2DEAA63,
            "length": 13,
            "total": 99,
            "confidence": "source",
        },
        "tornPages": {
            "offset": 0x2DEA760,
            "length": 20,
            "total": 5,
            "confidence": "source",
        },
        "synth": {
            "offset": 0x2DE9893,
            "length": 111,
            "confidence": "source",
            "materials": [
                {"id": 9, "name": "Fury Stone"},
                {"id": 10, "name": "Power Stone"},
                {"id": 11, "name": "Energy Stone"},
                {"id": 12, "name": "Blazing Stone"},
                {"id": 13, "name": "Frost Stone"},
                {"id": 14, "name": "Lightning Stone"},
                {"id": 15, "name": "Dazzling Stone"},
                {"id": 16, "name": "Stormy Stone"},
                {"id": 155, "name": "Serenity Power"},
                {"id": 156, "name": "Dark Matter"},
                {"id": 157, "name": "Mythril Stone"},
                {"id": 233, "name": "Lucid Shard"},
                {"id": 234, "name": "Lucid Gem"},
                {"id": 235, "name": "Lucid Crystal"},
                {"id": 236, "name": "Spirit Shard"},
                {"id": 237, "name": "Spirit Gem"},
                {"id": 238, "name": "Power Shard"},
                {"id": 239, "name": "Power Gem"},
                {"id": 240, "name": "Power Crystal"},
                {"id": 241, "name": "Blaze Shard"},
                {"id": 242, "name": "Blaze Gem"},
                {"id": 243, "name": "Frost Shard"},
                {"id": 244, "name": "Frost Gem"},
                {"id": 245, "name": "Thunder Shard"},
                {"id": 246, "name": "Thunder Gem"},
                {"id": 247, "name": "Shiny Crystal"},
                {"id": 248, "name": "Bright Shard"},
                {"id": 249, "name": "Bright Gem"},
                {"id": 250, "name": "Bright Crystal"},
                {"id": 251, "name": "Mystery Goo"},
                {"id": 252, "name": "Gale"},
                {"id": 253, "name": "Mythril Shard"},
                {"id": 254, "name": "Mythril"},
                {"id": 255, "name": "Orichalcum"},
            ],
        },
        "magic": {
            "levelsOffset": 0x2DE97F2,
            "confidence": "source",
            "spells": [
                {"key": "fire", "bit": 0, "tiers": ["Fire", "Fira", "Firaga"], "mpCost": 1, "needsTarget": False},
                {"key": "blizzard", "bit": 1, "tiers": ["Blizzard", "Blizzara", "Blizzaga"], "mpCost": 1, "needsTarget": False},
                {"key": "thunder", "bit": 2, "tiers": ["Thunder", "Thundara", "Thundaga"], "mpCost": 1, "needsTarget": False},
                {"key": "cure", "bit": 3, "tiers": ["Cure", "Cura", "Curaga"], "mpCost": 1, "needsTarget": True},
                {"key": "gravity", "bit": 4, "tiers": ["Gravity", "Gravira", "Graviga"], "mpCost": 1, "needsTarget": False},
                {"key": "stop", "bit": 5, "tiers": ["Stop", "Stopra", "Stopga"], "mpCost": 2, "needsTarget": False},
                {"key": "aero", "bit": 6, "tiers": ["Aero", "Aerora", "Aeroga"], "mpCost": 2, "needsTarget": True},
            ],
        },
        "inventory": {
            "offset": 0x2DE97F9,
            "length": 145,
            "confidence": "source",
            "items": [
                {"id": 1, "name": "Potion", "needsTarget": True},
                {"id": 2, "name": "Hi-Potion", "needsTarget": True},
                {"id": 3, "name": "Ether", "needsTarget": True},
                {"id": 4, "name": "Elixir", "needsTarget": True},
                {"id": 6, "name": "Mega-Potion", "needsTarget": False},
                {"id": 7, "name": "Mega-Ether", "needsTarget": False},
                {"id": 8, "name": "Megalixir", "needsTarget": False},
                {"id": 142, "name": "Tent", "needsTarget": False, "inMenuOnly": True},
                {"id": 143, "name": "Camping Set", "needsTarget": False, "inMenuOnly": True},
                {"id": 144, "name": "Cottage", "needsTarget": False, "inMenuOnly": True},
            ],
            "weapons": {
                "81": "Kingdom Key",
                "82": "Dream Sword",
                "83": "Dream Shield",
                "84": "Dream Rod",
                "85": "Wooden Sword",
                "86": "Jungle King",
                "87": "Three Wishes",
                "88": "Fairy Harp",
                "89": "Pumpkinhead",
                "90": "Crabclaw",
                "91": "Divine Rose",
                "92": "Spellbinder",
                "93": "Olympia",
                "94": "Lionheart",
                "95": "Metal Chocobo",
                "96": "Oathkeeper",
                "97": "Oblivion",
                "98": "Lady Luck",
                "99": "Wishing Star",
                "100": "Ultima Weapon",
                "101": "Diamond Dust",
                "102": "One-Winged Angel",
            },
            "accessories": {
                "17": "Protect Chain", "18": "Protera Chain", "19": "Protega Chain",
                "20": "Fire Ring", "21": "Fira Ring", "22": "Firaga Ring",
                "23": "Blizzard Ring", "24": "Blizzara Ring", "25": "Blizzaga Ring",
                "26": "Thunder Ring", "27": "Thundara Ring", "28": "Thundaga Ring",
                "29": "Ability Stud", "30": "Guard Earring", "31": "Master Earring",
                "32": "Chaos Ring", "33": "Dark Ring", "34": "Element Ring",
                "35": "Three Stars", "36": "Power Chain", "37": "Golem Chain",
                "38": "Titan Chain", "39": "Energy Bangle", "40": "Angel Bangle",
                "41": "Gaia Bangle", "42": "Magic Armlet", "43": "Rune Armlet",
                "44": "Atlas Armlet", "45": "Heartguard", "46": "Ribbon",
                "47": "Crystal Crown", "48": "Brave Warrior", "49": "Ifrit's Horn",
                "50": "Inferno Band", "51": "White Fang", "52": "Ray of Light",
                "53": "Holy Circlet", "54": "Raven's Claw", "55": "Omega Arts",
                "56": "EXP Earring", "58": "EXP Ring", "59": "EXP Bracelet",
                "60": "EXP Necklace", "61": "Firagun Band", "62": "Blizzagun Band",
                "63": "Thundagun Band", "64": "Ifrit Belt", "65": "Shiva Belt",
                "66": "Ramuh Belt", "67": "Moogle Badge", "68": "Cosmic Arts",
                "69": "Royal Crown", "70": "Prime Cap", "71": "Obsidian Ring",
            },
        },
        # M3 (actions). Read by planShortcutCast in the app; the mod knows no meaning for these offsets.
        "shortcuts": {"offset": 0x2DE9BA4, "length": 3, "empty": 0xFF, "confidence": "live"},
        "swap": {"offset": 0x4D8632, "length": 1, "confidence": "live"},
        "commandMenu": {
            "typeOffset": 0x2852790,
            "cursorOffset": 0x2852794,
            "partyHoverOffset": 0x28527A4,
            "itemHoverOffset": 0x28527B4,
            "length": 0x28,
            "itemsMenuType": 2,
            "targetPickerType": 4,
            "shortcutMenuType": 5,
            "confidence": "live",
        },
        "buttons": {
            "shortcutByte": 1,
            "shortcutOpenMask": 0x04,
            # LB+Y, LB+X, LB+A: shortcut slots 0, 1, 2 (verified live on Steam 1.0.0.2).
            "shortcutMasks": [0x14, 0x84, 0x44],
            "shortcutConfidence": "live",
            # Keyed by the swap byte: 0 = A confirms, 1 = B confirms.
            "faceByte": 1,
            "confirm": {"0": 0x40, "1": 0x20},
            "cancel": {"0": 0x20, "1": 0x40},
            "dpadByte": 0,
            "dpadUp": 0x10,
            "dpadDown": 0x40,
            "confidence": "live",
        },
    }


def party_regions(party):
    """The party's kh1.watch regions before the app's budget (Kh1Data.planWatch may merge spans or drop stats)."""
    bb = party["battleBlock"]
    width = max(f["at"] + f["width"] for f in bb["fields"].values())
    regions = [{"offset": bb["offset"] + i * bb["stride"], "length": width}
               for i in range(bb["members"])]
    sora = party.get("soraStats")
    if sora:
        regions.append({"offset": sora["offset"], "length": sora["length"]})
    # Covers synth tail (0x2DE9893..0x2DE98F7) and sharedAbilities (0x2DE98F9..0x2DE9901) in one span.
    synth = party.get("synth")
    shared = party.get("sharedAbilities")
    if synth and shared:
        start = min(synth["offset"], shared["offset"])
        end = max(synth["offset"] + synth["length"], shared["offset"] + shared["length"])
        regions.append({"offset": start, "length": end - start})
    elif synth:
        regions.append({"offset": synth["offset"], "length": synth["length"]})
    elif shared:
        regions.append({"offset": shared["offset"], "length": shared["length"]})
    for key in ("tornPages", "puppies"):
        if key in party:
            regions.append({"offset": party[key]["offset"], "length": party[key]["length"]})
    slots = party["slots"]
    inv = party.get("inventory")
    if inv:
        end = inv["offset"] + inv["length"]
        regions.append({"offset": slots["offset"], "length": end - slots["offset"]})
    else:
        regions.append({"offset": slots["offset"], "length": slots["length"]})
    for key in ("shortcuts", "swap"):
        if key in party:
            regions.append({"offset": party[key]["offset"], "length": party[key]["length"]})
    menu = party.get("commandMenu")
    if menu:
        regions.append({"offset": menu["typeOffset"], "length": menu["length"]})
    return regions


def dumps(doc):
    return json.dumps(doc, indent=1, ensure_ascii=False, sort_keys=True) + "\n"


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "worlds.json").write_text(dumps(build_worlds()), encoding="utf-8")
    (OUT / "party.json").write_text(dumps(build_party()), encoding="utf-8")


if __name__ == "__main__":
    main()
