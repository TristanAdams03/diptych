#!/usr/bin/env python3
"""Prepare a PC-built Tale of Two Wastelands directory for AYN Thor (GameNative / Winlator).

Applies Snapdragon 8 Gen 2 / Adreno 740 GPU + Box64/FEX performance tuning across
FalloutPrefs.ini, FalloutCustom.ini, NVTF.ini, and dxvk.conf, drops the one-click
container setup script (`ttw_thor_setup.bat`) next to FalloutNV.exe, and optionally
removes `.vortex_backup` duplicate archives (~6+ GB).
"""

from __future__ import annotations

import argparse
import configparser
import shutil
from pathlib import Path

PREFS_OVERRIDES: dict[str, dict[str, str]] = {
    "Display": {
        "iSize W": "1280",
        "iSize H": "720",
        "bFull Screen": "1",
        "iPresentInterval": "1",
        "iMultiSample": "0",
        "iWaterMultisamples": "0",
        "bDrawShadows": "0",
        "bDoActorShadows": "0",
        "iActorShadowCount": "0",
        "iActorShadowCountInt": "0",
        "iActorShadowCountExt": "0",
        "iActorShadowIntMax": "0",
        "iActorShadowExtMax": "0",
        "bDoCanopyShadowPass": "0",
        "iShadowMapResolution": "256",
        "iShadowFilter": "0",
        "iMaxDecalsPerFrame": "4",
    },
    "Water": {
        "bUseWaterReflections": "0",
        "bUseWaterRefractions": "0",
        "bUseWaterReflectionBlur": "0",
        "iWaterBlurAmount": "0",
        "bUseWaterDepth": "0",
        "iWaterReflectWidth": "256",
        "iWaterReflectHeight": "256",
    },
    "Grass": {
        "fGrassStartFadeDistance": "4000",
    },
    "Imagespace": {
        "bDoDepthOfField": "0",
    },
}

CUSTOM_OVERRIDES: dict[str, dict[str, str]] = {
    "General": {
        "bUseThreadedAI": "1",
        "iNumHWThreads": "3",
        "bPreemptivelyUnloadCells": "1",
        "bAlwaysActive": "1",
        "SIntroMovie": "",
    },
    "HAVOK": {
        "iNumHavokThreads": "2",
    },
    "Audio": {
        "bMultiThreadAudio": "1",
        "bUseAudioDebugInformation": "0",
        "iAudioCacheSize": "16384",
        "iMaxSizeForCachedSound": "2048",
    },
    "Display": {
        "bFull Screen": "1",
        "iPresentInterval": "1",
        "iMultiSample": "0",
        "bDrawShadows": "0",
        "bDoActorShadows": "0",
        "iActorShadowCountInt": "0",
        "iActorShadowCountExt": "0",
    },
    "Grass": {
        "fGrassStartFadeDistance": "4000",
    },
    "BlurShader": {
        "bUseBlurShader": "0",
    },
}

NVTF_OVERRIDES: dict[str, dict[str, str]] = {
    "Main": {
        "bModifyDirectXBehavior": "1",
    },
    "ThreadingTweaks": {
        "bAddPauseToSpinLocks": "0",
    },
    "DirectX": {
        "bUseDefaultPoolForTextures": "1",
    },
}

DXVK_CONF_TEXT = """# Handheld DXVK configuration for Fallout: New Vegas / TTW on Snapdragon (Turnip)
d3d9.maxFrameRate = 60
d3d9.presentInterval = 1
dxvk.numCompilerThreads = 4
"""


def update_ini_file(path: Path, overrides: dict[str, dict[str, str]], create: bool = False) -> None:
    """Update INI sections/keys while preserving case and creating backups once."""
    if not path.exists():
        if not create:
            return
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("", encoding="utf-8")
    else:
        backup = path.with_suffix(path.suffix + ".bak")
        if not backup.exists():
            shutil.copy2(path, backup)

    cp = configparser.ConfigParser(interpolation=None, strict=False, comment_prefixes=(";", "#"))
    cp.optionxform = str  # preserve original casing
    cp.read(path, encoding="utf-8-sig")
    for section, pairs in overrides.items():
        if not cp.has_section(section):
            cp.add_section(section)
        for key, val in pairs.items():
            cp.set(section, key, val)

    with path.open("w", encoding="utf-8", newline="\r\n") as fh:
        cp.write(fh, space_around_delimiters=False)


def prepare_tree(root: Path, prune_vortex_backups: bool = False) -> dict[str, int]:
    """Tune configs inside `root` (Fallout: New Vegas folder) and return summary counts."""
    if not root.is_dir():
        raise FileNotFoundError(f"Game directory not found: {root}")

    config_dir = root / "config"
    update_ini_file(config_dir / "FalloutPrefs.ini", PREFS_OVERRIDES, create=False)
    update_ini_file(config_dir / "FalloutCustom.ini", CUSTOM_OVERRIDES, create=True)
    update_ini_file(root / "Data" / "NVSE" / "Plugins" / "NVTF.ini", NVTF_OVERRIDES, create=False)

    dxvk_path = root / "dxvk.conf"
    if not dxvk_path.exists():
        dxvk_path.write_text(DXVK_CONF_TEXT, encoding="utf-8", newline="\n")

    bat_src = Path(__file__).with_name("ttw_thor_setup.bat")
    if bat_src.exists():
        shutil.copy2(bat_src, root / "ttw_thor_setup.bat")

    removed = 0
    saved_bytes = 0
    if prune_vortex_backups:
        for bak in root.rglob("*.vortex_backup"):
            if bak.is_file():
                saved_bytes += bak.stat().st_size
                bak.unlink()
                removed += 1

    return {"vortex_backups_removed": removed, "saved_bytes": saved_bytes}


def main() -> int:
    parser = argparse.ArgumentParser(description="Optimize a TTW / Fallout: New Vegas directory for AYN Thor.")
    parser.add_argument("game_root", type=Path, help="Path to Fallout: New Vegas root directory")
    parser.add_argument(
        "--prune-vortex-backups",
        action="store_true",
        help="Delete *.vortex_backup duplicate files inside the game folder",
    )
    args = parser.parse_args()
    res = prepare_tree(args.game_root, prune_vortex_backups=args.prune_vortex_backups)
    mb = res["saved_bytes"] / (1024 * 1024)
    print(f"Prepared {args.game_root} (pruned {res['vortex_backups_removed']} .vortex_backup files, freed {mb:.1f} MiB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
