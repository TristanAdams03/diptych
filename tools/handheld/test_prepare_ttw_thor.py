from pathlib import Path

from prepare_ttw_thor import (
    CUSTOM_OVERRIDES,
    GAMENATIVE_DXVK_CONFIG,
    PREFS_OVERRIDES,
    REMOVE,
    THOR_GPU_RELIEF,
    THOR_PANEL_HZ,
    prepare_tree,
    update_ini_file,
)


def _section(text: str, name: str) -> list[str]:
    """Non-blank lines of every `[name]` section (case-insensitive), in file order."""
    out: list[str] = []
    cur = None
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("[") and stripped.endswith("]"):
            cur = stripped[1:-1].strip().lower()
            continue
        if cur == name.lower() and stripped:
            out.append(stripped)
    return out


def test_prepare_tree_tunes_inis_preserves_comments_and_avoids_duplicate_sections(tmp_path: Path) -> None:
    cfg = tmp_path / "config"
    cfg.mkdir()
    (cfg / "FalloutPrefs.ini").write_text(
        "; Prefs header\r\n"
        "[Display]\r\niMultiSample=4\r\niActorShadowCountExt=6\r\niPresentInterval=1\r\n"
        "[Water]\r\nbUseWaterReflections=1\r\n"
        "[ImageSpace]\r\nbDoDepthOfField=1\r\n",
        encoding="utf-8",
    )
    plugins = tmp_path / "Data" / "NVSE" / "Plugins"
    plugins.mkdir(parents=True)
    (plugins / "NVTF.ini").write_text(
        "; NVTF comment\n"
        "[Main]\nbGTCFix = 0 ; keep comment\nbModifyDirectXBehavior = 1\nbEnableThreadingTweaks = 0\n"
        "[GTC]\nbFPSFix = 1\n"
        "[FPSFix]\niMaxFPSTolerance = 59\n"
        "[DirectX]\nbUseDefaultPoolForTextures = 0\n",
        encoding="utf-8",
    )
    (plugins / "nvse_stewie_tweaks.ini").write_text(
        "[Tweaks]\nbDisableHitShader = 0\nbPreventAutosaveInCombat = 0\nbWeaponDamageStagesFix = 0\n",
        encoding="utf-8",
    )
    (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").write_bytes(b"12345")

    res_keep = prepare_tree(tmp_path, prune_vortex_backups=False)
    assert res_keep["vortex_backups_removed"] == 0
    assert (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").exists()
    assert (tmp_path / "ttw_thor_setup.bat").exists()

    dxvk = (tmp_path / "dxvk.conf").read_text(encoding="utf-8")
    assert "d3d9.maxFrameRate = 60" in dxvk
    assert "d3d9.presentInterval" not in dxvk
    assert "dxvk.numCompilerThreads = 3" in dxvk
    assert "d3d9.maxFrameLatency = 2" in dxvk
    assert "d3d9.samplerAnisotropy = 4" in dxvk
    assert "GameNative NEVER reads this file" in dxvk
    assert GAMENATIVE_DXVK_CONFIG in dxvk

    prefs = (cfg / "FalloutPrefs.ini").read_text(encoding="utf-8")
    assert "; Prefs header" in prefs
    assert "iMultiSample=0" in prefs
    assert "iActorShadowCountExt=0" in prefs
    assert "iSize W=1600" in prefs and "iSize H=900" in prefs
    assert "bDrawShadows=0" in prefs
    assert "bUseRefractionShader=0" in prefs
    assert "fLightLODStartFade=1500" in prefs
    assert "iRadialBlurLevel=0" in _section(prefs, "ImageSpace")
    assert "bScreenSplatterEnabled=0" in _section(prefs, "ScreenSplatter")
    assert _section(prefs, "LOD") == [
        "fLODFadeOutMultItems=4", "fLODFadeOutMultObjects=8", "fLODFadeOutMultActors=10",
    ]
    assert "fBlurRadius=5.0000" in _section(prefs, "BlurShaderHDR")
    assert "fGrassStartFadeDistance=6000" in _section(prefs, "Grass")
    assert "bTransparencyMultisampling=0" in prefs
    assert "iMaxAnisotropy=4" in prefs
    assert "iMinGrassSize=100" in prefs
    assert "iPresentInterval=0" in prefs
    assert "bUseWaterReflections=0" in prefs
    assert "bDoDepthOfField=0" in prefs
    assert prefs.lower().count("[imagespace]") == 1
    assert (cfg / "FalloutPrefs.ini.bak").exists()

    nvtf = (plugins / "NVTF.ini").read_text(encoding="utf-8")
    assert "; NVTF comment" in nvtf
    assert "bGTCFix = 1 ; keep comment" in nvtf
    assert "bEnableThreadingTweaks = 1" in nvtf
    assert "iMaxFPSTolerance = 120" in nvtf
    assert "fMaxTimeLowerBoundary=0.0175" in nvtf
    assert "bUseDefaultPoolForTextures = 1" in nvtf
    assert "iReplaceGeometryPrecacheLocks=0" in nvtf

    custom = (cfg / "FalloutCustom.ini").read_text(encoding="utf-8")
    for sec, kvs in THOR_GPU_RELIEF.items():
        lines = _section(custom, sec)
        for key, value in kvs.items():
            assert f"{key}={value}" in lines, (sec, key)

    stewie = (plugins / "nvse_stewie_tweaks.ini").read_text(encoding="utf-8")
    assert "bDisableHitShader = 1" in stewie
    assert "bPreventAutosaveInCombat = 1" in stewie
    tweaks = _section(stewie, "Tweaks")
    assert "bRemoveChemWarnOffIMOD=1" in tweaks
    assert "bMinBloodSplatterHealthDamage=1" in tweaks
    assert not any(line.lower().startswith("bweapondamagestagesfix") for line in tweaks)
    assert _section(stewie, "INI") == ["bWeaponDamageStagesFix=0"]

    res_prune = prepare_tree(tmp_path, prune_vortex_backups=True)
    assert res_prune["vortex_backups_removed"] == 1
    assert res_prune["saved_bytes"] == 5
    assert not (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").exists()


def test_gpu_relief_is_in_both_prefs_and_custom() -> None:
    for overrides in (PREFS_OVERRIDES, CUSTOM_OVERRIDES):
        for sec, kvs in THOR_GPU_RELIEF.items():
            for key, value in kvs.items():
                assert overrides[sec][key] == value, (sec, key)
    assert PREFS_OVERRIDES["Display"]["iSize W"] == "1600"
    assert PREFS_OVERRIDES["Display"]["iSize H"] == "900"


def test_stewie_weapon_damage_fix_moves_to_ini_section(tmp_path: Path) -> None:
    plugins = tmp_path / "Data" / "NVSE" / "Plugins"
    plugins.mkdir(parents=True)
    ini = plugins / "nvse_stewie_tweaks.ini"
    ini.write_text(
        "[Tweaks]\nbWeaponDamageStagesFix = 0\nbDisableHitShader = 0\nbWeaponDamageStagesFix=0 ; dup\n"
        "[INI]\nbWeaponDamageStagesFix = 1 ; was default\n",
        encoding="utf-8",
    )

    prepare_tree(tmp_path)
    prepare_tree(tmp_path)  # idempotent

    text = ini.read_text(encoding="utf-8")
    assert not any(line.lower().startswith("bweapondamagestagesfix") for line in _section(text, "Tweaks"))
    assert _section(text, "INI") == ["bWeaponDamageStagesFix = 0 ; was default"]
    assert text.lower().count("[ini]") == 1


def test_update_ini_file_removal_never_creates_sections(tmp_path: Path) -> None:
    path = tmp_path / "a.ini"
    path.write_text("[Keep]\nx=1\n", encoding="utf-8")
    update_ini_file(path, {"Gone": {"k": REMOVE}, "Keep": {"x": REMOVE, "y": "2"}})
    text = path.read_text(encoding="utf-8")
    assert "[Gone]" not in text
    assert _section(text, "Keep") == ["y=2"]


def test_gamenative_dxvk_config_is_one_line_with_a_safety_cap() -> None:
    assert " " not in GAMENATIVE_DXVK_CONFIG
    entries = dict(item.split("=", 1) for item in GAMENATIVE_DXVK_CONFIG.split(";"))
    assert entries == {
        "d3d9.floatEmulation": "True",
        "d3d9.maxFrameLatency": "2",
        "d3d9.samplerAnisotropy": "4",
        "d3d9.forceSwapchainMSAA": "0",
        "dxvk.numCompilerThreads": "3",
        "d3d9.maxFrameRate": "60",
    }


def test_plugin_ini_gets_the_thor_panel_pacer_only_when_present(tmp_path: Path) -> None:
    plugins = tmp_path / "Data" / "NVSE" / "Plugins"
    plugins.mkdir(parents=True)
    prepare_tree(tmp_path)
    assert not (plugins / "ttw_dualscreen.ini").exists()  # never created: it ships with the plugin

    ini = plugins / "ttw_dualscreen.ini"
    ini.write_text("[Server]\nPort=7960\n\n[Pacing]\nFrameCapHz=0\n", encoding="utf-8")
    prepare_tree(tmp_path)
    text = ini.read_text(encoding="utf-8")
    assert _section(text, "Server") == ["Port=7960"]
    assert _section(text, "Pacing") == [f"FrameCapHz={THOR_PANEL_HZ}"]
    assert THOR_PANEL_HZ == "59.7477"
