import io
import json
import os
import struct
import subprocess
import tarfile
import zlib
from pathlib import Path

import pytest

import bsa_unpack
import package_ttw_thor as pkg
from bsa_unpack import BsaError, iter_files, parse_bsa, uncompress_bsa

FILES = {
    "meshes\\armor": {"vault101.nif": b"NIF" * 400, "empty.nif": b""},
    "textures\\interface": {"pipboy.dds": bytes(range(256)) * 64},
    "sound\\voice": {"line1.ogg": b"OggS" + os.urandom(3000), "line2.ogg": b"OggS" * 10},
}


def write_bsa(
    path: Path,
    folders: dict[str, dict[str, bytes]],
    compressed: bool = True,
    embed_names: bool = False,
    toggled: frozenset[str] = frozenset(),
    version: int = 104,
    extra_flags: int = 0,
) -> None:
    """Minimal FO3/FNV v104 writer laid out like the game's own archives (hashes are dummies)."""
    flags = 0x1 | 0x2 | (0x4 if compressed else 0) | (0x100 if embed_names else 0) | extra_flags
    folder_items = list(folders.items())
    n_files = sum(len(f) for _, f in folder_items)
    folder_names_len = sum(len(n) + 1 for n, _ in folder_items)
    file_names = [name for _, files in folder_items for name in files]
    file_names_len = sum(len(n) + 1 for n in file_names)

    folder_rec_end = 36 + 16 * len(folder_items)
    blocks_len = sum(1 + len(n) + 1 + 16 * len(f) for n, f in folder_items)
    data_pos = folder_rec_end + blocks_len + file_names_len

    folder_recs, blocks, blobs = b"", b"", b""
    block_pos = folder_rec_end
    h = 1
    for folder, files in folder_items:
        folder_recs += struct.pack("<QII", h, len(files), block_pos + file_names_len)
        h += 1
        block = struct.pack("<B", len(folder) + 1) + folder.encode() + b"\x00"
        for name, data in files.items():
            full = f"{folder}\\{name}"
            is_comp = compressed != (full in toggled)
            payload = struct.pack("<I", len(data)) + zlib.compress(data, 9) if is_comp else data
            prefix = (struct.pack("<B", len(full)) + full.encode()) if embed_names else b""
            blob = prefix + payload
            size = len(blob) | (0x40000000 if full in toggled else 0)
            block += struct.pack("<QII", h, size, data_pos + len(blobs))
            h += 1
            blobs += blob
        blocks += block
        block_pos += len(block)
    names = b"".join(n.encode() + b"\x00" for n in file_names)
    header = struct.pack(
        "<4sIIIIIIII", b"BSA\x00", version, 36, flags, len(folder_items), n_files, folder_names_len, file_names_len, 0
    )
    path.write_bytes(header + folder_recs + blocks + names + blobs)


def expected_files(folders=FILES) -> dict[str, bytes]:
    return {f"{d}\\{n}": data for d, files in folders.items() for n, data in files.items()}


@pytest.mark.parametrize("embed", [False, True])
def test_uncompress_round_trip(tmp_path: Path, embed: bool) -> None:
    bsa = tmp_path / "Fallout - Test.bsa"
    write_bsa(bsa, FILES, compressed=True, embed_names=embed)
    original = bsa.read_bytes()
    os.utime(bsa, (1_000_000_000, 1_000_000_000))
    assert dict(iter_files(bsa)) == expected_files()

    res = uncompress_bsa(bsa)
    assert res.status == "uncompressed"
    assert res.files_decompressed == len(expected_files()) == 5
    assert res.new_size == bsa.stat().st_size

    info = parse_bsa(bsa)
    assert info.archive_flags & 0x4 == 0
    assert bool(info.archive_flags & 0x100) == embed
    assert info.compressed_count == 0
    assert all(f.size_field & 0x40000000 == 0 for f in info.files)
    assert dict(iter_files(bsa)) == expected_files()

    raw = bsa.read_bytes()
    assert b"NIF" * 400 in raw  # stored raw now
    if embed:
        name = b"textures\\interface\\pipboy.dds"
        assert bytes([len(name)]) + name + bytes(range(256)) in raw  # bstring prefix kept, then raw data
    # header, folder records, names and hashes are untouched apart from the flags dword
    assert raw[:12] == original[:12] and raw[16:36] == original[16:36]
    assert bsa.stat().st_mtime == 1_000_000_000
    assert (tmp_path / "Fallout - Test.bsa.bak").read_bytes() == original
    assert not list(tmp_path.glob("*.tmp-uncompress"))


