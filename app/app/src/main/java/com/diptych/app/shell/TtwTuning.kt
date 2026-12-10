package com.diptych.app.shell

/**
 * Pure-Kotlin port of `tools/handheld/prepare_ttw_thor.py` so Diptych's One-Tap Installer can
 * apply Snapdragon 8 Gen 2 / Adreno 740 / FEXCore 60 FPS tuning directly inside the user's
 * Fallout: New Vegas / TTW folder.
 */
object TtwTuning {
    /**
     * Override value that deletes the key from its section instead of setting it (see [mergeIni]).
     * A sentinel rather than `null` so every override map keeps its `Map<String, Map<String, String>>` type.
     */
    const val REMOVE: String = "\u0000remove"

    /**
     * Phase 1 GPU relief validated on the Thor (2026-12-09, about -5% GPU work at 1080p). Layered into
     * BOTH [PREFS_OVERRIDES] and [CUSTOM_OVERRIDES] so neither file can re-enable a cost the other cut.
     */
    val THOR_GPU_RELIEF: Map<String, Map<String, String>> = linkedMapOf(
        "Display" to linkedMapOf(
            // Actor shadows: a shadow-map pass plus a projection pass per caster for one blob shadow
            // outdoors (land/static/tree/grass shadows are off already).
            "bDrawShadows" to "0",
            "bDoActorShadows" to "0",
            "iActorShadowCount" to "0",
            "iActorShadowCountInt" to "0",
            "iActorShadowCountExt" to "0",
            // Heat haze / Stealth Boy refraction copies the scene mid-frame: expensive on a tiled GPU.
            "bUseRefractionShader" to "0",
            "fLightLODStartFade" to "1500",
        ),
        "ImageSpace" to linkedMapOf(
            "iRadialBlurLevel" to "0",
        ),
        "ScreenSplatter" to linkedMapOf(
            "bScreenSplatterEnabled" to "0",
        ),
        "LOD" to linkedMapOf(
            "fLODFadeOutMultItems" to "4",
            "fLODFadeOutMultObjects" to "8",
            "fLODFadeOutMultActors" to "10",
        ),
        "BlurShaderHDR" to linkedMapOf(
            "fBlurRadius" to "5.0000",
        ),
        "Grass" to linkedMapOf(
            "fGrassStartFadeDistance" to "6000",
        ),
    )

    /** Section-wise merge: later layers win, new sections and keys are appended in order. */
    private fun withOverrides(
        base: Map<String, Map<String, String>>,
        vararg layers: Map<String, Map<String, String>>,
    ): Map<String, Map<String, String>> {
        val out = LinkedHashMap<String, LinkedHashMap<String, String>>()
        for ((sec, kvs) in base) out[sec] = LinkedHashMap(kvs)
        for (layer in layers) {
            for ((sec, kvs) in layer) out.getOrPut(sec) { LinkedHashMap() }.putAll(kvs)
        }
        return out
    }

