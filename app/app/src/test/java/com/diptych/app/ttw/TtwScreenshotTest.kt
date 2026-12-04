package com.diptych.app.ttw

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.diptych.app.Fixtures
import com.diptych.app.LoopStatus
import com.diptych.app.kh1.ui.ConnectionLabel
import com.diptych.app.shell.CompanionFrame
import org.junit.Rule
import org.junit.Test

/** The Thor bottom screen: 1240x1080 px at 360 dpi, same config as MapScreenshotTest. */
class TtwScreenshotTest {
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

    private val state = (parseTtw(Fixtures.load("ttw/state_spike.json")) as TtwMsg.State).data
    private val welcome = parseTtw(Fixtures.load("ttw/welcome.json")) as TtwMsg.Welcome
    private val sampleInv = TtwInventory(
        weapons = listOf(
            TtwInventoryItem("0001A6B9", "Lincoln's Repeater", count = 1, equipped = true),
            TtwInventoryItem("00004347", "10mm Pistol", count = 1, equipped = false),
            TtwInventoryItem("0000433C", "Hunting Rifle", count = 1, equipped = false),
        ),
        aid = listOf(
            TtwInventoryItem("00015169", "Stimpak", count = 6),
            TtwInventoryItem("00015167", "RadAway", count = 2),
            TtwInventoryItem("000151A3", "Purified Water", count = 3),
        ),
        caps = 482,
    )
    private val live = TtwUi(
        connected = true,
        welcome = welcome,
        state = state,
        loop = LoopStatus.Alive,
        lastResult = "c1 ok {\"formId\":\"0007843F\",\"name\":\"Lincoln's Repeater\"}",
        inventory = sampleInv,
        actionNote = "Equipped Lincoln's Repeater",
    )

    private fun snap(ui: TtwUi, connection: ConnectionLabel = ConnectionLabel.Connected, initialTab: TtwTab = TtwTab.Status) {
        paparazzi.snapshot {
            CompanionFrame(onChoose = {}, onDiagnostics = {}) {
                TtwScreen(ui, connection, onEquip = {}, onDumpWorld = {}, initialTab = initialTab)
            }
        }
    }

    /** Megaton, in the game's own (amber) Pip-Boy colour. */
    @Test fun capitalWasteland() = snap(live)

    /** Gear & Aid inventory browser in Capital Wasteland amber. */
    @Test fun gearAndAid() = snap(live, initialTab = TtwTab.Gear)

    /** No colours reported: stock green. An interior cell in the Mojave, hardcore, the loop stalled. */
    @Test fun mojaveInteriorStalled() = snap(
        live.copy(
            state = state.copy(
                colors = null, bInDCWasteland = 0, bInNVWasteland = 1, worldspace = null, cell = "Lucky 38 Presidential Suite",
                interior = true, hardcore = true, hp = 61.0, ap = 42.0, weight = 242.0, rads = 185.0,
                h2o = 180.0, fod = 120.0, slp = 65.0,
                limbs = TtwLimbs(head = 72, torso = 55, lArm = 100, rArm = 18, lLeg = 0, rLeg = 84),
            ),
            loop = LoopStatus.Stalled,
            actionNote = null,
        ),
    )

    @Test fun waiting() = snap(TtwUi(), ConnectionLabel.Waiting)

    @Test fun ttwNotLoaded() = snap(live, ConnectionLabel.Unsupported)

    @Test fun noSave() = snap(live.copy(state = state.copy(saveLoaded = false, hp = null, hpMax = null)))

    @Test fun diagnostics() {
        paparazzi.snapshot {
            TtwDiagnostics(live, listOf("12:00:00.000 connected", "12:00:00.050 welcome plugin=0.0.1-spike"), focusOn = true, {}, {}, {}, {})
        }
    }
}
