from pathlib import Path

from prepare_ttw_thor import prepare_tree


def test_prepare_tree_tunes_inis_and_creates_dxvk_and_bat(tmp_path: Path) -> None:
    cfg = tmp_path / "config"
    cfg.mkdir()
    (cfg / "FalloutPrefs.ini").write_text(
        "[Display]\r\niMultiSample=4\r\niActorShadowCountExt=6\r\n[Water]\r\nbUseWaterReflections=1\r\n",
        encoding="utf-8",
    )
    plugins = tmp_path / "Data" / "NVSE" / "Plugins"
    plugins.mkdir(parents=True)
    (plugins / "NVTF.ini").write_text(
        "[ThreadingTweaks]\nbAddPauseToSpinLocks = 1\n[DirectX]\nbUseDefaultPoolForTextures = 0\n",
        encoding="utf-8",
    )
    (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").write_bytes(b"12345")

    res_keep = prepare_tree(tmp_path, prune_vortex_backups=False)
    assert res_keep["vortex_backups_removed"] == 0
    assert (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").exists()
    assert (tmp_path / "dxvk.conf").exists()
    assert (tmp_path / "ttw_thor_setup.bat").exists()

    prefs = (cfg / "FalloutPrefs.ini").read_text(encoding="utf-8")
    assert "iMultiSample=0" in prefs
    assert "iActorShadowCountExt=0" in prefs
    assert "bUseWaterReflections=0" in prefs
    assert (cfg / "FalloutPrefs.ini.bak").exists()

    nvtf = (plugins / "NVTF.ini").read_text(encoding="utf-8")
    assert "bAddPauseToSpinLocks=0" in nvtf
    assert "bUseDefaultPoolForTextures=1" in nvtf

    res_prune = prepare_tree(tmp_path, prune_vortex_backups=True)
    assert res_prune["vortex_backups_removed"] == 1
    assert res_prune["saved_bytes"] == 5
    assert not (tmp_path / "Data" / "FalloutNV.esm.vortex_backup").exists()
