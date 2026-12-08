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
    fun prefsOverridesKeep1080pAndAddGpuRelief() {
        val display = TtwTuning.PREFS_OVERRIDES.getValue("Display")
        assertEquals("1920", display["iSize W"])
        assertEquals("1080", display["iSize H"])
        assertEquals("0", display["bTransparencyMultisampling"])
        assertEquals("4", display["iMaxAnisotropy"])

        val lod = TtwTuning.PREFS_OVERRIDES.getValue("LOD")
        assertEquals("10", lod["fLODFadeOutMultItems"])
        assertEquals("10", lod["fLODFadeOutMultObjects"])
        assertEquals("10", lod["fLODFadeOutMultActors"])

        val out = TtwTuning.mergeIni(null, TtwTuning.PREFS_OVERRIDES)
        assertTrue(out.contains("[LOD]\r\nfLODFadeOutMultItems=10"))
        assertTrue(out.contains("bTransparencyMultisampling=0"))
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
        assertEquals("1000", display["fLightLODStartFade"])
        // Existing actor-shadow tuning stays.
        assertEquals("1", display["bDoActorShadows"])
        assertEquals("512", display["iShadowMapResolution"])

        val water = p.getValue("Water")
        assertEquals("0", water["bUseWaterHiRes"])
        assertEquals("0", water["bUseWaterDisplacements"])
        assertEquals("0", water["bUseWaterReflections"])

        val grass = p.getValue("Grass")
        assertEquals("100", grass["iMinGrassSize"])
        assertEquals("3500", grass["fGrassStartFadeDistance"])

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
        assertEquals("3500", TtwTuning.CUSTOM_OVERRIDES.getValue("Grass")["fGrassStartFadeDistance"])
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
        // One value per option: a later duplicate would silently win in DXVK.
        val keys = lines.filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.substringBefore('=').trim() }
        assertEquals(keys.size, keys.toSet().size)
    }
}
