package com.diptych.app.shell

/**
 * Pure-Kotlin port of `tools/handheld/prepare_ttw_thor.py` so Diptych's One-Tap Installer can
 * apply Snapdragon 8 Gen 2 / Adreno 740 / FEXCore 60 FPS tuning directly inside the user's
 * Fallout: New Vegas / TTW folder.
 */
object TtwTuning {
    val PREFS_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Display" to linkedMapOf(
            "iSize W" to "1920",
            "iSize H" to "1080",
            "bFull Screen" to "1",
            "iPresentInterval" to "0",
            "iMultiSample" to "0",
            "iWaterMultisamples" to "1",
            "bDrawShadows" to "1",
            "bDoActorShadows" to "1",
            "iActorShadowCount" to "2",
            "iActorShadowCountInt" to "2",
            "iActorShadowCountExt" to "1",
            "iActorShadowIntMax" to "2",
            "iActorShadowExtMax" to "1",
            "bDoCanopyShadowPass" to "0",
            "iShadowMapResolution" to "512",
            "iShadowFilter" to "1",
            "iMaxDecalsPerFrame" to "5",
            // GPU relief for Adreno 740 at 1080p: no transparency AA, cheaper anisotropic filtering.
            "bTransparencyMultisampling" to "0",
            "iMaxAnisotropy" to "4",
            // Shadow passes the handheld cannot afford: keep actor shadows only.
            "bShadowsOnGrass" to "0",
            "bActorSelfShadowing" to "0",
            "bTreesReceiveShadows" to "0",
            "bDrawLandShadows" to "0",
            "bDoStaticAndArchShadows" to "0",
            "fShadowLODStartFade" to "200",
            "fSpecularLODStartFade" to "1000",
            "fLightLODStartFade" to "1000",
            "bDynamicWindowReflections" to "0",
            "bSkinnedDecals" to "0",
        ),
        "LOD" to linkedMapOf(
            "fLODFadeOutMultItems" to "10",
            "fLODFadeOutMultObjects" to "10",
            "fLODFadeOutMultActors" to "10",
        ),
        "Water" to linkedMapOf(
            "bUseWaterReflections" to "0",
            "bUseWaterRefractions" to "0",
            "bUseWaterReflectionBlur" to "0",
            "iWaterBlurAmount" to "0",
            "bUseWaterDepth" to "1",
            "iWaterReflectWidth" to "256",
            "iWaterReflectHeight" to "256",
            "bUseWaterHiRes" to "0",
            "bUseWaterDisplacements" to "0",
        ),
        "Grass" to linkedMapOf(
            "iMinGrassSize" to "100",
            "fGrassStartFadeDistance" to "3500",
        ),
        "Decals" to linkedMapOf(
            "fDecalLifetime" to "10",
        ),
        "TerrainManager" to linkedMapOf(
            "fBlockLevel0Distance" to "20000",
            "fBlockLevel1Distance" to "35000",
        ),
        "ImageSpace" to linkedMapOf(
            "bDoDepthOfField" to "0",
        ),
    )

    val CUSTOM_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "General" to linkedMapOf(
            "bUseThreadedAI" to "1",
            "iNumHWThreads" to "3",
            "bPreemptivelyUnloadCells" to "0",
            "bAlwaysActive" to "1",
            "SIntroMovie" to "",
        ),
        "HAVOK" to linkedMapOf(
            "iNumHavokThreads" to "1",
        ),
        "Audio" to linkedMapOf(
            "bMultiThreadAudio" to "1",
            "bUseAudioDebugInformation" to "0",
            "iAudioCacheSize" to "16384",
            "iMaxSizeForCachedSound" to "2048",
        ),
        "Display" to linkedMapOf(
            "bFull Screen" to "1",
            "iPresentInterval" to "0",
            "iMultiSample" to "0",
            "bDrawShadows" to "1",
            "bDoActorShadows" to "1",
            "iActorShadowCountInt" to "2",
            "iActorShadowCountExt" to "1",
        ),
        "Grass" to linkedMapOf(
            "fGrassStartFadeDistance" to "3500",
        ),
        "BlurShader" to linkedMapOf(
            "bUseBlurShader" to "0",
        ),
    )

    val NVTF_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Main" to linkedMapOf(
            "bGTCFix" to "1",
            "bFastExit" to "1",
            "bRedoHashtables" to "1",
            "bModifyDirectXBehavior" to "1",
            "bEnableThreadingTweaks" to "1",
        ),
        "Hashtables" to linkedMapOf(
            "bResizeHashtables" to "1",
        ),
        "GTC" to linkedMapOf(
            "bFPSFix" to "1",
        ),
        "FPSFix" to linkedMapOf(
            "bFPSFix" to "1",
            "iMaxFPSTolerance" to "120",
            "fMaxTimeLowerBoundary" to "0.0175",
        ),
        "DirectX" to linkedMapOf(
            "bUseDefaultPoolForTextures" to "1",
            "bToggleTripleBuffering" to "0",
        ),
        "ThreadingTweaks" to linkedMapOf(
            "iReplaceTextureCreationLocks" to "1",
            "bAddPauseToSpinLocks" to "1",
        ),
    )

    val STEWIE_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Tweaks" to linkedMapOf(
            "bDisableHitShader" to "1",
            "bDisableExplosionInFaceIMOD" to "1",
            "bPreventAutosaveInCombat" to "1",
            // Avoids BaseExtraList::GetByType crash in older JIP LN builds when streaming dropped weapons.
            "bWeaponDamageStagesFix" to "0",
        ),
    )

    val NVSE_CONFIG_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Logging" to linkedMapOf(
            "EnableGameErrorLog" to "0",
        ),
    )

    const val DXVK_CONF_TEXT: String =
        "# Handheld DXVK configuration for Fallout: New Vegas / TTW on Snapdragon (Turnip)\n" +
            "# Single frame-rate cap (keep iPresentInterval=0 and GameNative limiter off to avoid judder).\n" +
            "d3d9.maxFrameRate = 60\n" +
            "dxgi.maxFrameRate = 60\n" +
            "dxvk.numCompilerThreads = 3\n" +
            "# Two queued frames: low latency without starving the GPU under FEX.\n" +
            "d3d9.maxFrameLatency = 2\n" +
            "dxgi.maxFrameLatency = 2\n" +
            "# Never force MSAA on the swapchain.\n" +
            "d3d9.forceSwapchainMSAA = 0\n" +
            "# Matches FalloutPrefs iMaxAnisotropy=4.\n" +
            "d3d9.samplerAnisotropy = 4\n"

    val THOR_SETUP_BAT: String = """
        @echo off
        setlocal EnableDelayedExpansion
        rem One-shot GameNative/Winlator container setup for Fallout: New Vegas / TTW on AYN Thor.

        set "GAME_ROOT=%~dp0"
        if "%GAME_ROOT:~-1%"=="\" set "GAME_ROOT=%GAME_ROOT:~0,-1%"
        set "NV_DOCS=%USERPROFILE%\Documents\My Games\FalloutNV"
        set "NV_APPDATA=%USERPROFILE%\AppData\Local\FalloutNV"

        echo [1/4] Registering FalloutNV install path (%GAME_ROOT%\) ...
        reg add "HKLM\SOFTWARE\WOW6432Node\Bethesda Softworks\FalloutNV" /v "Installed Path" /t REG_SZ /d "%GAME_ROOT%\\" /f >nul

        echo [2/4] Copying TTW load order into %NV_APPDATA% ...
        if not exist "%NV_APPDATA%" mkdir "%NV_APPDATA%"
        attrib -R "%NV_APPDATA%\*" >nul 2>&1
        if exist "%GAME_ROOT%\appdata" (
            xcopy /Y /Q /R "%GAME_ROOT%\appdata\*" "%NV_APPDATA%\" >nul
        )

        echo [3/4] Copying handheld-tuned INIs into %NV_DOCS% ...
        if not exist "%NV_DOCS%" mkdir "%NV_DOCS%"
        attrib -R "%NV_DOCS%\*.ini" >nul 2>&1

        set "DEV_LINE="
        if exist "%NV_DOCS%\FalloutPrefs.ini" (
            for /f "usebackq delims=" %%D in (`findstr /B /I "sD3DDevice=" "%NV_DOCS%\FalloutPrefs.ini" 2^>nul`) do (
                set "DEV_LINE=%%D"
            )
        )

        if exist "%GAME_ROOT%\config" (
            for %%F in (Fallout.ini FalloutCustom.ini) do (
                if exist "%GAME_ROOT%\config\%%F" copy /Y "%GAME_ROOT%\config\%%F" "%NV_DOCS%\%%F"
            )
            if exist "%GAME_ROOT%\config\FalloutPrefs.ini" (
                if defined DEV_LINE (
                    (
                        for /f "usebackq delims=" %%L in (`findstr /N "^" "%GAME_ROOT%\config\FalloutPrefs.ini"`) do (
                            set "LINE=%%L"
                            set "LINE=!LINE:*:=!"
                            if /i "!LINE:~0,11!"=="sD3DDevice=" (
                                echo !DEV_LINE!
                            ) else (
                                echo(!LINE!
                            )
                        )
                    ) > "%NV_DOCS%\FalloutPrefs.ini"
                ) else (
                    copy /Y "%GAME_ROOT%\config\FalloutPrefs.ini" "%NV_DOCS%\FalloutPrefs.ini"
                )
            )
        )

        echo [4/4] Done. Launch via nvse_loader.exe (or FalloutNV.exe if 4GB patched).
    """.trimIndent().replace("\n", "\r\n") + "\r\n"

    private val SECTION_RE = Regex("""^\s*\[([^\]]+)\]\s*(?:[;#].*)?$""")
    private val KV_RE = Regex("""^(\s*)([^=;#\s][^=]*?)(\s*=\s*)(.*)$""")
    private val COMMENT_RE = Regex("""(\s+;.*)$""")

    /**
     * Case-insensitively updates INI sections and keys while preserving existing comments,
     * ordering, and trailing inline `;` comments.
     */
    fun mergeIni(existing: String?, overrides: Map<String, Map<String, String>>): String {
        val clean = existing?.removePrefix("\uFEFF") ?: ""
        val lines = if (clean.isEmpty()) emptyList() else clean.split(Regex("""\r?\n"""))

        val pending = LinkedHashMap<String, Pair<String, LinkedHashMap<String, Pair<String, String>>>>()
        for ((sec, kvs) in overrides) {
            val map = LinkedHashMap<String, Pair<String, String>>()
            for ((k, v) in kvs) map[k.lowercase()] = k to v
            pending[sec.lowercase()] = sec to map
        }

        val out = ArrayList<String>(lines.size + 16)
        var curSecLower: String? = null

        fun flushSection(secL: String?) {
            val entry = secL?.let { pending.remove(it) } ?: return
            for ((_, pair) in entry.second) {
                out.add("${pair.first}=${pair.second}")
            }
        }

        for (line in lines) {
            val sm = SECTION_RE.matchEntire(line)
            if (sm != null) {
                flushSection(curSecLower)
                curSecLower = sm.groupValues[1].trim().lowercase()
                out.add(line)
                continue
            }
            val secL = curSecLower
            if (secL != null && pending.containsKey(secL)) {
                val km = KV_RE.matchEntire(line)
                if (km != null) {
                    val indent = km.groupValues[1]
                    val keyRaw = km.groupValues[2]
                    val eq = km.groupValues[3]
                    val rest = km.groupValues[4]
                    val keyL = keyRaw.trim().lowercase()
                    val rem = pending[secL]!!.second
                    val override = rem.remove(keyL)
                    if (override != null) {
                        val comment = COMMENT_RE.find(rest)?.value ?: ""
                        out.add("$indent${keyRaw.trim()}$eq${override.second}$comment")
                        continue
                    }
                }
            }
            out.add(line)
        }

        flushSection(curSecLower)
        for ((_, pair) in pending) {
            if (out.isNotEmpty() && out.last().isNotBlank()) out.add("")
            out.add("[${pair.first}]")
            for ((_, kv) in pair.second) {
                out.add("${kv.first}=${kv.second}")
            }
        }

        return out.joinToString("\r\n") + "\r\n"
    }
}
