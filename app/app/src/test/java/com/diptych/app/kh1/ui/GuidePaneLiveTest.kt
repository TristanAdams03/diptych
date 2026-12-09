package com.diptych.app.kh1.ui

import com.diptych.app.kh1.CollectiblesSummary
import com.diptych.app.kh1.Kh1Guide
import com.diptych.app.kh1.MapView
import com.diptych.app.kh1.SynthesisStock
import com.diptych.app.kh1.WorldSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The 100% tab's live numbers come from the same [MapView] the rest of the screen draws. */
class GuidePaneLiveTest {
    private val traverseTown = WorldSummary(
        id = 3, name = "Traverse Town", roomsTotal = 10, chestsTotal = 21,
        chestsOpened = 12, current = true, trinitiesTotal = 10, trinitiesOpened = 3,
    )
    private val ultima = Kh1Guide.RECIPES.first { it.name == "Ultima Weapon" }
    private val fullStock = ultima.ingredients.map { SynthesisStock(it.material, it.count) }

    private fun view(col: CollectiblesSummary, worlds: List<WorldSummary> = listOf(traverseTown)) = MapView(
        worldName = "Traverse Town", roomName = "1st District", rooms = emptyList(), edges = emptyList(),
        chestsOpened = null, chestsTotal = 0, party = emptyList(), worlds = worlds, collectibles = col,
    )

    @Test fun puppiesPagesAndThisWorldAreLive() {
        val trios = List(33) { it < 10 }
        val live = kh1EndgameLive(view(CollectiblesSummary(puppiesFound = 42, puppyTriosFound = trios, tornPages = 3)))
        assertEquals(42, live.puppiesFound)
        assertEquals(99, live.puppiesTotal)
        assertEquals(10, live.puppyTrios)
        assertEquals(33, live.puppyTriosTotal)
        assertEquals(3, live.tornPages)
        assertEquals(traverseTown, live.here)
        assertEquals("Here 3/10★", kh1EndgameSectionLive("Trinities", live))
        assertNull(kh1EndgameSectionLive("Ansem's Reports", live))
    }

    @Test fun unreadPartsStayNull() {
        val live = kh1EndgameLive(
            view(
                CollectiblesSummary(puppiesFound = null, puppyTriosFound = List(33) { true }, tornPages = null),
                worlds = listOf(traverseTown.copy(current = false, chestsOpened = null, trinitiesOpened = null)),
            ),
        )
        assertNull(live.puppiesFound)
        assertNull(live.puppyTrios) // trio bits mean nothing without the puppy region
        assertNull(live.tornPages)
        assertNull(live.here)
        assertNull(live.ultimaShort) // no synthesis stock read
        assertNull(kh1EndgameSectionLive("Trinities", live))
        assertNull(kh1EndgameSectionLive("Ultimate Weapons", live))
    }

    @Test fun ultimaWeaponCountsTheMaterialsStillShort() {
        val ready = kh1EndgameLive(view(CollectiblesSummary(null, tornPages = null, synthMaterials = fullStock)))
        assertEquals(0, ready.ultimaShort)
        assertEquals("Ultima ready", kh1EndgameSectionLive("Ultimate Weapons", ready))

        val first = fullStock.first()
        val shortStock = listOf(first.copy(count = first.count - 2)) + fullStock.drop(1)
        val short = kh1EndgameLive(view(CollectiblesSummary(null, tornPages = null, synthMaterials = shortStock)))
        assertEquals(2, short.ultimaShort)
        assertEquals("Ultima: 2 short", kh1EndgameSectionLive("Ultimate Weapons", short))
    }

    @Test fun aWorldWithoutTrinitiesTagsNothing() {
        val live = kh1EndgameLive(
            view(CollectiblesSummary(null, tornPages = null), worlds = listOf(traverseTown.copy(trinitiesTotal = 0, trinitiesOpened = 0))),
        )
        assertNull(kh1EndgameSectionLive("Trinities", live))
    }
}
