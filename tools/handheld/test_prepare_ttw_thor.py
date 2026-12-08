from pathlib import Path

from prepare_ttw_thor import prepare_tree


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
        "[Tweaks]\nbDisableHitShader = 0\nbPreventAutosaveInCombat = 0\n",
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

    prefs = (cfg / "FalloutPrefs.ini").read_text(encoding="utf-8")
    assert "; Prefs header" in prefs
    assert "iMultiSample=0" in prefs
    assert "iActorShadowCountExt=1" in prefs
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

    stewie = (plugins / "nvse_stewie_tweaks.ini").read_text(encoding="utf-8")
    assert "bDisableHitShader = 1" in stewie
    assert "bPreventAutosaveInCombat = 1" in stewie

    res_prune = prepare_tree(tmp_path, prune_vortex_backups=True)
    assert res_prune["vortex_backups_removed"] == 1
    assert res_prune["saved_bytes"] == 5
    assert not (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").exists()
