"""Validate generated KH2 worlds/rooms/chests assets and prevent overlaps/bit collisions."""
import json
from pathlib import Path

from build_kh2_data import CHEST_WATCH_END, CHEST_WATCH_START, OUT, build


def test_kh2_worlds_and_rooms_valid():
    data = build()
    worlds = data["worlds"]
    assert len(worlds) == 18
    assert [w["id"] for w in worlds] == list(range(1, 19))

    for w in worlds:
        rooms = w["rooms"]
        assert rooms, f"world {w['name']} has no rooms"
        assert [r["id"] for r in rooms] == list(range(len(rooms)))
        primaries = {r["id"]: r for r in rooms if r["primary"]}
        assert primaries, f"world {w['name']} has no primary map rooms"
        seen_cells = set()
        for r in primaries.values():
            cell = (r["col"], r["row"])
            assert cell not in seen_cells, f"overlapping map cell {cell} in {w['name']}"
            seen_cells.add(cell)
        for r in rooms:
            if not r["primary"]:
                assert r["aliasOf"] in primaries, f"bad alias {r} in {w['name']}"
        for a, b in w["edges"]:
            assert a in primaries and b in primaries, f"edge {[a, b]} references non-primary room in {w['name']}"


def test_kh2_chests_unique_and_within_watch_span():
    data = build()
    seen_bits = {}
    total_chests = 0
    for w in data["worlds"]:
        room_ids = {r["id"] for r in w["rooms"]}
        for c in w["chests"]:
            total_chests += 1
            assert c["room"] in room_ids, f"invalid room {c['room']} in {w['name']}"
            off = c["saveOffset"]
            bit = c["bit"]
            assert CHEST_WATCH_START <= off < CHEST_WATCH_END, f"chest offset 0x{off:x} out of span"
            assert 0 <= bit <= 7
            key = (off, bit)
            assert key not in seen_bits, f"duplicate bit {key}: {seen_bits[key]} vs {c['name']}"
            seen_bits[key] = c["name"]
    assert total_chests >= 250


def test_committed_kh2_json_matches_builder():
    committed = json.loads(Path(OUT).read_text(encoding="utf-8"))
    assert committed == build()
