package com.diptych.app.kh2

import androidx.compose.ui.platform.LocalContext
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.diptych.app.kh1.ui.ConnectionLabel
import com.diptych.app.net.RegionHex
import com.diptych.app.notes.FieldNote
import org.junit.Rule
import org.junit.Test

/** AYN Thor bottom display: 1240x1080 px at 360 dpi landscape. */
class Kh2ScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig(
            screenWidth = 1240,
            screenHeight = 1080,
            xdpi = 360,
            ydpi = 360,
            density = Density.create(360),
            orientation = ScreenOrientation.LANDSCAPE,
        ),
        showSystemUi = false,
        useDeviceResolution = true,
    )

    private fun sampleState(data: Kh2Data): Pair<Kh2MapView, List<FieldNote>> {
        val bytes = ByteArray(data.chestWatchLength)
        bytes[0x23DF - 0x23A0] = 0x02 // GoA Map opened
        bytes[0x23C6 - 0x23A0] = 0x06 // Borough Drive Recovery & AP Boost opened
        val synthBytes = ByteArray(Kh2Data.SYNTH_WATCH_LENGTH)
        synthBytes[0x363B - Kh2Data.SYNTH_WATCH_START] = 7 // Orichalcum+
        synthBytes[0x364B - Kh2Data.SYNTH_WATCH_START] = 9 // Orichalcum
        synthBytes[0x36B0 - Kh2Data.SYNTH_WATCH_START] = 5 // Lost Illusion
        synthBytes[0x36B1 - Kh2Data.SYNTH_WATCH_START] = 3 // Manifest Illusion
        synthBytes[0x3612 - Kh2Data.SYNTH_WATCH_START] = 4 // Blazing Crystal
        val bossEarly = ByteArray(Kh2Data.BOSS_EARLY_WATCH_LENGTH)
        bossEarly[0x1CEB - Kh2Data.BOSS_EARLY_WATCH_START] = 0x10 // Data Axel
        bossEarly[0x1D26 - Kh2Data.BOSS_EARLY_WATCH_START] = 0x20 // Data Demyx
        val bossLate = ByteArray(Kh2Data.BOSS_LATE_WATCH_LENGTH)
        bossLate[0x1EDA - Kh2Data.BOSS_LATE_WATCH_START] = 0x05 // Data Saix + Data Xemnas
        val bossBonus = ByteArray(Kh2Data.BOSS_BONUS_WATCH_LENGTH)
        bossBonus[0x3708 - Kh2Data.BOSS_BONUS_WATCH_START] = 0x08 // Sephiroth
        bossBonus[0x370C - Kh2Data.BOSS_BONUS_WATCH_START] = 0x67 // Vexen/Lexaeus/Zexion + Roxas + Lingering Will
        fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
        val saveBase = Kh2Data.saveBaseForBuild("steam-1.0.0.10")!!
        val state = Kh2State(
            seq = 12L,
            ms = 9000L,
            worldId = 4,
            roomId = 26,
            doorId = 1,
            saveReady = true,
            inCutscene = false,
            battleType = 2,
            pauseMenu = 0,
            openMenu = 255,
            loading = false,
            munny = 12450,
            tornPages = 3,
            sora = Kh2SoraState(90, 120, 100, 140, 65, 4, 7, 55, weaponId = 499),
            allies = listOf(Kh2AllyState(80, 95, 50, 110, charId = 1), Kh2AllyState(110, 130, 70, 90, charId = 2)),
            forms = Kh2FormsState(
                valor = Kh2FormState(true, 5),
                wisdom = Kh2FormState(true, 4),
                limit = Kh2FormState(true, 6),
                master = Kh2FormState(true, 7),
                final = Kh2FormState(false, 2),
            ),
            magic = Kh2MagicState(fire = 3, blizzard = 2, thunder = 3, cure = 3, magnet = 2, reflect = 3),
            summons = Kh2SummonsState(stitch = true, chickenLittle = true, genie = true, peterPan = false),
            reportsMask = 167,
            proofs = Kh2ProofsState(connection = 1, nonexistence = 1, peace = 0),
            regions = listOf(
                RegionHex(saveBase + data.chestWatchStart, bytes.toHex()),
                RegionHex(saveBase + Kh2Data.SYNTH_WATCH_START, synthBytes.toHex()),
                RegionHex(saveBase + Kh2Data.BOSS_EARLY_WATCH_START, bossEarly.toHex()),
                RegionHex(saveBase + Kh2Data.BOSS_LATE_WATCH_START, bossLate.toHex()),
                RegionHex(saveBase + Kh2Data.BOSS_BONUS_WATCH_START, bossBonus.toHex()),
            ),
        )
        val view = buildKh2MapView(data, state, saveBase)
        val notes = listOf(
            FieldNote(1L, "Hollow Bastion · Garden of Assemblage: Proof of Nonexistence", done = false, tag = "CHEST"),
            FieldNote(2L, "Reflega opener on Data Demyx clones", done = false, tag = "BOSS"),
            FieldNote(3L, "Max Final Form in Yen Sid's Tower", done = true, tag = "FORM"),
        )
        return view to notes
    }

    @Test fun kh2Map() {
        paparazzi.snapshot {
            val data = loadKh2Data(LocalContext.current.assets)
            val (view, notes) = sampleState(data)
            Kh2Screen(view, ConnectionLabel.Connected, initialTab = Kh2Tab.Map, notes = notes)
        }
    }

    @Test fun kh2Forms() {
        paparazzi.snapshot {
            val data = loadKh2Data(LocalContext.current.assets)
            val (view, notes) = sampleState(data)
            Kh2Screen(view, ConnectionLabel.Connected, initialTab = Kh2Tab.Forms, notes = notes)
        }
    }

    @Test fun kh2Chests() {
        paparazzi.snapshot {
            val data = loadKh2Data(LocalContext.current.assets)
            val (view, notes) = sampleState(data)
            Kh2Screen(view, ConnectionLabel.Connected, initialTab = Kh2Tab.Chests, notes = notes)
        }
    }

    @Test fun kh2Endgame() {
        paparazzi.snapshot {
            val data = loadKh2Data(LocalContext.current.assets)
            val (view, notes) = sampleState(data)
            Kh2Screen(view, ConnectionLabel.Connected, initialTab = Kh2Tab.Chests, initialChestsSubTab = Kh2ChestsSubTab.Endgame, notes = notes)
        }
    }

    @Test fun kh2Synth() {
        paparazzi.snapshot {
            val data = loadKh2Data(LocalContext.current.assets)
            val (view, notes) = sampleState(data)
            Kh2Screen(view, ConnectionLabel.Connected, initialTab = Kh2Tab.Chests, initialChestsSubTab = Kh2ChestsSubTab.Synth, notes = notes)
        }
    }

    @Test fun kh2Notes() {
        paparazzi.snapshot {
            val data = loadKh2Data(LocalContext.current.assets)
            val (view, notes) = sampleState(data)
            Kh2Screen(view, ConnectionLabel.Connected, initialTab = Kh2Tab.Notes, notes = notes)
        }
    }
}
