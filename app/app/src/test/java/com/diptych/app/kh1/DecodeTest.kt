package com.diptych.app.kh1

import com.diptych.app.kh1.TestData.data
import com.diptych.app.net.RegionHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeTest {
    @Test fun livePartyDecodes() {
        val p = decodeParty(data.party, TestData.partyRegions())
        assertEquals(
            listOf(
                PartyMember("Sora", 57, 57, 5, 5),
                PartyMember("Donald", 42, 42, 8, 8),
                PartyMember("Goofy", 63, 63, 4, 4),
            ),
            p,
        )
    }

    @Test fun emptySlotOmitsMemberAndUnknownIdIsGuest() {
        assertEquals(listOf("Sora", "Donald"), decodeParty(data.party, TestData.partyRegions("01ff")).map { it.name })
        assertEquals(listOf("Sora", "Guest", "Goofy"), decodeParty(data.party, TestData.partyRegions("5a02")).map { it.name })
        assertEquals(listOf("Sora", "Peter Pan"), decodeParty(data.party, TestData.partyRegions("08ff")).map { it.name })
        assertEquals(listOf("Sora", "Tarzan", "Ariel"), decodeParty(data.party, TestData.partyRegions("0306")).map { it.name })
        assertEquals(listOf("Sora", "Aladdin", "Jack"), decodeParty(data.party, TestData.partyRegions("0507")).map { it.name })
        assertEquals(listOf("Sora", "Pooh", "Beast"), decodeParty(data.party, TestData.partyRegions("0409")).map { it.name })
    }

    @Test fun storyStepDecodesFirstStepAboveProgressByte() {
        val hbStory = data.world(15)!!.story!!
        val step0 = decodeStoryStep(hbStory, listOf(RegionHex(TestData.HB_STORY, "00")))!!
        assertEquals(1, step0.nextRoom)
        val step60 = decodeStoryStep(hbStory, listOf(RegionHex(TestData.HB_STORY, "3c")))!!
        assertEquals(11, step60.nextRoom) // 0x3C < 0x46: Ansem/Riku cutscene, Castle Chapel (11)
        val stepDone = decodeStoryStep(hbStory, listOf(RegionHex(TestData.HB_STORY, "ff")))!!
        assertNull(stepDone.nextRoom)
        assertNull(decodeStoryStep(hbStory, emptyList()))
    }

    @Test fun soraStatusDecodesStatsSpellsAndEquippedItems() {
        val status = decodeSoraStatus(data.party, TestData.soraStatusRegions())
        assertEquals(42, status.level)
        assertEquals(38, status.ap)
        assertEquals(34, status.strength)
        assertEquals(32, status.defense)
        assertEquals("Divine Rose", status.weapon)
        assertEquals(
            listOf("Firaga", "Blizzara", "Thundara", "Cura", "Gravira", "Stopra"),
            status.spells.map { it.name },
        )
        // Equipped slots only: Ether, Elixir and Tent are stocked but not equipped, so they are not listed.
        assertEquals(listOf("Potion" to 6, "Hi-Potion" to 3), status.items.map { it.name to it.count })
        assertTrue(status.items.all { it.equipped })
        assertTrue(status.known)
        assertEquals(false, decodeSoraStatus(data.party, TestData.partyRegions()).known) // stats not watched
    }

    @Test fun soraStatusListsEquippedItemSlotsInOrder() {
        // Four slots: Potion, Hi-Potion, then two empty (0).
        assertEquals(listOf(1, 2, null, null), decodeSoraStatus(data.party, TestData.soraStatusRegions()).itemSlots)
        assertEquals(emptyList<Int?>(), decodeSoraStatus(data.party, TestData.partyRegions()).itemSlots) // unknown
    }

    @Test fun accessoriesSharedAbilitiesPuppiesTornPagesAndSynthDecode() {
        val synthShared = ByteArray(111).also {
            it[0x2DE9894 - 0x2DE9893] = 2 // Serenity Power (id 155)
            it[0x2DE9896 - 0x2DE9893] = 4 // Mythril Stone (id 157)
            it[0x2DE98CD - 0x2DE9893] = 1 // Torn Page id 212 in bag (vanilla KH1)
            it[0x2DE98CE - 0x2DE9893] = 1 // Torn Page id 213 in bag (vanilla KH1)
            it[0x2DE98E2 - 0x2DE9893] = 5 // Lucid Shard (id 233)
            it[0x2DE98F8 - 0x2DE9893] = 3 // Orichalcum (id 255)
            it[0x2DE98F9 - 0x2DE9893] = (0x80 or 1).toByte() // High Jump equipped
            it[0x2DE98FB - 0x2DE9893] = 3 // Glide unlocked (after a 0 gap)
        }
        val pupBytes = ByteArray(13).also {
            it[0] = 0xE0.toByte() // Puppies 1, 2, 3 (Trio 0 complete!)
        }
        val tornBytes = ByteArray(20).also {
            it[0] = 0 // Rando byte 0 -> should still detect 2 in bag + 1 converted = 3
            it[0x11] = 1 // Torn Page 3 converted in 100 Acre Wood
        }
        val regions = TestData.soraStatusRegions() + listOf(
            RegionHex(0x2DE9893L, synthShared.joinToString("") { "%02x".format(it) }),
            RegionHex(0x2DEA760L, tornBytes.joinToString("") { "%02x".format(it) }),
            RegionHex(0x2DEAA63L, pupBytes.joinToString("") { "%02x".format(it) }),
        )
        val shared = decodeSharedAbilities(data.party, regions)
        assertEquals(listOf("High Jump", "Glide"), shared.map { it.name })
        assertTrue(shared[0].equipped)
        assertEquals(false, shared[1].equipped)
        val col = decodeCollectibles(data.party, regions)
        assertEquals(3, col.puppiesFound)
        assertTrue(col.puppyTriosFound[0])
        assertEquals(false, col.puppyTriosFound[1])
        assertEquals(3, col.tornPages)
        assertEquals(2, col.synthMaterials.first { it.name == "Serenity Power" }.count)
        assertEquals(5, col.synthMaterials.first { it.name == "Lucid Shard" }.count)
        assertEquals(3, col.synthMaterials.first { it.name == "Orichalcum" }.count)
    }

    @Test fun egsBuildShiftOffsetsByA00() {
        val egsParty = data.party.forBuild("egs-1.0.0.10")
        assertEquals(data.party.battleBlock.offset + 0xA00L, egsParty.battleBlock.offset)
        assertEquals(0x22DB02EL, egsParty.swap?.offset)
        assertNull(egsParty.commandMenu)
        val hbEgs = data.world(15)!!.forBuild("egs-1.0.0.10")
        assertEquals(data.world(15)!!.chests[0].offset + 0xA00L, hbEgs.chests[0].offset)
    }

    @Test fun actionStateDecodesShortcutsSwapAndCommandMenu() {
        val a = decodeActionState(data.party, TestData.actionRegions(shortcuts = "0003ff", swap = "01", menuType = 0))
        assertEquals(listOf(0, 3, null), a.shortcuts) // Fire, Cure, empty
        assertEquals(1, a.swap)
        assertEquals(CommandMenuState(type = 0, cursor = 0, partyHover = 0, itemHover = 0), a.menu)
    }

    @Test fun actionStateOutOfRangeBytesAreEmptyOrUnknown() {
        // 9 is no spell (0..6): an empty slot, not a wrong spell. A swap byte other than 0/1 is unknown.
        val a = decodeActionState(data.party, TestData.actionRegions(shortcuts = "0609ff", swap = "02"))
        assertEquals(listOf(6, null, null), a.shortcuts)
        assertNull(a.swap)
    }

    @Test fun unreadableActionBytesAreUnknown() {
        assertEquals(ActionState(), decodeActionState(data.party, emptyList()))
        val a = decodeActionState(data.party, TestData.actionRegions(shortcuts = null, swap = null, menuType = null))
        assertEquals(ActionState(), a)
    }

    @Test fun nullHexGivesNullFields() {
        val r = TestData.partyRegions().map { if (it.offset == TestData.PARTY_BASE + 256) it.copy(hex = null) else it }
        val p = decodeParty(data.party, r)
        assertEquals(PartyMember("Donald", null, null, null, null), p[1])
        assertEquals(57, p[0].hp)
    }

    @Test fun noRegionsGivesUnknownSoraOnly() {
        assertEquals(listOf(PartyMember("Sora", null, null, null, null)), decodeParty(data.party, emptyList()))
    }

    private val bitChest = Chest("c", 0, 100, bit = 3)
    private val atLeastChest = Chest("e", 0, 101, atLeast = 2)

    @Test fun chestBitAndAtLeast() {
        val r = listOf(RegionHex(100, "0801"))
        assertEquals(true, chestOpened(bitChest, r))
        assertEquals(false, chestOpened(atLeastChest, r))
        assertEquals(true, chestOpened(atLeastChest, listOf(RegionHex(100, "0802"))))
        assertEquals(false, chestOpened(bitChest, listOf(RegionHex(100, "f7"))))
    }

    @Test fun uncoveredOrFailedRegionIsNull() {
        assertNull(chestOpened(bitChest, listOf(RegionHex(200, "ff"))))
        assertNull(chestOpened(bitChest, listOf(RegionHex(100, null))))
        assertNull(chestOpened(atLeastChest, listOf(RegionHex(100, "08"))))
    }

    @Test fun malformedHexDecodesToNullWithoutThrowing() {
        for (bad in listOf("0", "zz", "+f", "-1", "080", "")) {
            assertNull(bad, chestOpened(bitChest, listOf(RegionHex(100, bad))))
        }
        // short region: a battle block truncated below the member span gives null fields, not an exception
        val short = TestData.partyRegions().map { if (it.offset == TestData.PARTY_BASE) it.copy(hex = "3900") else it }
        assertEquals(PartyMember("Sora", null, null, null, null), decodeParty(data.party, short)[0])
        // chest straddling a region end
        assertNull(chestOpened(Chest("s", 0, 101, bit = 0), listOf(RegionHex(100, "01"))))
    }

    @Test fun highBitU32NeverGoesNegative() {
        val r = TestData.partyRegions().map { if (it.offset == TestData.PARTY_BASE) it.copy(hex = "ffffffff" + "39000000".repeat(3)) else it }
        assertEquals(Int.MAX_VALUE, decodeParty(data.party, r)[0].hp)
    }

    @Test fun cachedHexDecodeHandlesMutationIsolationUpperCaseAndEviction() {
        val regions = listOf(RegionHex(200, "0Abf"))
        assertEquals(0x0A, readU8(regions, 200))
        assertEquals(0xBF, readU8(regions, 201))
        val copy = readBytes(regions, 200, 2)!!
        copy[0] = 0x77
        copy[1] = 0x77
        // Mutating readBytes's returned array must not taint cached hex decodes.
        assertEquals(0x0A, readU8(regions, 200))
        assertEquals(0xBF, readU8(regions, 201))
        // Evict more than the 32-slot hex cache, then verify re-decoding still yields the exact bytes.
        for (i in 0..40) {
            val hex = String.format("%02x", i)
            assertEquals(i, readU8(listOf(RegionHex(500, hex)), 500))
        }
        assertEquals(0x0A, readU8(regions, 200))
    }
}
