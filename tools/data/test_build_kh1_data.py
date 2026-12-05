"""Checks for the generated KH1 assets (app/app/src/main/assets/kh1).

The tests read the committed asset files, so they check what the app ships.
CI also regenerates the assets and fails on any diff.
"""

import json
import re
from collections import Counter
from pathlib import Path

import pytest

import build_kh1_data as b

ASSETS = Path(__file__).resolve().parents[2] / "app/app/src/main/assets/kh1"

# Limits of kh1.watch (global constraints).
MAX_REGIONS = 16
MAX_SPAN = 256
MAX_TOTAL = 2048

EXPECTED_WORLDS = {
    "Dive into the Heart": (0, 1),
    "Destiny Islands": (1, 1),
    "Disney Castle": (2, 0),
    "Traverse Town": (3, 21),
    "Wonderland": (4, 19),
    "Deep Jungle": (5, 19),
    "100 Acre Wood": (6, 4),
    "Agrabah": (8, 37),
    "Atlantica": (9, 25),
    "Halloween Town": (10, 19),
    "Olympus Coliseum": (11, 7),
    "Monstro": (12, 21),
    "Neverland": (13, 12),
    "Hollow Bastion": (15, 39),
    "End of the World": (16, 26),
}
CONFIDENCE = {"live", "source", "derived", "guess", "inferred"}


def load(name):
    return json.loads((ASSETS / name).read_text(encoding="utf-8"))


WORLDS = load("worlds.json")
PARTY = load("party.json")
WORLD_LIST = WORLDS["worlds"]
WORLD_IDS = [w["name"] for w in WORLD_LIST]


def per_world(fn):
    return pytest.mark.parametrize("world", WORLD_LIST, ids=WORLD_IDS)(fn)


def chest_byte(chest):
    return chest["offset"]


def watched_bytes(world):
    offs = {chest_byte(c) for c in world["chests"]}
    if "story" in world and world["story"] is not None:
        offs.add(world["story"]["offset"])
    return offs


def in_spans(offset, spans):
    return any(s["offset"] <= offset < s["offset"] + s["length"] for s in spans)


# --- files ----------------------------------------------------------------


def test_files_have_version_and_sources():
    for doc in (WORLDS, PARTY):
        assert doc["version"] == 1
        assert doc["sources"] and all(isinstance(s, str) and s for s in doc["sources"])
    assert (ASSETS / "SOURCES.md").is_file()


def test_generator_output_matches_committed_assets():
    assert b.dumps(b.build_worlds()) == (ASSETS / "worlds.json").read_text(encoding="utf-8")
    assert b.dumps(b.build_party()) == (ASSETS / "party.json").read_text(encoding="utf-8")


def test_world_ids_and_counts():
    assert {w["name"]: (w["id"], len(w["chests"])) for w in WORLD_LIST} == EXPECTED_WORLDS


# --- rooms, edges, layout -------------------------------------------------


@per_world
def test_room_ids_unique(world):
    ids = [r["id"] for r in world["rooms"]]
    assert len(ids) == len(set(ids))


@per_world
def test_rooms_match_research_draft(world):
    draft = b.load_draft("rooms.json")[world["name"]]["rooms"]
    assert [r["id"] for r in world["rooms"]] == [r["id"] for r in draft]


@per_world
def test_room_cells_unique(world):
    cells = Counter((r["col"], r["row"]) for r in world["rooms"])
    assert [c for c, n in cells.items() if n > 1] == []
    assert all(r["col"] >= 0 and r["row"] >= 0 for r in world["rooms"])


@pytest.mark.parametrize("name", [w for w in EXPECTED_WORLDS if w != "End of the World"])
def test_small_worlds_fit_four_columns(name):
    world = next(w for w in WORLD_LIST if w["name"] == name)
    assert max(r["col"] for r in world["rooms"]) <= 3


