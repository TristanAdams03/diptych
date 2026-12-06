package com.diptych.app.shell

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
                "Display" to mapOf("iSize W" to "1280", "bFull Screen" to "1"),
                "FPSFix" to mapOf("iMaxFPSTolerance" to "120"),
                "NewSec" to mapOf("bEnable" to "1"),
            ),
        )

        assertTrue(merged.contains("; Header comment"))
        assertTrue(merged.contains("isize w=1280 ; original res"))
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
}
