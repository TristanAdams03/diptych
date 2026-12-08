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
    fun dxvkConfCapsFrameRateAndLatency() {
        val lines = TtwTuning.DXVK_CONF_TEXT.lines().map { it.trim() }
        for (expected in listOf(
            "d3d9.maxFrameRate = 60",
            "dxgi.maxFrameRate = 60",
            "dxvk.numCompilerThreads = 2",
            "dxgi.emulateUMA = True",
            "d3d9.maxFrameLatency = 1",
            "dxgi.maxFrameLatency = 1",
            "d3d9.forceSwapchainMSAA = 0",
        )) {
            assertTrue("dxvk.conf missing '$expected'", expected in lines)
        }
    }
}
