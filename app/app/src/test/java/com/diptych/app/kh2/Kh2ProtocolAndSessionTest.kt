package com.diptych.app.kh2

import com.diptych.app.kh1.Region
import com.diptych.app.net.RegionHex
import com.diptych.app.net.ServerMsg
import com.diptych.app.service.ConnectionSnapshot
import com.diptych.app.ttw.diagnosticsGame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Kh2ProtocolAndSessionTest {
    private fun fixtureText(name: String): String =
        javaClass.getResourceAsStream("/fixtures/kh2/$name")!!.bufferedReader().readText()

    private fun loadAssetsData(): Kh2Data {
        val candidates = listOf(
            File("src/main/assets/kh2/worlds.json"),
            File("app/src/main/assets/kh2/worlds.json"),
        )
        val file = candidates.firstOrNull { it.isFile } ?: error("kh2/worlds.json not found")
        return file.inputStream().use(::loadKh2Data)
    }

    @Test fun parsesAllProtocolFixtures() {
        val wSteam = (parseKh2(fixtureText("welcome_steam.json")) as Kh2Msg.Welcome).welcome
        assertEquals("kh2", wSteam.gameId)
        assertEquals("steam-1.0.0.10", wSteam.gameBuild)
        assertTrue(wSteam.supported)
        assertEquals(listOf("spike", "watch"), wSteam.features)

        val wUnsup = (parseKh2(fixtureText("welcome_unsupported.json")) as Kh2Msg.Welcome).welcome
        assertFalse(wUnsup.supported)

        val state = (parseKh2(fixtureText("state_spike.json")) as Kh2Msg.State).data
        assertEquals(4, state.worldId)
        assertEquals(26, state.roomId)
        assertEquals(4660, state.doorId)
        assertEquals(55, state.sora?.level)
        assertEquals(4, state.sora?.drive)
        assertEquals(499, state.sora?.weaponId)
        assertEquals(12450, state.munny)
        assertEquals(3, state.tornPages)
        assertEquals(1, state.allies?.get(0)?.charId)
        assertEquals(3, state.magic?.reflect)
        assertEquals(true, state.summons?.stitch)
        assertEquals(true, state.summons?.genie)
        assertEquals(167, state.reportsMask)
        assertEquals(true, state.forms?.valor?.unlocked)
        assertEquals(false, state.forms?.final?.unlocked)
        assertEquals(2, state.proofs?.count)
        assertEquals(state.steady(), state.copy(seq = 999L, ms = 123L).steady())

        val stateUnsup = (parseKh2(fixtureText("state_unsupported.json")) as Kh2Msg.State).data
        assertNull(stateUnsup.worldId)
        assertNull(stateUnsup.sora)

        val stateWatch = (parseKh2(fixtureText("state_watch.json")) as Kh2Msg.State).data
        assertEquals(1, stateWatch.regions?.size)
    }

    @Test fun loadsKh2AssetsAndBuildsViewWithChestBits() {
        val data = loadAssetsData()
        assertEquals(18, data.worlds.size)
        assertEquals("Hollow Bastion", data.world(4)?.name)
        assertEquals("Garden of Assemblage", data.room(4, 26)?.name)
        assertEquals(8, data.primaryRoomId(4, 19)) // Bailey (Event) -> Bailey (8)

        // Garden of Assemblage Map chest is Save+0x23DF bit 1 (0x23DF - 0x23A0 = 0x3F = byte index 63, bit 1 = 0x02).
        val bytes = ByteArray(data.chestWatchLength)
        bytes[0x23DF - 0x23A0] = 0x02
        val synthBytes = ByteArray(Kh2Data.SYNTH_WATCH_LENGTH)
        synthBytes[0x363B - Kh2Data.SYNTH_WATCH_START] = 7 // Orichalcum+
        synthBytes[0x36B0 - Kh2Data.SYNTH_WATCH_START] = 4 // Lost Illusion
        val bossEarly = ByteArray(Kh2Data.BOSS_EARLY_WATCH_LENGTH)
        bossEarly[0x1CEB - Kh2Data.BOSS_EARLY_WATCH_START] = 0x10 // Data Axel
        val bossLate = ByteArray(Kh2Data.BOSS_LATE_WATCH_LENGTH)
        bossLate[0x1EDA - Kh2Data.BOSS_LATE_WATCH_START] = 0x04 // Data Xemnas
        val bossBonus = ByteArray(Kh2Data.BOSS_BONUS_WATCH_LENGTH)
        bossBonus[0x3708 - Kh2Data.BOSS_BONUS_WATCH_START] = 0x08 // Sephiroth
        bossBonus[0x370C - Kh2Data.BOSS_BONUS_WATCH_START] = 0x41 // Vexen + Lingering Will
        fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
        val saveBase = Kh2Data.saveBaseForBuild("steam-1.0.0.10")!!
        val state = (parseKh2(fixtureText("state_spike.json")) as Kh2Msg.State).data.copy(
            regions = listOf(
                RegionHex(saveBase + data.chestWatchStart, bytes.toHex()),
                RegionHex(saveBase + Kh2Data.SYNTH_WATCH_START, synthBytes.toHex()),
                RegionHex(saveBase + Kh2Data.BOSS_EARLY_WATCH_START, bossEarly.toHex()),
                RegionHex(saveBase + Kh2Data.BOSS_LATE_WATCH_START, bossLate.toHex()),
                RegionHex(saveBase + Kh2Data.BOSS_BONUS_WATCH_START, bossBonus.toHex()),
            ),
        )

        val view = buildKh2MapView(data, state, saveBase)
        assertEquals("Hollow Bastion", view.worldName)
        assertEquals("Garden of Assemblage", view.roomName)
        assertEquals(26, view.primaryRoomId)
        assertEquals("Fenrir", view.weaponName)
        assertEquals(12450, view.munny)
        assertEquals(listOf("Donald", "Goofy"), view.allyViews.map { it.name })
        assertEquals(7, view.synthMaterials.first { it.id == "orichalcum_plus" }.count)
        assertEquals(4, view.synthMaterials.first { it.id == "lost_illusion" }.count)
        assertEquals(true, view.endgameChecks.first { it.id == "sephiroth" }.defeated)
        assertEquals(true, view.endgameChecks.first { it.id == "lingering_will" }.defeated)
        assertEquals(true, view.endgameChecks.first { it.id == "data_axel" }.defeated)
        assertEquals(true, view.endgameChecks.first { it.id == "data_xemnas" }.defeated)
        assertEquals(false, view.endgameChecks.first { it.id == "data_saix" }.defeated)
        val goaMap = view.currentWorldChests.first { it.name.contains("GoA Map") }
        assertEquals(true, goaMap.opened)
        val lostIllusion = view.currentWorldChests.first { it.name.contains("Lost Illusion") }
        assertEquals(false, lostIllusion.opened)
    }

    @Test fun sessionWatchesChestSpanAndRoutesDiagnostics() {
        val data = loadAssetsData()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val watches = mutableListOf<List<Region>>()
        val events = MutableSharedFlow<ServerMsg>(extraBufferCapacity = 8)
        val link = object : Kh2Link {
            override val events: Flow<ServerMsg> = events
            override fun watch(regions: List<Region>): String? {
                watches += regions
                return "c1"
            }
        }
        val uiFlow = MutableStateFlow(Kh2Ui())
        val session = Kh2Session(link, uiFlow, data, scope)

        val welcome = (parseKh2(fixtureText("welcome_steam.json")) as Kh2Msg.Welcome).welcome
        events.tryEmit(welcome)
        assertEquals(1, watches.size)
        assertEquals(
            listOf(
                Region(0x09A98B0L + 0x23A0, 64),
                Region(0x09A98B0L + Kh2Data.SYNTH_WATCH_START, Kh2Data.SYNTH_WATCH_LENGTH),
                Region(0x09A98B0L + Kh2Data.BOSS_EARLY_WATCH_START, Kh2Data.BOSS_EARLY_WATCH_LENGTH),
                Region(0x09A98B0L + Kh2Data.BOSS_LATE_WATCH_START, Kh2Data.BOSS_LATE_WATCH_LENGTH),
                Region(0x09A98B0L + Kh2Data.BOSS_BONUS_WATCH_START, Kh2Data.BOSS_BONUS_WATCH_LENGTH),
            ),
            watches.single(),
        )

        val st = (parseKh2(fixtureText("state_spike.json")) as Kh2Msg.State).data
        uiFlow.value = Kh2Ui(connected = true, welcome = welcome, state = st)
        assertNotNull(session.view.value)
        assertEquals("Hollow Bastion", session.view.value?.worldName)

        val snap = ConnectionSnapshot(welcome = welcome, kh2 = uiFlow.value, kh2View = session.view.value)
        assertEquals(KH2_ID, diagnosticsGame(snap))

        scope.cancel()
    }
}