def test_already_uncompressed_is_skipped(tmp_path: Path) -> None:
    bsa = tmp_path / "plain.bsa"
    write_bsa(bsa, FILES, compressed=False, embed_names=True)
    before = bsa.read_bytes()
    res = uncompress_bsa(bsa)
    assert res.status == "skipped" and res.reason == "already uncompressed"
    assert bsa.read_bytes() == before
    assert not (tmp_path / "plain.bsa.bak").exists()


def test_v103_flag_0x100_is_not_an_embedded_name(tmp_path: Path) -> None:
    bsa = tmp_path / "oblivion_style.bsa"
    write_bsa(bsa, FILES, version=103, extra_flags=0x100)  # no name prefixes written
    assert parse_bsa(bsa).embeds_names is False
    assert uncompress_bsa(bsa).status == "uncompressed"
    info = parse_bsa(bsa)
    assert info.version == 103 and info.archive_flags & 0x100 and info.compressed_count == 0
    assert dict(iter_files(bsa)) == expected_files()


def test_toggled_files_in_uncompressed_archive(tmp_path: Path) -> None:
    bsa = tmp_path / "mixed.bsa"
    toggled = frozenset({"textures\\interface\\pipboy.dds"})
    write_bsa(bsa, FILES, compressed=False, toggled=toggled)
    assert parse_bsa(bsa).compressed_count == 1
    res = uncompress_bsa(bsa, backup=False)
    assert res.status == "uncompressed" and res.files_decompressed == 1
    assert parse_bsa(bsa).compressed_count == 0
    assert dict(iter_files(bsa)) == expected_files()
    assert not (tmp_path / "mixed.bsa.bak").exists()


def test_existing_backup_is_never_overwritten(tmp_path: Path) -> None:
    bsa = tmp_path / "a.bsa"
    write_bsa(bsa, FILES)
    (tmp_path / "a.bsa.bak").write_bytes(b"pristine")
    uncompress_bsa(bsa)
    assert (tmp_path / "a.bsa.bak").read_bytes() == b"pristine"
    assert parse_bsa(bsa).compressed_count == 0


def test_corrupt_original_size_leaves_archive_untouched(tmp_path: Path) -> None:
    bsa = tmp_path / "bad.bsa"
    write_bsa(bsa, {"meshes": {"a.nif": b"x" * 500}})
    raw = bytearray(bsa.read_bytes())
    off = struct.unpack_from("<I", raw, 36 + 16 + 1 + len("meshes") + 1 + 12)[0]
    struct.pack_into("<I", raw, off, 499)  # lie about the original size
    bsa.write_bytes(bytes(raw))
    with pytest.raises(BsaError):
        uncompress_bsa(bsa)
    assert bsa.read_bytes() == bytes(raw)
    assert not (tmp_path / "bad.bsa.bak").exists()
    assert not list(tmp_path.glob("*.tmp-uncompress"))


def test_rejects_non_fnv_archives(tmp_path: Path) -> None:
    p = tmp_path / "x.bsa"
    p.write_bytes(struct.pack("<4sIIIIIIII", b"BSA\x00", 105, 36, 0, 0, 0, 0, 0, 0))
    with pytest.raises(BsaError, match="not 103/104"):
        parse_bsa(p)
    p.write_bytes(b"BTDX" + bytes(32))
    with pytest.raises(BsaError, match="not a BSA"):
        parse_bsa(p)


def test_size_guard_keeps_archive_compressed(tmp_path: Path, monkeypatch) -> None:
    bsa = tmp_path / "big.bsa"
    write_bsa(bsa, FILES)
    before = bsa.read_bytes()
    monkeypatch.setattr(bsa_unpack, "SAFE_ARCHIVE_LIMIT", 100)
    res = uncompress_bsa(bsa)
    assert res.status == "skipped" and "left compressed" in res.reason
    assert bsa.read_bytes() == before


# ---- package_ttw_thor -----------------------------------------------------------------------


def make_game(root: Path) -> None:
    (root / "config").mkdir(parents=True)
    (root / "config" / "FalloutPrefs.ini").write_text("[Display]\r\niMultiSample=4\r\n", encoding="utf-8")
    (root / "Data" / "NVSE" / "Plugins").mkdir(parents=True)
    (root / "FalloutNV.exe").write_bytes(b"MZ" + bytes(100))
    (root / "Data" / "FalloutNV.esm").write_bytes(b"TES4" + bytes(50))
    (root / "Data" / "Old.esm.vortex_backup").write_bytes(b"junk")
    write_bsa(root / "Data" / "TaleOfTwoWastelands - Main.bsa", FILES, embed_names=True)


