#!/usr/bin/env python3
"""One-command PC-to-Thor packager for a PC-built Tale of Two Wastelands folder.

Steps (each optional except 1 and 3):
  1. prepare_ttw_thor.prepare_tree(): handheld INI/NVTF/xNVSE/dxvk.conf tuning + setup .bat.
  2. --uncompress-bsas: rewrite Data/*.bsa uncompressed (bsa_unpack.py) so cell loads do not
     run zlib under FEX emulation.
  3. Write gamenative_thor_profile.json (reference container settings) and
     thor_manifest.sha256 (sha256sum -c compatible) into the game root.
  4. --adb-push SERIAL: stream the folder to the device as one tar over `adb exec-in` (fast,
     skips *.bak / *.vortex_backup) and verify every file's sha256 on the device.

Pure stdlib; runs on Windows, Linux, or Termux (where step 4 is not needed).
"""

from __future__ import annotations

import argparse
import fnmatch
import hashlib
import json
import shlex
import subprocess
import tarfile
from pathlib import Path, PurePosixPath
from typing import Callable

import bsa_unpack
from prepare_ttw_thor import GAMENATIVE_DXVK_CONFIG, prepare_tree

PROFILE_NAME = "gamenative_thor_profile.json"
MANIFEST_NAME = "thor_manifest.sha256"
DEFAULT_REMOTE_DIR = "/sdcard/Games/TTW"

# Never shipped to the device: backups made by this toolchain, Vortex leftovers, temp files.
EXCLUDE_PATTERNS = ("*.bak", "*.vortex_backup", "*" + bsa_unpack.TMP_SUFFIX, MANIFEST_NAME)

THOR_CPU_LIST = "3,4,5,6,7"  # Snapdragon 8 Gen 2: 0-2 are Cortex-A510 little cores


def build_profile() -> dict:
    """Reference GameNative container settings for TTW on the AYN Thor (Snapdragon 8 Gen 2).

    Field names follow GameNative/Winlator container settings. This is a checklist to apply in
    the container settings screen, not a guaranteed import format.
    """
    env = {
        # GameNative ignores the game-root dxvk.conf (DXVK_CONFIG_FILE points elsewhere), so the DXVK
        # options travel in DXVK_CONFIG (with a no-burst d3d9.maxFrameRate=60 safety cap). GameNative's FPS
        # limiter stays OFF: the ttw_dualscreen plugin paces at the panel's real 59.7477 Hz.
        "DXVK_CONFIG": GAMENATIVE_DXVK_CONFIG,
        "WINEESYNC": "1",
    }
    return {
        "schema": "diptych-thor-profile/1",
        "note": (
            "Reference settings for GameNative > Container settings. Quick Menu FPS limiter OFF: the "
            "ttw_dualscreen plugin paces at the panel's real 59.7477 Hz ([Pacing] FrameCapHz) and "
            "DXVK_CONFIG carries d3d9.maxFrameRate=60 as a no-burst safety cap (no DXVK_FRAME_RATE, "
            "iPresentInterval=0). "
            "Render 1600x900 (matches FalloutPrefs iSize) and upscale with Quick Menu > Screen Effects > FSR."
        ),
        "name": "TTW - AYN Thor",
        "executable": "nvse_loader.exe",
        "executableNotes": "Epic copies and 4GB-patched Steam/GOG exes: use FalloutNV.exe",
        "screenSize": "1600x900",
        "screenEffects": "Quick Menu > Screen Effects > FSR, sharpness 3/5",
        "wineVersion": "proton-10.0-arm64ec-2",
        "graphicsDriver": "turnip",
        "dxwrapper": "dxvk",
        "winComponents": "direct3d=0 (Builtin Wine): Wine's D3DX loads textures ~3x faster than native x86 D3DX under FEX",
        "dxvkVersion": "2.6.1-gplasync",
        "emulator32": "FEXCore",
        "fexcorePreset": "Intermediate",
        "box64Preset": "Compatibility",
        "cpuList": THOR_CPU_LIST,
        "cpuListWoW64": THOR_CPU_LIST,
        "fpsLimiter": False,  # Quick Menu FPS limiter OFF: plugin [Pacing] FrameCapHz paces instead
        "fpsLimiterTarget": 60,
        "envVars": " ".join(f"{k}={v}" for k, v in env.items()),
    }


