#!/usr/bin/env python3
"""Prepare a PC-built Tale of Two Wastelands directory for AYN Thor (GameNative / Winlator).

Applies Snapdragon 8 Gen 2 / Adreno 740 GPU + FEXCore 32-bit performance tuning across
FalloutPrefs.ini, FalloutCustom.ini, NVTF.ini, nvse_stewie_tweaks.ini, nvse_config.ini,
and dxvk.conf, drops the one-click container setup script (`ttw_thor_setup.bat`), and
optionally removes `.vortex_backup` duplicate archives (~6+ GB).
"""

from __future__ import annotations

import argparse
import re
import shutil
from pathlib import Path

PREFS_OVERRIDES: dict[str, dict[str, str]] = {
    "Display": {
        "iSize W": "1920",
        "iSize H": "1080",
        "bFull Screen": "1",
        "iPresentInterval": "0",
        "iMultiSample": "0",
        "iWaterMultisamples": "1",
        "bDrawShadows": "1",
        "bDoActorShadows": "1",
        "iActorShadowCount": "2",
        "iActorShadowCountInt": "2",
        "iActorShadowCountExt": "1",
        "iActorShadowIntMax": "2",
        "iActorShadowExtMax": "1",
        "bDoCanopyShadowPass": "0",
        "iShadowMapResolution": "512",
        "iShadowFilter": "1",
        "iMaxDecalsPerFrame": "5",
        # GPU relief for Adreno 740 at 1080p: no transparency AA, cheaper anisotropic filtering.
        "bTransparencyMultisampling": "0",
        "iMaxAnisotropy": "4",
        # Drop the extra shadow passes (alpha-tested grass/trees are worst-case for Adreno binning).
        "bShadowsOnGrass": "0",
        "bActorSelfShadowing": "0",
        "bTreesReceiveShadows": "0",
        "bDrawLandShadows": "0",
        "bDoStaticAndArchShadows": "0",
        "fShadowLODStartFade": "200",
        "fSpecularLODStartFade": "1000",
        "fLightLODStartFade": "1000",
        "bDynamicWindowReflections": "0",
        "bSkinnedDecals": "0",
    },
    "LOD": {
        "fLODFadeOutMultItems": "10",
        "fLODFadeOutMultObjects": "10",
        "fLODFadeOutMultActors": "10",
    },
    "Water": {
        "bUseWaterReflections": "0",
        "bUseWaterRefractions": "0",
        "bUseWaterReflectionBlur": "0",
        "iWaterBlurAmount": "0",
        "bUseWaterDepth": "1",
        "iWaterReflectWidth": "256",
        "iWaterReflectHeight": "256",
        "bUseWaterHiRes": "0",
        "bUseWaterDisplacements": "0",
    },
    "Grass": {
        "iMinGrassSize": "100",
        "fGrassStartFadeDistance": "3500",
    },
    "Decals": {
        "fDecalLifetime": "10",
    },
    "TerrainManager": {
        "fBlockLevel0Distance": "20000",
        "fBlockLevel1Distance": "35000",
    },
    "ImageSpace": {
        "bDoDepthOfField": "0",
    },
}

CUSTOM_OVERRIDES: dict[str, dict[str, str]] = {
    "General": {
        "bUseThreadedAI": "1",
        "iNumHWThreads": "3",
        "bPreemptivelyUnloadCells": "0",
        "bAlwaysActive": "1",
        "SIntroMovie": "",
    },
    "HAVOK": {
        "iNumHavokThreads": "1",
    },
    "Audio": {
        "bMultiThreadAudio": "1",
        "bUseAudioDebugInformation": "0",
        "iAudioCacheSize": "16384",
        "iMaxSizeForCachedSound": "2048",
    },
    "Display": {
        "bFull Screen": "1",
        "iPresentInterval": "0",
        "iMultiSample": "0",
        "bDrawShadows": "1",
        "bDoActorShadows": "1",
        "iActorShadowCountInt": "2",
        "iActorShadowCountExt": "1",
    },
    "Grass": {
        "fGrassStartFadeDistance": "3500",
    },
    "BlurShader": {
        "bUseBlurShader": "0",
    },
}

NVTF_OVERRIDES: dict[str, dict[str, str]] = {
    "Main": {
        "bGTCFix": "1",
        "bFastExit": "1",
        "bRedoHashtables": "1",
        "bModifyDirectXBehavior": "1",
        "bEnableThreadingTweaks": "1",
    },
    "Hashtables": {
        "bResizeHashtables": "1",
    },
    "GTC": {
        "bFPSFix": "1",
    },
    "FPSFix": {
        "bFPSFix": "1",
        "iMaxFPSTolerance": "120",
        "fMaxTimeLowerBoundary": "0.0175",
    },
    "DirectX": {
        "bUseDefaultPoolForTextures": "1",
        "bToggleTripleBuffering": "0",
    },
    "ThreadingTweaks": {
        "iReplaceTextureCreationLocks": "1",
        "bAddPauseToSpinLocks": "1",
    },
}

