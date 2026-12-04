package com.diptych.app.kh1

import com.diptych.app.kh1.TestData.data
import com.diptych.app.kh1.TestData.state
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapModelTest {
    @Test fun hollowBastionCountsAndHere() {
        val v = buildMapView(data, state(15, 6, TestData.hbRegions() + TestData.partyRegions()))
        assertEquals("Hollow Bastion", v.worldName)
        assertEquals("Lift Stop", v.roomName)
        assertEquals(listOf(6), v.rooms.filter { it.here }.map { it.id })
        val r6 = v.rooms.first { it.id == 6 }
        assertEquals(3, r6.opened); assertEquals(5, r6.total)
        assertEquals(0, v.rooms.first { it.id == 0 }.opened)
        assertEquals(3, v.chestsOpened); assertEquals(39, v.chestsTotal)
        assertEquals(5, v.roomChests.size)
        assertEquals(3, v.roomChests.count { it.opened == true })
        assertTrue(v.worlds.first { it.current }.trinitiesTotal >= 0)
        assertTrue(data.worlds.flatMap { it.chests }.any { it.isTrinity })
        assertEquals(false, v.isGummi)
        assertTrue(buildMapView(data, state(15, 6, TestData.partyRegions()).copy(inGummi = true)).isGummi)
        assertEquals(3, v.party.size)
        assertTrue(v.edges.isNotEmpty())
    }

    @Test fun failedRegionMakesRoomsUnknown() {
        val v = buildMapView(data, state(15, 6, TestData.partyRegions()))
        assertNull(v.rooms.first { it.id == 6 }.opened)
        assertNull(v.chestsOpened)
        assertEquals(39, v.chestsTotal)
    }

    @Test fun worldWithoutDataKeepsParty() {
        val v = buildMapView(data, state(99, 2, TestData.partyRegions()))
        assertEquals("World 99", v.worldName)
        assertTrue(v.rooms.isEmpty())
        assertEquals(57, v.party[0].hp)
    }

    @Test fun allFifteenPlayableWorldsHaveMaps() {
        val expectedIds = listOf(0, 1, 2, 3, 4, 5, 6, 8, 9, 10, 11, 12, 13, 15, 16)
        assertEquals(expectedIds, data.worlds.map { it.id })
        for (w in data.worlds) {
            assertTrue("world ${w.name} has no rooms", w.rooms.isNotEmpty())
        }
    }

    @Test fun hollowBastionStoryHighlightsNextAndLockedRooms() {
        val v = buildMapView(data, state(15, 5, TestData.hbRegions(storyByte = 60) + TestData.partyRegions()))
        assertEquals("Library", v.roomName)
        // 0x3C: Riku I beaten (0x32), before the Ansem/Riku cutscene in the Castle Chapel (0x46).
        assertTrue(v.nextHint!!.contains("Castle Chapel"))
        assertEquals(listOf(11), v.rooms.filter { it.next }.map { it.id })
        assertTrue(14 in v.rooms.filter { it.locked }.map { it.id })
    }

    @Test fun hollowBastionHintsFollowTheSourcedThresholds() {
        fun hint(b: Int) = buildMapView(data, state(15, 5, TestData.hbRegions(storyByte = b))).nextHint!!
        assertTrue(hint(0x31).contains("Riku"))
        assertTrue(hint(0x50).contains("Maleficent") && !hint(0x50).contains("Dragon"))
        assertTrue(hint(0x5A).contains("Dragon Maleficent"))
        assertTrue(hint(0x6D).contains("Dragon Maleficent"))
        assertTrue(hint(0x6E).contains("Riku"))
        assertTrue(hint(0x82).contains("Behemoth"))
    }

    private fun safe() = state(15, 4, TestData.partyRegions()).copy(inMenu = false, inCutscene = false, inGummi = false)

    @Test fun canActOnlyWhenEveryFlagReadsFalseAndMpIsKnown() {
        val v = buildMapView(data, safe())
        assertEquals(true, v.canAct)
        assertNull(v.busyReason)
    }

    @Test fun busyFlagsDisableActionsWithNeutralReasons() {
        val cases = mapOf(
            safe().copy(inCutscene = true) to BUSY_GAME,
            safe().copy(inMenu = true) to BUSY_MENU,
            safe().copy(inGummi = true) to BUSY_GUMMI,
        )
        for ((s, reason) in cases) {
            val v = buildMapView(data, s)
            assertEquals(false, v.canAct)
            assertEquals(reason, v.busyReason)
        }
        assertEquals("Game busy (cutscene, dialogue or loading)", BUSY_GAME)
        assertEquals("Menu open", BUSY_MENU)
        assertEquals("Gummi Ship", BUSY_GUMMI)
    }

    @Test fun unknownFlagsOrMpAreNotSafe() {
        for (s in listOf(safe().copy(inCutscene = null), safe().copy(inMenu = null), safe().copy(inGummi = null))) {
            val v = buildMapView(data, s)
            assertEquals(false, v.canAct)
            assertEquals(BUSY_UNKNOWN, v.busyReason)
        }
        val noMp = buildMapView(data, safe().copy(regions = emptyList()))
        assertEquals(false, noMp.canAct)
        assertEquals(BUSY_NO_MP, noMp.busyReason)
        assertEquals(false, buildMapView(data, state(15, 4, TestData.partyRegions())).canAct) // no flags at all
    }

    @Test fun noReasonEverSaysCutscenePlaying() {
        for (r in listOf(BUSY_GAME, BUSY_MENU, BUSY_GUMMI, BUSY_UNKNOWN, BUSY_NO_MP)) {
            assertTrue(r, !r.contains("Cutscene playing", ignoreCase = true))
        }
    }

    @Test fun unknownRoomIsNamedByNumber() {
        assertEquals("Room 99", buildMapView(data, state(15, 99, null)).roomName)
    }

    @Test fun allStoryWorldsDecodeHintsAndNextRooms() {
        fun viewFor(worldId: Int, roomId: Int, storyOffset: Long, storyByte: Int): MapView {
            val regions = listOf(com.diptych.app.net.RegionHex(storyOffset, "%02x".format(storyByte)))
            return buildMapView(data, state(worldId, roomId, regions))
        }
        // Early: Dive into the Heart (< 13 -> nextRoom 3, locked 4), Destiny Islands (< 26 -> nextRoom 0, locked 8).
        val dive = viewFor(0, 0, 0x2DEA861L, 0x05)
        assertTrue(dive.nextHint!!.contains("Awakening"))
        assertEquals(listOf(3), dive.rooms.filter { it.next }.map { it.id })
        assertEquals(listOf(4), dive.rooms.filter { it.locked }.map { it.id })

        // Mid: Traverse Town (< 23 -> Accessory Shop / 2nd District, room 10), Wonderland (Rabbit Hole fixed spelling + hint).
        val tt = viewFor(3, 0, 0x2DEA864L, 0x10)
        assertTrue(tt.nextHint!!.contains("Cid"))
        assertEquals(listOf(10), tt.rooms.filter { it.next }.map { it.id })

        val wl = viewFor(4, 0, 0x2DEA867L, 0x1E)
        assertEquals("Rabbit Hole", wl.roomName)
        assertTrue(wl.nextHint!!.contains("Trickmaster"))
        assertEquals(listOf(1), wl.rooms.filter { it.next }.map { it.id })

        // 100 Acre Wood (poohProgress 0x2DEB0A8) and Neverland (0x2DEA86D) and End of the World (0x2DEA86F).
        val pooh = viewFor(6, 0, 0x2DEB0A8L, 0x02)
        assertTrue(pooh.nextHint!!.contains("Rabbit"))
        assertEquals(listOf(2), pooh.rooms.filter { it.next }.map { it.id })

        val nl = viewFor(13, 0, 0x2DEA86DL, 0x56)
        assertTrue(nl.nextHint!!.contains("Clock Tower"))
        assertEquals(listOf(9), nl.rooms.filter { it.next }.map { it.id })

        val eotw = viewFor(16, 0, 0x2DEA86FL, 0x33)
        assertTrue(eotw.nextHint!!.contains("Final Rest"))
        assertEquals(listOf(32), eotw.rooms.filter { it.next }.map { it.id })

        // Cutscene-only world (Disney Castle) has no story table.
        assertNull(buildMapView(data, state(2, 0, emptyList())).nextHint)
    }

    @Test fun worldChestsMapsOpenedStateAcrossRooms() {
        val v = buildMapView(data, state(15, 5, TestData.hbRegions() + TestData.partyRegions()))
        // Room 6 (Lift Stop) is not the current room (we're in room 5 Library), yet worldChests has its live chests.
        val liftChests = v.worldChests[6]!!
        assertEquals(5, liftChests.size)
        assertEquals(3, liftChests.count { it.opened == true })
        assertEquals(2, liftChests.count { it.opened == false })
        // Empty world returns empty worldChests.
        assertTrue(buildMapView(data, state(99, 0, emptyList())).worldChests.isEmpty())
    }
}
