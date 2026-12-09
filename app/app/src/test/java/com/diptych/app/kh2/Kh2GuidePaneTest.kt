package com.diptych.app.kh2

import com.diptych.app.kh1.ui.GuideItem
import com.diptych.app.kh1.ui.splitGuideEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The 100% tab's live ticks: boss groups from the boss bits, and drive form levels. */
class Kh2GuidePaneTest {
    private val lines: List<GuideItem> = Kh2Guide.ENDGAME_SECTIONS.flatMap { it.entries.map(::splitGuideEntry) }
    private val driveLines: List<GuideItem> =
        Kh2Guide.ENDGAME_SECTIONS.first { it.title.contains("Drive") }.entries.map(::splitGuideEntry)

    private fun title(prefix: String) = lines.first { it.title.startsWith(prefix) }.title
    private fun driveTitle(prefix: String) = driveLines.first { it.title.startsWith(prefix) }.title

    private fun checks(defeated: (Kh2EndgameDef) -> Boolean?) =
        Kh2Data.ENDGAME_DEFS.map { Kh2EndgameView(it.id, it.name, it.category, defeated(it)) }

    @Test fun dataOrganizationAndAbsentSilhouettesTickFromTheBossBits() {
        val dataOrg = title("Data Organization")
        val absent = title("Absent Silhouette")
        val all = checks { true }
        assertEquals(true, kh2LiveDone(dataOrg, null, all))
        assertEquals(true, kh2LiveDone(absent, null, all))

        val noDataRoxas = checks { it.id != "data_roxas" }
        assertEquals(false, kh2LiveDone(dataOrg, null, noDataRoxas))
        assertEquals(true, kh2LiveDone(absent, null, noDataRoxas))

        // The full Data Organization takes the Absent Silhouettes too.
        val noVexen = checks { it.id != "as_vexen" }
        assertEquals(false, kh2LiveDone(dataOrg, null, noVexen))
        assertEquals(false, kh2LiveDone(absent, null, noVexen))

        // Proof of Nonexistence is only given for the whole group.
        assertEquals(true, kh2LiveDone(dataOrg, Kh2ProofsState(nonexistence = 1), noDataRoxas))

        val unread = checks { null }
        assertNull(kh2LiveDone(dataOrg, null, unread))
        assertNull(kh2LiveDone(absent, null, unread))
        assertNull(kh2LiveDone(absent, null, emptyList()))
        // One known miss settles it even while other bits are unread.
        assertEquals(false, kh2LiveDone(absent, null, checks { if (it.id == "as_zexion") false else null }))
    }

    @Test fun singleBossAndProofLinesKeepWorking() {
        val all = checks { true }
        assertEquals(true, kh2LiveDone(title("Sephiroth"), null, all))
        assertEquals(false, kh2LiveDone(title("Sephiroth"), null, checks { it.id != "sephiroth" }))
        assertEquals(true, kh2LiveDone(title("Lingering Will"), null, all))
        assertEquals(true, kh2LiveDone(title("Proof of Peace"), Kh2ProofsState(peace = 1), emptyList()))
        assertEquals(false, kh2LiveDone(title("Proof of Peace"), Kh2ProofsState(peace = 0), all))
    }

    @Test fun driveFormLinesShowLiveLevelsAndTickAtTheTopLevel() {
        val forms = Kh2FormsState(
            valor = Kh2FormState(unlocked = true, level = 7),
            wisdom = Kh2FormState(unlocked = true, level = 3),
            limit = Kh2FormState(unlocked = false, level = null),
            master = Kh2FormState(unlocked = true, level = null),
            final = Kh2FormState(unlocked = true, level = 1),
        )
        assertEquals(5, driveLines.count { kh2FormFor(it.title, forms) != null }) // every form has a line

        assertEquals("LV 7/7", kh2FormTag(kh2FormFor(driveTitle("Valor"), forms)))
        assertEquals(true, kh2LiveDone(driveTitle("Valor"), null, emptyList(), forms))
        assertEquals("LV 3/7", kh2FormTag(kh2FormFor(driveTitle("Wisdom"), forms)))
        assertEquals(false, kh2LiveDone(driveTitle("Wisdom"), null, emptyList(), forms))
        assertEquals("LOCKED", kh2FormTag(kh2FormFor(driveTitle("Limit"), forms))) // "Limit (FM)"
        assertNull(kh2LiveDone(driveTitle("Limit"), null, emptyList(), forms))
        assertNull(kh2FormTag(kh2FormFor(driveTitle("Master"), forms))) // level not read yet
        assertEquals("LV 1/7", kh2FormTag(kh2FormFor(driveTitle("Final"), forms)))

        assertNull(kh2FormFor(driveTitle("Summons"), forms))
        assertNull(kh2FormFor(title("Sephiroth"), forms))
        assertNull(kh2FormFor(driveTitle("Valor"), null))
        assertNull(kh2LiveDone(driveTitle("Valor"), null, emptyList(), null))
    }
}