@per_world
def test_same_name_rooms_carry_their_id(world):
    labels = [r["name"] for r in world["rooms"]]
    assert len(labels) == len(set(labels))
    draft = b.load_draft("rooms.json")[world["name"]]["rooms"]
    base = Counter(r["name"] for r in draft)
    for d, r in zip(draft, world["rooms"]):
        want = f'{d["name"]} ({d["id"]})' if base[d["name"]] > 1 else d["name"]
        assert r["name"] == want


@per_world
def test_edges_join_existing_rooms(world):
    ids = {r["id"] for r in world["rooms"]}
    for a, b_ in world["edges"]:
        assert a in ids and b_ in ids and a != b_
    assert len({tuple(e) for e in world["edges"]}) == len(world["edges"])


@per_world
def test_edges_come_from_the_draft_only(world):
    adj = b.load_draft("rooms.json")[world["name"]]["adjacency"]
    draft = {tuple(sorted(e)) for e in adj["edges"]}
    assert {tuple(e) for e in world["edges"]} == draft
    assert world["edgesConfidence"] == adj["confidence"]
    assert world["edgesConfidence"] in CONFIDENCE


@per_world
def test_edges_do_not_pass_through_other_rooms(world):
    cell = {r["id"]: (r["col"], r["row"]) for r in world["rooms"]}
    for a, b_ in world["edges"]:
        (x1, y1), (x2, y2) = cell[a], cell[b_]
        for rid, (x, y) in cell.items():
            if rid in (a, b_):
                continue
            collinear = (x2 - x1) * (y - y1) == (y2 - y1) * (x - x1)
            between = min(x1, x2) <= x <= max(x1, x2) and min(y1, y2) <= y <= max(y1, y2)
            assert not (collinear and between), f"edge {a}-{b_} runs through room {rid}"


@per_world
def test_rooms_carry_confidence(world):
    assert all(r["confidence"] in CONFIDENCE for r in world["rooms"])


# --- story steps ----------------------------------------------------------


@per_world
def test_story_steps_reference_valid_rooms_and_watched_offset(world):
    story = world.get("story")
    if story is None:
        assert world["name"] == "Disney Castle"
        return
    assert story["confidence"] in CONFIDENCE
    assert in_spans(story["offset"], world["watch"])
    room_ids = {r["id"] for r in world["rooms"]}
    prev_below = 0
    for step in story["steps"]:
        assert step["below"] > prev_below
        prev_below = step["below"]
        assert isinstance(step["hint"], str) and step["hint"]
        if step["nextRoom"] is not None:
            assert step["nextRoom"] in room_ids
        assert set(step["lockedRooms"]).issubset(room_ids)


# --- chests and watch spans -----------------------------------------------


@per_world
def test_every_chest_room_exists(world):
    ids = {r["id"] for r in world["rooms"]}
    assert all(c["room"] in ids for c in world["chests"])


@per_world
def test_chest_has_exactly_one_flag_kind(world):
    for c in world["chests"]:
        kinds = [k for k in ("bit", "atLeast") if k in c]
        assert len(kinds) == 1, c["name"]
        if "bit" in c:
            assert 0 <= c["bit"] <= 7
        else:
            assert 1 <= c["atLeast"] <= 255
        assert c["confidence"] in CONFIDENCE
        assert c["roomConfidence"] in CONFIDENCE
        if c["contents"] is not None:
            assert c["contentsConfidence"] in CONFIDENCE


def test_both_flag_kinds_are_present():
    hb = next(w for w in WORLD_LIST if w["name"] == "Hollow Bastion")
    emblem = [c for c in hb["chests"] if "atLeast" in c]
    assert [(c["offset"], c["atLeast"]) for c in emblem] == [(0x2DEB20F, 2)]
    nl = next(w for w in WORLD_LIST if w["name"] == "Neverland")
    aero = next(c for c in nl["chests"] if c["name"] == "Neverland Hold Aero Chest")
    assert (aero["offset"], aero["bit"]) == (0x2DEB1C2, 1)


@per_world
def test_every_chest_byte_is_watched(world):
    for c in world["chests"]:
        assert in_spans(chest_byte(c), world["watch"]), c["name"]