STEWIE_OVERRIDES: dict[str, dict[str, str]] = {
    "Tweaks": {
        "bDisableHitShader": "1",
        "bDisableExplosionInFaceIMOD": "1",
        "bPreventAutosaveInCombat": "1",
        "bWeaponDamageStagesFix": "0",
    },
}

NVSE_CONFIG_OVERRIDES: dict[str, dict[str, str]] = {
    "Logging": {
        "EnableGameErrorLog": "0",
    },
}

DXVK_CONF_TEXT = """# Handheld DXVK configuration for Fallout: New Vegas / TTW on Snapdragon (Turnip)
# Single frame-rate cap (keep iPresentInterval=0 and GameNative limiter off to avoid judder).
d3d9.maxFrameRate = 60
dxgi.maxFrameRate = 60
dxvk.numCompilerThreads = 3
# Two queued frames: latency 1 serialises CPU/GPU at ~96% GPU and costs frames under FEX.
d3d9.maxFrameLatency = 2
dxgi.maxFrameLatency = 2
# Never force MSAA on the swapchain.
d3d9.forceSwapchainMSAA = 0
# Enforce 4x AF regardless of the game's iMaxAnisotropy handling.
d3d9.samplerAnisotropy = 4
"""

_SECTION_RE = re.compile(r"^\s*\[([^\]]+)\]\s*(?:[;#].*)?$")
_KV_RE = re.compile(r"^(\s*)([^=;#\s][^=]*?)(\s*=\s*)(.*)$")


def _split_inline_comment(rest: str) -> str:
    """Return any trailing inline `; comment` suffix, preserving leading spaces before `;`."""
    m = re.search(r"(\s+;.*)$", rest)
    return m.group(1) if m else ""


def update_ini_file(path: Path, overrides: dict[str, dict[str, str]], create: bool = False) -> None:
    """Update INI sections/keys case-insensitively while preserving comments and formatting."""
    if not path.exists():
        if not create:
            return
        path.parent.mkdir(parents=True, exist_ok=True)
        lines: list[str] = []
    else:
        backup = path.with_suffix(path.suffix + ".bak")
        if not backup.exists():
            shutil.copy2(path, backup)
        raw = path.read_text(encoding="utf-8-sig")
        lines = raw.splitlines()

    # Case-insensitive lookup: section_lower -> (canonical_name, {key_lower: (canonical_key, val)})
    pending: dict[str, tuple[str, dict[str, tuple[str, str]]]] = {}
    for sec, kvs in overrides.items():
        pending[sec.lower()] = (sec, {k.lower(): (k, v) for k, v in kvs.items()})

    out: list[str] = []
    cur_sec_l: str | None = None

    def flush_section(sec_l: str | None) -> None:
        if sec_l and sec_l in pending:
            _, rem = pending.pop(sec_l)
            for k, v in rem.values():
                out.append(f"{k}={v}")

    for line in lines:
        sm = _SECTION_RE.match(line)
        if sm:
            flush_section(cur_sec_l)
            cur_sec_l = sm.group(1).strip().lower()
            out.append(line)
            continue
        if cur_sec_l and cur_sec_l in pending:
            km = _KV_RE.match(line)
            if km:
                indent, key_raw, eq, rest = km.groups()
                key_l = key_raw.strip().lower()
                _, rem = pending[cur_sec_l]
                if key_l in rem:
                    _, new_val = rem.pop(key_l)
                    comment = _split_inline_comment(rest)
                    out.append(f"{indent}{key_raw.strip()}{eq}{new_val}{comment}")
                    continue
        out.append(line)

    flush_section(cur_sec_l)
    for _, (sec_name, rem) in pending.items():
        if out and out[-1].strip():
            out.append("")
        out.append(f"[{sec_name}]")
        for k, v in rem.values():
            out.append(f"{k}={v}")

    content = "\r\n".join(out) + "\r\n"
    path.write_bytes(content.encode("utf-8"))


def prepare_tree(root: Path, prune_vortex_backups: bool = False) -> dict[str, int]:
    """Tune configs inside `root` (Fallout: New Vegas folder) and return summary counts."""
    if not root.is_dir():
        raise FileNotFoundError(f"Game directory not found: {root}")

    config_dir = root / "config"
    update_ini_file(config_dir / "FalloutPrefs.ini", PREFS_OVERRIDES, create=False)
    update_ini_file(config_dir / "FalloutCustom.ini", CUSTOM_OVERRIDES, create=True)
    plugins_dir = root / "Data" / "NVSE" / "Plugins"
    update_ini_file(plugins_dir / "NVTF.ini", NVTF_OVERRIDES, create=False)
    update_ini_file(plugins_dir / "nvse_stewie_tweaks.ini", STEWIE_OVERRIDES, create=False)
    update_ini_file(root / "Data" / "NVSE" / "nvse_config.ini", NVSE_CONFIG_OVERRIDES, create=False)

    dxvk_path = root / "dxvk.conf"
    if dxvk_path.exists():
        dxvk_bak = root / "dxvk.conf.bak"
        if not dxvk_bak.exists():
            shutil.copy2(dxvk_path, dxvk_bak)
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