class FakeStdin(io.BytesIO):
    def close(self) -> None:
        self.captured = self.getvalue()
        super().close()


class FakeProc:
    def __init__(self) -> None:
        self.stdin = FakeStdin()

    def wait(self) -> int:
        return 0


def test_package_end_to_end_with_fake_adb(tmp_path: Path) -> None:
    root = tmp_path / "FNV"
    make_game(root)
    procs: list[tuple[list[str], FakeProc]] = []

    def fake_popen(cmd, stdin=None):
        p = FakeProc()
        procs.append((cmd, p))
        return p

    device: dict[str, bytes] = {}

    def fake_run(cmd, **kw):
        # Pretend the device extracted the tar, then hash what it holds.
        with tarfile.open(fileobj=io.BytesIO(procs[0][1].stdin.captured), mode="r|") as tar:
            for m in tar:
                device[m.name] = tar.extractfile(m).read()
        import hashlib

        out = "".join(f"{hashlib.sha256(b).hexdigest()}  ./{n}\n" for n, b in device.items())
        return subprocess.CompletedProcess(cmd, 0, stdout=out, stderr="")

    profile_copy = tmp_path / "out" / "profile.json"
    s = pkg.package(
        root,
        uncompress_bsas=True,
        profile_out=profile_copy,
        adb_serial="THOR123",
        remote_dir="/sdcard/Games/My TTW",
        log=lambda *_: None,
        popen=fake_popen,
        run=fake_run,
    )

    assert s["bsas"] == {"TaleOfTwoWastelands - Main.bsa": "uncompressed"}
    assert parse_bsa(root / "Data" / "TaleOfTwoWastelands - Main.bsa").compressed_count == 0
    assert s["adb"] == {"missing": [], "mismatched": []}

    cmd = procs[0][0]
    assert cmd[:4] == ["adb", "-s", "THOR123", "exec-in"]
    assert "'/sdcard/Games/My TTW'" in cmd[4]

    # backups and vortex leftovers never ship; manifest and profile do
    assert not any(n.endswith((".bak", ".vortex_backup")) for n in device)
    assert pkg.MANIFEST_NAME in device and pkg.PROFILE_NAME in device
    assert "Data/TaleOfTwoWastelands - Main.bsa" in device

    profile = json.loads((root / pkg.PROFILE_NAME).read_text(encoding="utf-8"))
    assert profile["cpuListWoW64"] == "3,4,5,6,7"
    assert profile["fexcorePreset"] == "Intermediate"
    assert profile["dxvkVersion"].startswith("2.6") and "gplasync" in profile["dxvkVersion"]
    assert f"DXVK_CONFIG={pkg.GAMENATIVE_DXVK_CONFIG}" in profile["envVars"].split()
    assert "DXVK_FRAME_RATE" not in profile["envVars"]
    assert "d3d9.maxFrameRate=60" in pkg.GAMENATIVE_DXVK_CONFIG  # no-burst safety cap only
    assert profile["fpsLimiter"] is False  # GameNative's CPU pacer bursts; the plugin paces at 59.7477
    assert profile["screenSize"] == "1600x900"
    assert "FSR" in profile["screenEffects"]
    assert json.loads(profile_copy.read_text(encoding="utf-8")) == profile

    manifest = (root / pkg.MANIFEST_NAME).read_text(encoding="utf-8")
    assert "  ./Data/FalloutNV.esm\n" in manifest
    assert ".bak" not in manifest and "vortex_backup" not in manifest
    assert "iMultiSample=0" in (root / "config" / "FalloutPrefs.ini").read_text(encoding="utf-8")


def test_verification_reports_missing_and_mismatched() -> None:
    expected = {"a.esm": "0" * 64, "b.bsa": "1" * 64, "dir/c d.ini": "2" * 64}
    out = f"{'0' * 64}  ./a.esm\n{'f' * 64}  ./b.bsa\n{'2' * 64} *./extra\n"
    missing, mismatched = pkg.compare_manifests(expected, pkg.parse_sha256sum_output(out))
    assert missing == ["dir/c d.ini"]
    assert mismatched == ["b.bsa"]
    assert pkg.parse_sha256sum_output(f"{'A' * 64}  ./dir/c d.ini\r\n") == {"dir/c d.ini": "a" * 64}