@per_world
def test_watch_spans_within_limits(world):
    spans = world["watch"]
    assert all(1 <= s["length"] <= MAX_SPAN for s in spans)
    assert sum(s["length"] for s in spans) <= MAX_TOTAL
    # Spans are sorted and disjoint.
    ends = [(s["offset"], s["offset"] + s["length"]) for s in spans]
    assert ends == sorted(ends)
    assert all(a[1] <= b_[0] for a, b_ in zip(ends, ends[1:]))


@per_world
def test_watch_spans_are_tight(world):
    # Every span starts and ends on a watched byte (nothing wasted at the edges).
    target_bytes = watched_bytes(world)
    for s in world["watch"]:
        assert s["offset"] in target_bytes
        assert s["offset"] + s["length"] - 1 in target_bytes


@per_world
def test_world_watch_plus_party_fits_one_kh1_watch(world):
    regions = world["watch"] + b.party_regions(PARTY)
    assert len(regions) <= MAX_REGIONS
    assert sum(r["length"] for r in regions) <= MAX_TOTAL
    assert all(1 <= r["length"] <= MAX_SPAN for r in regions)


def test_cover_spans_splits_far_bytes():
    assert b.cover_spans([10, 12, 10 + 255, 10 + 256]) == [
        {"offset": 10, "length": 256}, {"offset": 266, "length": 1}]
    assert b.cover_spans([5]) == [{"offset": 5, "length": 1}]


# --- party ----------------------------------------------------------------


def test_party_matches_live_check():
    bb = PARTY["battleBlock"]
    assert (bb["offset"], bb["stride"], bb["members"]) == (0x2D5CC4C, 0x100, 3)
    assert bb["fields"] == {
        "hp": {"at": 0, "width": 4}, "maxHp": {"at": 4, "width": 4},
        "mp": {"at": 8, "width": 4}, "maxMp": {"at": 12, "width": 4}}
    assert bb["confidence"] == "live"
    slots = PARTY["slots"]
    assert (slots["offset"], slots["length"], slots["confidence"]) == (0x2DE97EF, 2, "live")
    names = PARTY["names"]
    assert names == {
        "0": "Sora", "1": "Donald", "2": "Goofy", "3": "Tarzan", "4": "Pooh",
        "5": "Aladdin", "6": "Ariel", "7": "Jack", "8": "Peter Pan", "9": "Beast",
    }
    assert set(PARTY["namesConfidence"]) == set(names)
    assert all(v in CONFIDENCE for v in PARTY["namesConfidence"].values())


def test_party_regions():
    assert b.party_regions(PARTY) == [
        {"offset": 0x2D5CC4C, "length": 16},
        {"offset": 0x2D5CD4C, "length": 16},
        {"offset": 0x2D5CE4C, "length": 16},
        {"offset": 0x2DE9364, "length": 113},
        {"offset": 0x2DE9893, "length": 111},
        {"offset": 0x2DEA760, "length": 20},
        {"offset": 0x2DEAA63, "length": 13},
        {"offset": 0x2DE97EF, "length": 155},
        {"offset": 0x2DE9BA4, "length": 3},
        {"offset": 0x4D8632, "length": 1},
        {"offset": 0x2852790, "length": 0x28},
    ]


# --- M3 actions -------------------------------------------------------------


def test_m3_shortcuts_and_swap():
    assert PARTY["shortcuts"] == {"offset": 0x2DE9BA4, "length": 3, "empty": 0xFF, "confidence": "live"}
    assert PARTY["swap"] == {"offset": 0x4D8632, "length": 1, "confidence": "live"}


def test_m3_command_menu_covers_its_offsets():
    m = PARTY["commandMenu"]
    assert (m["typeOffset"], m["cursorOffset"], m["partyHoverOffset"], m["itemHoverOffset"], m["length"]) == (
        0x2852790, 0x2852794, 0x28527A4, 0x28527B4, 0x28)
    assert m["confidence"] == "live"
    for k in ("typeOffset", "cursorOffset", "partyHoverOffset", "itemHoverOffset"):
        assert m["typeOffset"] <= m[k] < m["typeOffset"] + m["length"], k
    assert m["targetPickerType"] == 4
    assert m["shortcutMenuType"] == 5