def write_profile(path: Path) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(build_profile(), indent=2) + "\n", encoding="utf-8", newline="\n")
    return path


def _excluded(rel: str) -> bool:
    name = PurePosixPath(rel).name.lower()
    return any(fnmatch.fnmatchcase(name, pat.lower()) for pat in EXCLUDE_PATTERNS)


def iter_package_files(root: Path) -> list[str]:
    """Relative POSIX paths of every file that ships to the device, sorted."""
    out = []
    for p in root.rglob("*"):
        if p.is_file() and not p.is_symlink():
            rel = p.relative_to(root).as_posix()
            if not _excluded(rel):
                out.append(rel)
    return sorted(out)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def build_manifest(root: Path) -> dict[str, str]:
    return {rel: sha256_file(root / rel) for rel in iter_package_files(root)}


def write_manifest(root: Path, manifest: dict[str, str]) -> Path:
    """`<sha256>  ./<path>` lines; check on device with `cd <dir> && sha256sum -c thor_manifest.sha256`."""
    path = root / MANIFEST_NAME
    lines = [f"{digest}  ./{rel}\n" for rel, digest in sorted(manifest.items())]
    path.write_text("".join(lines), encoding="utf-8", newline="\n")
    return path


def parse_sha256sum_output(text: str) -> dict[str, str]:
    """Parse `sha256sum` lines (`<hex>  ./rel/path` or `<hex> *path`) into {rel: hex}."""
    out = {}
    for line in text.splitlines():
        line = line.rstrip("\r")
        if len(line) < 66 or line[64] != " ":
            continue
        digest, rest = line[:64].lower(), line[65:]
        if rest.startswith((" ", "*")):
            rest = rest[1:]
        if rest.startswith("./"):
            rest = rest[2:]
        out[rest] = digest
    return out


def compare_manifests(expected: dict[str, str], actual: dict[str, str]) -> tuple[list[str], list[str]]:
    missing = sorted(r for r in expected if r not in actual)
    mismatched = sorted(r for r in expected if r in actual and actual[r] != expected[r])
    return missing, mismatched


Runner = Callable[..., subprocess.CompletedProcess]


