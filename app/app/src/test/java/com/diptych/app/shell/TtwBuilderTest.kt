package com.diptych.app.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class TtwBuilderTest {
    @Test
    fun resolvesPrimaryAndSecondaryDocumentIds() {
        assertEquals(
            "/storage/emulated/0/Games/FO3",
            TtwBuilder.resolveDocumentIdToPath("primary:Games/FO3", "/storage/emulated/0"),
        )
        assertEquals(
            "/storage/emulated/0",
            TtwBuilder.resolveDocumentIdToPath("primary:", "/storage/emulated/0"),
        )
        assertEquals(
            "/storage/9C33-6BBD/Games/FNV",
            TtwBuilder.resolveDocumentIdToPath("9C33-6BBD:Games/FNV", "/storage/emulated/0"),
        )
        assertEquals(
            "/storage/emulated/0/Download/TTW.mpi",
            TtwBuilder.resolveDocumentIdToPath("raw:/storage/emulated/0/Download/TTW.mpi", "/storage/emulated/0"),
        )
        assertNull(TtwBuilder.resolveDocumentIdToPath("msf:1234", "/storage/emulated/0"))
    }

    @Test
    fun parsesJsonAndPlainProgressLines() {
        val (p1, m1) = TtwBuilder.parseProgressLine("""{"stage":"audio","completed":50,"total":200,"message":"Encoding voice"}""")
        assertEquals(0.25f, p1!!, 0.001f)
        assertEquals("audio: Encoding voice", m1)

        val (p2, m2) = TtwBuilder.parseProgressLine("Plain log message")
        assertNull(p2)
        assertEquals("Plain log message", m2)
    }

    @Test
    fun appliesThorTuningAndPluginToTempDirectory() {
        val dir = Files.createTempDirectory("ttw_builder_test").toFile()
        try {
            TtwBuilder.applyThorTuningToDir(dir, byteArrayOf(1, 2, 3), "enabled=1\n".toByteArray())
            assertTrue(dir.resolve("dxvk.conf").readText().contains("d3d9.maxFrameRate = 60"))
            assertTrue(dir.resolve("ttw_thor_setup.bat").isFile)
            assertTrue(dir.resolve("config/FalloutCustom.ini").readText().contains("iNumHWThreads=3"))
            assertTrue(dir.resolve("config/FalloutPrefs.ini").readText().contains("iSize W=1280"))
            assertTrue(dir.resolve("Data/NVSE/Plugins/ttw_dualscreen.dll").isFile)
            assertTrue(dir.resolve("Data/NVSE/Plugins/ttw_dualscreen.ini").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }
}