def test_m3_buttons():
    btn = PARTY["buttons"]
    assert btn["shortcutOpenMask"] == 0x04
    assert btn["shortcutMasks"] == [0x14, 0x84, 0x44]
    assert btn["shortcutByte"] == 1 and btn["faceByte"] == 1 and btn["dpadByte"] == 0
    assert btn["confirm"] == {"0": 0x40, "1": 0x20}
    assert btn["cancel"] == {"0": 0x20, "1": 0x40}
    assert btn["dpadDown"] == 0x40
    assert btn["shortcutConfidence"] == "live" and btn["confidence"] == "live"
    # One shortcut per slot, and the confirm button is the other face button from cancel under either swap.
    assert len(btn["shortcutMasks"]) == PARTY["shortcuts"]["length"]
    assert all(btn["confirm"][k] != btn["cancel"][k] for k in ("0", "1"))


def test_m3_confidences_are_known_values():
    for key in ("shortcuts", "swap", "commandMenu", "buttons"):
        assert PARTY[key]["confidence"] in CONFIDENCE, key


# --- story thresholds (reviewed tables from 4fac287) ------------------------

REVIEWED = json.loads((Path(__file__).parent / "fixtures/story_thresholds_4fac287.json").read_text(encoding="utf-8"))
REVIEWED_WORLDS = {"Neverland": "neverland", "Hollow Bastion": "hollow_bastion",
                   "End of the World": "end_of_the_world"}
STORY_DRAFT = b.load_draft("story_flags.json")


def table_values(table):
    """Every byte value named in a threshold table's labels ("0x17/0x1E", "0x28-0x32", "<=0x0A")."""
    return {int(h, 16) for label, _, _ in table["thresholds"] for h in re.findall(r"0x[0-9A-Fa-f]+", label)}


@per_world
def test_story_thresholds_strictly_increasing(world):
    story = world.get("story")
    if story is None:
        return
    belows = [s["below"] for s in story["steps"]]
    assert belows == sorted(set(belows)), belows
    assert all(1 <= v <= 256 for v in belows)


def test_reviewed_threshold_tables_are_restored():
    for key in REVIEWED_WORLDS.values():
        assert STORY_DRAFT[key] == REVIEWED[key], key


@pytest.mark.parametrize("name", sorted(REVIEWED_WORLDS))
def test_late_world_thresholds_match_reviewed_table(name):
    world = next(w for w in WORLD_LIST if w["name"] == name)
    allowed = table_values(REVIEWED[REVIEWED_WORLDS[name]])
    steps = world["story"]["steps"]
    assert steps[-1]["below"] == 256  # terminal "complete" step
    for s in steps[:-1]:
        assert s["below"] in allowed, (name, s["below"], s["hint"])
        assert s["confidence"] == "source" and s["source"], (name, s["below"])


def test_hollow_bastion_hints_follow_the_table():
    hb = next(w for w in WORLD_LIST if w["name"] == "Hollow Bastion")
    by_below = {s["below"]: s["hint"] for s in hb["story"]["steps"]}
    assert "Riku" in by_below[0x32]
    assert "Maleficent" in by_below[0x5A] and "Dragon" not in by_below[0x5A]
    assert "Dragon Maleficent" in by_below[0x6E]
    assert "Riku" in by_below[0x82]
    assert "Behemoth" in by_below[0xB9]
    assert "Princesses" in by_below[0xC3]


@per_world
def test_story_steps_without_citation_are_guesses(world):
    story = world.get("story")
    if story is None:
        return
    for s in story["steps"]:
        assert s["confidence"] in CONFIDENCE
        if s["confidence"] != "guess":
            assert s.get("source"), (world["name"], s["below"])