    val PREFS_OVERRIDES: Map<String, Map<String, String>> = withOverrides(
        linkedMapOf(
            "Display" to linkedMapOf(
                // Thor preset: render 1600x900 and let GameNative's FSR upscale to the 1080p panel
                // (container Screen Size must also be 1600x900; ~-18% GPU work vs native 1080p).
                "iSize W" to "1600",
                "iSize H" to "900",
                "bFull Screen" to "1",
                "iPresentInterval" to "0",
                "iMultiSample" to "0",
                "iWaterMultisamples" to "1",
                "iActorShadowIntMax" to "2",
                "iActorShadowExtMax" to "1",
                "bDoCanopyShadowPass" to "0",
                "iShadowMapResolution" to "512",
                "iShadowFilter" to "1",
                "iMaxDecalsPerFrame" to "5",
                // GPU relief for Adreno 740: no transparency AA, cheaper anisotropic filtering.
                "bTransparencyMultisampling" to "0",
                "iMaxAnisotropy" to "4",
                // Extra shadow passes (alpha-tested grass/trees are worst-case for Adreno binning).
                "bShadowsOnGrass" to "0",
                "bActorSelfShadowing" to "0",
                "bTreesReceiveShadows" to "0",
                "bDrawLandShadows" to "0",
                "bDoStaticAndArchShadows" to "0",
                "fShadowLODStartFade" to "200",
                "fSpecularLODStartFade" to "1000",
                "bDynamicWindowReflections" to "0",
                "bSkinnedDecals" to "0",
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
        ),
        THOR_GPU_RELIEF,
    )

    val CUSTOM_OVERRIDES: Map<String, Map<String, String>> = withOverrides(
        linkedMapOf(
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
            ),
            "BlurShader" to linkedMapOf(
                "bUseBlurShader" to "0",
            ),
        ),
        THOR_GPU_RELIEF,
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
            // Multithreaded geometry precache crashed on Thor (FEX): access violation in
            // "[NVTF] Geometry Precache Queue" on NiSkinInstance right after a quickload.
            "iReplaceGeometryPrecacheLocks" to "0",
        ),
    )

    val STEWIE_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Tweaks" to linkedMapOf(
            "bDisableHitShader" to "1",
            "bDisableExplosionInFaceIMOD" to "1",
            "bPreventAutosaveInCombat" to "1",
            // Full-screen imagespace / blood effects that only cost GPU in combat.
            "bRemoveChemWarnOffIMOD" to "1",
            "bMinBloodSplatterHealthDamage" to "1",
            // Stale copy written here by older tooling: Stewie never reads it from [Tweaks]. Delete it.
            "bWeaponDamageStagesFix" to REMOVE,
        ),
        // Stewie Tweaks v10.05 reads bWeaponDamageStagesFix from [INI] (default 1). It must be 0 there:
        // the fix crashes in BaseExtraList::GetByType when dropped weapons stream in (4 crashes on Thor).
        "INI" to linkedMapOf(
            "bWeaponDamageStagesFix" to "0",
        ),
    )

    val NVSE_CONFIG_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Logging" to linkedMapOf(
            "EnableGameErrorLog" to "0",
        ),
    )

    /**
     * GameNative sets DXVK_CONFIG_FILE to its own container dxvk.conf, so the game-root [DXVK_CONF_TEXT]
     * is never read there. Paste this into Container > Environment as `DXVK_CONFIG` (no spaces).
     *
     * Frame pacing on the Thor (measured 2026-12-09): GameNative's FPS limiter must be OFF. Its CPU pacer
     * runs at an integer 60.000 with catch-up bursts while the top panel really refreshes at 59.7477 Hz,
     * dropping a frame every ~4 s. The ttw_dualscreen plugin paces at [THOR_PANEL_HZ] instead
     * ([TTW_PLUGIN_OVERRIDES]); `d3d9.maxFrameRate=60` is only a fallback cap for when the plugin is
     * missing: while its pacer runs, the plugin sets DXVK_FRAME_RATE=0, because DXVK's limiter busy-waits
     * on QueryPerformanceCounter (1-3.5M calls/s on the Thor) even when it never needs to hold a frame.
     */
    const val GAMENATIVE_DXVK_CONFIG: String =
        "d3d9.floatEmulation=True;d3d9.maxFrameLatency=2;d3d9.samplerAnisotropy=4;" +
            "d3d9.forceSwapchainMSAA=0;dxvk.numCompilerThreads=3;d3d9.maxFrameRate=60"

    /** AYN Thor top panel, from SurfaceFlinger present timestamps (16.737037 ms per vsync). */
    const val THOR_PANEL_HZ: String = "59.7477"

    /**
     * ttw_dualscreen.ini for the Thor: the plugin's exact-rate main-loop pacer ([Pacing], plugin 2026-12-09+),
     * plus two Wine/ARM64 patches that default to off in the plugin and measured a win in a TTW fight on the
     * Thor (2026-12-10, interleaved A/B: ~28% fewer >20 ms frames): DXVK's D3D9 lock reads the thread id
     * from the TEB instead of calling kernel32 ([D3D] TebThreadId), and Wine's dinput8 skips its redundant
     * per-poll X event pump ([Input] NoDinputPump; PeekMessage already pumps every frame).
     */
    val TTW_PLUGIN_OVERRIDES: Map<String, Map<String, String>> = linkedMapOf(
        "Pacing" to linkedMapOf(
            "FrameCapHz" to THOR_PANEL_HZ,
        ),
        "Input" to linkedMapOf(
            "NoDinputPump" to "on",
        ),
        "D3D" to linkedMapOf(
            "TebThreadId" to "on",
        ),
    )

    const val DXVK_CONF_TEXT: String =
        "# Handheld DXVK configuration for Fallout: New Vegas / TTW on Snapdragon (Turnip) - PC / Winlator copy.\n" +
            "# GameNative NEVER reads this file: its DXVK_CONFIG_FILE points at the container's own dxvk.conf.\n" +
            "# On GameNative add Container > Environment > DXVK_CONFIG with exactly (no spaces):\n" +
            "#   " + GAMENATIVE_DXVK_CONFIG + "\n" +
            "# with GameNative's FPS limiter OFF; the ttw_dualscreen plugin paces at the panel's real rate\n" +
            "# ([Pacing] FrameCapHz) and turns DXVK's limiter off (DXVK_FRAME_RATE=0); maxFrameRate=60 is a fallback.\n" +
            "# Where this file IS read (PC, Winlator), d3d9.maxFrameRate below is the single cap: no other limiter.\n" +
            "# Keep iPresentInterval=0 (in-game V-Sync off) everywhere.\n" +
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
     * ordering, and trailing inline `;` comments. An override value of [REMOVE] deletes every
     * occurrence of that key in that section instead; a section carrying only removals is never created.
     */
    fun mergeIni(existing: String?, overrides: Map<String, Map<String, String>>): String {
        val clean = existing?.removePrefix("\uFEFF") ?: ""
        // Like Python's splitlines(): the final newline does not open an extra empty line, so merging is
        // idempotent instead of growing the file by one blank line per run.
        val lines = if (clean.isEmpty()) emptyList() else clean.split(Regex("""\r?\n""")).let {
            if (it.last().isEmpty()) it.dropLast(1) else it
        }

        val pending = LinkedHashMap<String, Pair<String, LinkedHashMap<String, Pair<String, String>>>>()
        val removals = HashMap<String, MutableSet<String>>()
        for ((sec, kvs) in overrides) {
            val map = LinkedHashMap<String, Pair<String, String>>()
            for ((k, v) in kvs) {
                if (v == REMOVE) {
                    removals.getOrPut(sec.lowercase()) { HashSet() }.add(k.lowercase())
                } else {
                    map[k.lowercase()] = k to v
                }
            }
            if (map.isNotEmpty()) pending[sec.lowercase()] = sec to map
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
            if (secL != null && (pending.containsKey(secL) || removals.containsKey(secL))) {
                val km = KV_RE.matchEntire(line)
                if (km != null) {
                    val indent = km.groupValues[1]
                    val keyRaw = km.groupValues[2]
                    val eq = km.groupValues[3]
                    val rest = km.groupValues[4]
                    val keyL = keyRaw.trim().lowercase()
                    if (removals[secL]?.contains(keyL) == true) continue
                    val override = pending[secL]?.second?.remove(keyL)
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
