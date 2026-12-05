package com.diptych.app.ttw

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.diptych.app.Fixtures
import com.diptych.app.LoopStatus
import com.diptych.app.kh1.ui.ConnectionLabel
import com.diptych.app.notes.FieldNote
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
            TtwInventoryItem("0001A6B9", "Lincoln's Repeater", count = 1, equipped = true, condition = 92.5, hotkey = 1),
            TtwInventoryItem("00004347", "10mm Pistol", count = 1, equipped = false, condition = 84.0, hotkey = 2),
            TtwInventoryItem("0000433C", "Hunting Rifle", count = 1, equipped = false, condition = 78.0),
        ),
        armor = listOf(
            TtwInventoryItem("0001CB5D", "Leather Armor", count = 1, equipped = true, dt = 10.0, condition = 88.0),
            TtwInventoryItem("00023030", "Armored Vault 101 Jumpsuit", count = 1, equipped = false, dt = 6.0, condition = 95.0),
        ),
        aid = listOf(
            TtwInventoryItem("00015169", "Stimpak", count = 6, hotkey = 4),
            TtwInventoryItem("00015167", "RadAway", count = 2),
            TtwInventoryItem("000151A3", "Purified Water", count = 3),
        ),
        ammo = listOf(
            TtwInventoryItem("00004241", "10mm Round", count = 48),
        ),
        misc = listOf(
            TtwInventoryItem("0000000A", "Bobby Pin", count = 14),
        ),
        caps = 482,
    )
    private val sampleChar = TtwCharacter(
        special = listOf(
            TtwStat("Strength", 6, 6), TtwStat("Perception", 7, 6), TtwStat("Endurance", 7, 7),
            TtwStat("Charisma", 4, 4), TtwStat("Intelligence", 8, 8), TtwStat("Agility", 7, 7), TtwStat("Luck", 6, 6),
        ),
        skills = listOf(
            TtwStat("Barter", 42, 40), TtwStat("Energy Weapons", 35, 35), TtwStat("Explosives", 30, 30),
            TtwStat("Guns", 82, 80), TtwStat("Lockpick", 75, 75), TtwStat("Medicine", 60, 60),
            TtwStat("Repair", 70, 70), TtwStat("Science", 65, 65), TtwStat("Sneak", 68, 65),
        ),
        perks = listOf(
            TtwPerk("Educated", rank = 1), TtwPerk("Toughness", rank = 2), TtwPerk("Small Frame", rank = 1, trait = true),
        ),
        reputations = listOf(
            TtwReputation("Megaton", 0.65, 0.0, "Liked"),
            TtwReputation("Goodsprings", 1.0, 0.0, "Idolized"),
            TtwReputation("NCR", 0.35, 0.1, "Accepted"),
            TtwReputation("Caesar's Legion", 0.0, 0.6, "Hated"),
        ),
    )
    private val sampleWorld = TtwWorldDump(
        worldspace = "Wasteland",
        cell = "Megaton",
        interior = false,
        pos = listOf(-4113.5, 5291.0, 1024.25),
        rotZ = 0.75,
        markers = listOf(
            TtwMapMarker("Megaton", 1, -4110.0, 5300.0, true),
            TtwMapMarker("Springvale", 2, -5200.0, 6400.0, true),
            TtwMapMarker("Vault 101", 14, -6100.0, 6800.0, true),
            TtwMapMarker("Super-Duper Mart", 6, -2400.0, 6900.0, false),
        ),
    )
    private val sampleQuests = TtwQuestLog(
        activeQuestId = "00014E86",
        quests = listOf(
            TtwQuest(
                "00014E86",
                "The Power of the Atom",
                active = true,
                stage = 20,
                objectives = listOf(
                    TtwObjective(10, "Talk to Sheriff Lucas Simms", completed = true),
                    TtwObjective(20, "Disarm the unexploded bomb in Megaton", completed = false),
                ),
            ),
            TtwQuest("00014EA3", "Following in His Footsteps", active = true, stage = 10),
        ),
    )
    private val sampleNotes = listOf(
        FieldNote(1L, "Check Moira's Wasteland Survival Guide at Craterside", done = false, tag = "QUEST"),
        FieldNote(2L, "Vault 101 Entrance (Wasteland)", done = true, tag = "LOC"),
    )
    private val live = TtwUi(
        connected = true,
        welcome = welcome,
        state = state,
        loop = LoopStatus.Alive,
        lastResult = "c1 ok {\"formId\":\"0007843F\",\"name\":\"Lincoln's Repeater\"}",
        inventory = sampleInv,
        character = sampleChar,
        quests = sampleQuests,
        worldDump = sampleWorld,
        actionNote = "Equipped Lincoln's Repeater",
    )

    private fun snap(ui: TtwUi, connection: ConnectionLabel = ConnectionLabel.Connected, initialTab: TtwTab = TtwTab.Status) {
        paparazzi.snapshot {
            CompanionFrame(onChoose = {}, onDiagnostics = {}) {
                TtwScreen(ui, connection, onEquip = {}, onDumpWorld = {}, notes = sampleNotes, initialTab = initialTab)
            }
        }
    }

    /** Megaton, in the game's own (amber) Pip-Boy colour. */
    @Test fun capitalWasteland() = snap(live)

    /** Gear & Aid inventory browser in Capital Wasteland amber. */
    @Test fun gearAndAid() = snap(live, initialTab = TtwTab.Gear)

    /** Character S.P.E.C.I.A.L., Skills & Perks tab in Pip-Boy amber. */
    @Test fun characterSheet() = snap(live, initialTab = TtwTab.Char)

    /** Quests log + Field Notes tab in Pip-Boy amber. */
    @Test fun questsAndNotes() = snap(live, initialTab = TtwTab.Quests)

    /** World Radar + Landmarks tab in Pip-Boy amber. */
    @Test fun worldRadar() = snap(live, initialTab = TtwTab.World)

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
