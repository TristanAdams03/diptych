package com.diptych.app.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtwTuningTest {
    @Test
    fun mergeIniPreservesCommentsAndCaseInsensitivelyUpdates() {
        val src = """
            ; Header comment
            [Display]
            isize w=1920 ; original res
            iMultiSample=4

            [FPSFix]
            iMaxFPSTolerance = 60 ; cap
        """.trimIndent()

        val merged = TtwTuning.mergeIni(
            src,
            mapOf(
                "Display" to mapOf("iSize W" to "1920", "bFull Screen" to "1"),
                "FPSFix" to mapOf("iMaxFPSTolerance" to "120"),
                "NewSec" to mapOf("bEnable" to "1"),
            ),
        )

        assertTrue(merged.contains("; Header comment"))
        assertTrue(merged.contains("isize w=1920 ; original res"))
        assertTrue(merged.contains("iMultiSample=4"))
        assertTrue(merged.contains("bFull Screen=1"))
        assertTrue(merged.contains("iMaxFPSTolerance = 120 ; cap"))
        assertTrue(merged.contains("[NewSec]\r\nbEnable=1"))
    }

    @Test
    fun mergeIniCreatesFromScratchWhenMissing() {
        val out = TtwTuning.mergeIni(null, TtwTuning.CUSTOM_OVERRIDES)
        assertTrue(out.contains("[General]\r\nbUseThreadedAI=1"))
        assertTrue(out.contains("iNumHWThreads=3"))
        assertFalse(out.startsWith("\r\n"))
    }

    @Test
    fun prefsOverridesRender900pAndAddGpuRelief() {
        val display = TtwTuning.PREFS_OVERRIDES.getValue("Display")
        // Thor preset: 1600x900 upscaled by GameNative FSR (container Screen Size 1600x900).
        assertEquals("1600", display["iSize W"])
        assertEquals("900", display["iSize H"])
        assertEquals("0", display["bTransparencyMultisampling"])
        assertEquals("4", display["iMaxAnisotropy"])

        val lod = TtwTuning.PREFS_OVERRIDES.getValue("LOD")
        assertEquals("4", lod["fLODFadeOutMultItems"])
        assertEquals("8", lod["fLODFadeOutMultObjects"])
        assertEquals("10", lod["fLODFadeOutMultActors"])

        val out = TtwTuning.mergeIni(null, TtwTuning.PREFS_OVERRIDES)
        assertTrue(out.contains("[LOD]\r\nfLODFadeOutMultItems=4\r\nfLODFadeOutMultObjects=8\r\nfLODFadeOutMultActors=10"))
        assertTrue(out.contains("bTransparencyMultisampling=0"))
        assertTrue(out.contains("[BlurShaderHDR]\r\nfBlurRadius=5.0000"))
        assertTrue(out.contains("[ScreenSplatter]\r\nbScreenSplatterEnabled=0"))
    }

    @Test
    fun prefsOverridesCutShadowWaterGrassAndTerrainCost() {
        val p = TtwTuning.PREFS_OVERRIDES
        val display = p.getValue("Display")
        for (key in listOf(
            "bShadowsOnGrass", "bActorSelfShadowing", "bTreesReceiveShadows", "bDrawLandShadows",
            "bDoStaticAndArchShadows", "bDynamicWindowReflections", "bSkinnedDecals",
        )) {
            assertEquals("Display $key", "0", display[key])
        }
        assertEquals("200", display["fShadowLODStartFade"])
        assertEquals("1000", display["fSpecularLODStartFade"])
        assertEquals("1500", display["fLightLODStartFade"])
        // Phase 1: actor shadows and refraction off too.
        for (key in listOf("bDrawShadows", "bDoActorShadows", "iActorShadowCount", "iActorShadowCountInt",
            "iActorShadowCountExt", "bUseRefractionShader")) {
            assertEquals("Display $key", "0", display[key])
        }
        assertEquals("0", p.getValue("ImageSpace")["iRadialBlurLevel"])

        val water = p.getValue("Water")
        assertEquals("0", water["bUseWaterHiRes"])
        assertEquals("0", water["bUseWaterDisplacements"])
        assertEquals("0", water["bUseWaterReflections"])

        val grass = p.getValue("Grass")
        assertEquals("100", grass["iMinGrassSize"])
        assertEquals("6000", grass["fGrassStartFadeDistance"])

        assertEquals("10", p.getValue("Decals")["fDecalLifetime"])
        val terrain = p.getValue("TerrainManager")
        assertEquals("20000", terrain["fBlockLevel0Distance"])
        assertEquals("35000", terrain["fBlockLevel1Distance"])
        assertEquals("0", p.getValue("ImageSpace")["bDoDepthOfField"])

        val out = TtwTuning.mergeIni(null, p)
        assertTrue(out.contains("[Decals]\r\nfDecalLifetime=10"))
        assertTrue(out.contains("[TerrainManager]\r\nfBlockLevel0Distance=20000\r\nfBlockLevel1Distance=35000"))
    }

    @Test
    fun customOverridesKeepCellsLoadedAndMatchGrassFade() {
        val general = TtwTuning.CUSTOM_OVERRIDES.getValue("General")
        assertEquals("0", general["bPreemptivelyUnloadCells"])
        assertEquals("1", general["bUseThreadedAI"])
        assertEquals("3", general["iNumHWThreads"])
        // FalloutCustom.ini is applied last, so its grass fade must agree with FalloutPrefs.ini.
        assertEquals("6000", TtwTuning.CUSTOM_OVERRIDES.getValue("Grass")["fGrassStartFadeDistance"])
        assertEquals(
            TtwTuning.PREFS_OVERRIDES.getValue("Grass")["fGrassStartFadeDistance"],
            TtwTuning.CUSTOM_OVERRIDES.getValue("Grass")["fGrassStartFadeDistance"],
        )
    }

    @Test
    fun nvtfOverridesEnableThreadingTweaks() {
        val tt = TtwTuning.NVTF_OVERRIDES.getValue("ThreadingTweaks")
        assertEquals("1", tt["iReplaceTextureCreationLocks"])
        assertEquals("1", tt["bAddPauseToSpinLocks"])
        // Multithreaded geometry precache crashed on the Thor under FEX.
        assertEquals("0", tt["iReplaceGeometryPrecacheLocks"])
        assertEquals("1", TtwTuning.NVTF_OVERRIDES.getValue("Main")["bEnableThreadingTweaks"])

        val merged = TtwTuning.mergeIni("[Main]\r\nbGTCFix=0\r\n", TtwTuning.NVTF_OVERRIDES)
        assertTrue(merged.contains("[ThreadingTweaks]\r\niReplaceTextureCreationLocks=1\r\nbAddPauseToSpinLocks=1"))
    }

    @Test
    fun dxvkConfCapsFrameRateAndLatency() {
        val lines = TtwTuning.DXVK_CONF_TEXT.lines().map { it.trim() }
        for (expected in listOf(
            "d3d9.maxFrameRate = 60",
            "dxgi.maxFrameRate = 60",
            "dxvk.numCompilerThreads = 3",
            "d3d9.maxFrameLatency = 2",
            "dxgi.maxFrameLatency = 2",
            "d3d9.forceSwapchainMSAA = 0",
            "d3d9.samplerAnisotropy = 4",
        )) {
            assertTrue("dxvk.conf missing '$expected'", expected in lines)
        }
        assertFalse("dxgi.emulateUMA must stay off", TtwTuning.DXVK_CONF_TEXT.contains("emulateUMA"))
        // GameNative never reads the game-root file: the header says so and carries the DXVK_CONFIG line.
        assertTrue(TtwTuning.DXVK_CONF_TEXT.contains("GameNative NEVER reads this file"))
        assertTrue(lines.contains("#   " + TtwTuning.GAMENATIVE_DXVK_CONFIG))
        // One value per option: a later duplicate would silently win in DXVK.
        val keys = lines.filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.substringBefore('=').trim() }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun thorGpuReliefAppliesToPrefsAndCustom() {
        for (overrides in listOf(TtwTuning.PREFS_OVERRIDES, TtwTuning.CUSTOM_OVERRIDES)) {
            for ((sec, kvs) in TtwTuning.THOR_GPU_RELIEF) {
                for ((key, value) in kvs) assertEquals("$sec $key", value, overrides.getValue(sec)[key])
            }
        }
    }

    @Test
    fun stewieWeaponDamageFixMovesToIniSection() {
        val tweaks = TtwTuning.STEWIE_OVERRIDES.getValue("Tweaks")
        assertEquals("1", tweaks["bRemoveChemWarnOffIMOD"])
        assertEquals("1", tweaks["bMinBloodSplatterHealthDamage"])
        assertEquals("0", TtwTuning.STEWIE_OVERRIDES.getValue("INI")["bWeaponDamageStagesFix"])

        val stale = "[Tweaks]\r\nbWeaponDamageStagesFix = 0\r\nbDisableHitShader = 0\r\nbWeaponDamageStagesFix=0 ; dup\r\n" +
            "[INI]\r\nbWeaponDamageStagesFix = 1 ; default\r\n"
        val once = TtwTuning.mergeIni(stale, TtwTuning.STEWIE_OVERRIDES)
        val twice = TtwTuning.mergeIni(once, TtwTuning.STEWIE_OVERRIDES)
        assertEquals(once, twice)
        val tweaksBlock = once.substringAfter("[Tweaks]").substringBefore("[INI]")
        assertFalse(tweaksBlock.contains("bWeaponDamageStagesFix", ignoreCase = true))
        assertTrue(tweaksBlock.contains("bDisableHitShader = 1"))
        assertTrue(once.contains("[INI]\r\nbWeaponDamageStagesFix = 0 ; default"))
        assertFalse("REMOVE sentinel must never be written", once.contains('\u0000'))

        // A file without [INI] gains it; the stale [Tweaks] line is still dropped.
        val fresh = TtwTuning.mergeIni("[Tweaks]\r\nbWeaponDamageStagesFix=0\r\n", TtwTuning.STEWIE_OVERRIDES)
        assertFalse(fresh.substringBefore("[INI]").contains("bWeaponDamageStagesFix"))
        assertTrue(fresh.contains("[INI]\r\nbWeaponDamageStagesFix=0"))
    }

    @Test
    fun mergeIniRemovalNeverCreatesSections() {
        val out = TtwTuning.mergeIni(
            "[Keep]\r\nx=1\r\n",
            mapOf("Gone" to mapOf("k" to TtwTuning.REMOVE), "Keep" to mapOf("x" to TtwTuning.REMOVE, "y" to "2")),
        )
        assertEquals("[Keep]\r\ny=2\r\n", out)
    }

    @Test
    fun gameNativeDxvkConfigIsOneLineWithSafetyCap() {
        val cfg = TtwTuning.GAMENATIVE_DXVK_CONFIG
        assertFalse(cfg.contains(' '))
        val entries = cfg.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(
            mapOf(
                "d3d9.floatEmulation" to "True",
                "d3d9.maxFrameLatency" to "2",
                "d3d9.samplerAnisotropy" to "4",
                "d3d9.forceSwapchainMSAA" to "0",
                "dxvk.numCompilerThreads" to "3",
                "d3d9.maxFrameRate" to "60",
            ),
            entries,
        )
    }

    @Test
    fun pluginIniGetsThorPanelPacer() {
        assertEquals("59.7477", TtwTuning.THOR_PANEL_HZ)
        val merged = TtwTuning.mergeIni(
            "[Server]\r\nPort=7960\r\n[Pacing]\r\nFrameCapHz=0\r\n",
            TtwTuning.TTW_PLUGIN_OVERRIDES,
        )
        assertTrue(merged.contains("Port=7960"))
        assertTrue(merged.contains("FrameCapHz=59.7477"))
        assertFalse(merged.contains("FrameCapHz=0"))
    }

    @Test
    fun pluginIniTurnsOnTheThorWinePatches() {
        val merged = TtwTuning.mergeIni(
            "[Input]\r\nNopDinputPoll=auto\r\nNoDinputPump=off\r\n[D3D]\r\nTebThreadId=off\r\n",
            TtwTuning.TTW_PLUGIN_OVERRIDES,
        )
        assertTrue(merged.contains("NopDinputPoll=auto"))
        assertTrue(merged.contains("NoDinputPump=on"))
        assertTrue(merged.contains("TebThreadId=on"))
        assertFalse(merged.contains("=off"))
    }
}