def adb_push(
    root: Path,
    serial: str,
    manifest: dict[str, str],
    remote_dir: str = DEFAULT_REMOTE_DIR,
    adb: str = "adb",
    verify: bool = True,
    popen: Callable[..., subprocess.Popen] = subprocess.Popen,
    run: Runner = subprocess.run,
    log=print,
) -> dict[str, list[str]]:
    """Stream `root` to `remote_dir` on the device as one tar, then sha256-verify every file."""
    q = shlex.quote(remote_dir.rstrip("/") or "/")
    files = iter_package_files(root)
    if (root / MANIFEST_NAME).exists():
        files.append(MANIFEST_NAME)
    log(f"adb: streaming {len(files)} files to {serial}:{remote_dir} ...")
    proc = popen([adb, "-s", serial, "exec-in", f"mkdir -p {q} && tar -xf - -C {q}"], stdin=subprocess.PIPE)
    try:
        with tarfile.open(fileobj=proc.stdin, mode="w|", format=tarfile.PAX_FORMAT) as tar:
            for rel in files:
                info = tar.gettarinfo(str(root / rel), arcname=rel)
                info.uid = info.gid = 0
                info.uname = info.gname = ""
                info.mode = 0o644
                with (root / rel).open("rb") as fh:
                    tar.addfile(info, fh)
    finally:
        if proc.stdin:
            proc.stdin.close()
        rc = proc.wait()
    if rc != 0:
        raise RuntimeError(f"adb exec-in tar failed with exit code {rc}")

    if not verify:
        return {"missing": [], "mismatched": []}
    log("adb: hashing files on the device (this can take a few minutes) ...")
    res = run(
        [adb, "-s", serial, "shell", f"cd {q} && find . -type f -exec sha256sum {{}} +"],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if res.returncode != 0:
        raise RuntimeError(f"on-device sha256sum failed: {res.stderr.strip()}")
    missing, mismatched = compare_manifests(manifest, parse_sha256sum_output(res.stdout))
    return {"missing": missing, "mismatched": mismatched}


def package(
    root: Path,
    uncompress_bsas: bool = False,
    bsa_backup: bool = True,
    prune_vortex_backups: bool = False,
    profile_out: Path | None = None,
    adb_serial: str | None = None,
    remote_dir: str = DEFAULT_REMOTE_DIR,
    adb: str = "adb",
    verify: bool = True,
    log=print,
    **adb_kwargs,
) -> dict:
    root = Path(root)
    summary: dict = {"prepare": prepare_tree(root, prune_vortex_backups=prune_vortex_backups)}

    if uncompress_bsas:
        data = root / "Data"
        log(f"BSAs under {data}:")
        results = bsa_unpack.uncompress_tree(data if data.is_dir() else root, backup=bsa_backup, log=log)
        summary["bsas"] = {r.path.name: r.status for r in results}

    summary["profile"] = str(write_profile(root / PROFILE_NAME))
    if profile_out:
        write_profile(Path(profile_out))

    manifest = build_manifest(root)
    summary["manifest"] = str(write_manifest(root, manifest))
    summary["files"] = len(manifest)
    summary["bytes"] = sum((root / rel).stat().st_size for rel in manifest)

    if adb_serial:
        summary["adb"] = adb_push(root, adb_serial, manifest, remote_dir=remote_dir, adb=adb, verify=verify, log=log, **adb_kwargs)
    return summary


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Prepare, package and optionally push a TTW folder to an AYN Thor.")
    ap.add_argument("game_root", type=Path, help="Fallout: New Vegas root folder (the one with FalloutNV.exe)")
    ap.add_argument("--uncompress-bsas", action="store_true", help="rewrite Data/*.bsa uncompressed (more storage, less CPU)")
    ap.add_argument("--no-bsa-backup", action="store_true", help="do not keep <name>.bsa.bak originals")
    ap.add_argument("--prune-vortex-backups", action="store_true", help="delete *.vortex_backup files")
    ap.add_argument("--profile-out", type=Path, help="also write the GameNative profile JSON here")
    ap.add_argument("--adb-push", metavar="SERIAL", help="stream the folder to this adb device and verify sha256")
    ap.add_argument("--remote-dir", default=DEFAULT_REMOTE_DIR, help=f"device folder (default {DEFAULT_REMOTE_DIR})")
    ap.add_argument("--adb", default="adb", help="adb executable")
    ap.add_argument("--skip-verify", action="store_true", help="skip on-device sha256 verification")
    args = ap.parse_args(argv)

    s = package(
        args.game_root,
        uncompress_bsas=args.uncompress_bsas,
        bsa_backup=not args.no_bsa_backup,
        prune_vortex_backups=args.prune_vortex_backups,
        profile_out=args.profile_out,
        adb_serial=args.adb_push,
        remote_dir=args.remote_dir,
        adb=args.adb,
        verify=not args.skip_verify,
    )
    print(f"Profile:  {s['profile']}")
    print(f"Manifest: {s['manifest']} ({s['files']} files, {s['bytes'] / (1 << 30):.2f} GiB)")
    adb_res = s.get("adb")
    if adb_res is None:
        return 0
    if adb_res["missing"] or adb_res["mismatched"]:
        for rel in adb_res["missing"][:20]:
            print(f"  missing on device: {rel}")
        for rel in adb_res["mismatched"][:20]:
            print(f"  sha256 mismatch:   {rel}")
        print(f"FAILED: {len(adb_res['missing'])} missing, {len(adb_res['mismatched'])} mismatched")
        return 1
    print("Device copy verified (sha256)." if not args.skip_verify else "Pushed (verification skipped).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
