package com.diptych.app.kh1

/**
 * Static KH1 Final Mix (HD 1.5 ReMIX) 100% guide data: per-world checklists, the Final Mix
 * Moogle synthesis list, material farming hints and the post-game checklist.
 *
 * Sources: khwiki.com (Moogle_Shop FM recipe table, Synthesis set rules, Synthesis_material
 * drops, Ansem_Reports, Trinity, Postcard, Hades_Cup, Hercules_Cup, Kurt_Zisa, Ultima_Weapon,
 * Save_the_Queen, Save_the_King), read 2026-12-08. Text marked "(check in game)" was not
 * confirmed by those pages.
 *
 * Material names are exactly the 34 `synth.materials` names in assets/kh1/party.json so they
 * line up with [SynthesisStock] read from the save.
 */

data class WorldGuideEntry(
    val worldId: Int,
    val worldName: String,
    val summary: String,
    val steps: List<String>,
    val missablesOrRevisits: List<String>,
    val puppies: List<String>,
    val bossesAndUnlocks: List<String>,
)

data class SynthIngredient(val material: String, val count: Int)

data class SynthRecipe(
    val name: String,
    val tier: Int,
    val category: String,
    val ingredients: List<SynthIngredient>,
    val note: String = "",
)

data class RecipeStatus(
    val craftableNow: Boolean,
    val missing: List<Pair<String, Int>>,
    val ownedByMaterial: Map<String, Int>,
)

data class GuideSection(val title: String, val entries: List<String>)

object Kh1Guide {

    /** The 34 synthesis materials, in party.json order. */
    val SYNTH_MATERIALS: List<String> = listOf(
        "Fury Stone", "Power Stone", "Energy Stone", "Blazing Stone", "Frost Stone",
        "Lightning Stone", "Dazzling Stone", "Stormy Stone", "Serenity Power", "Dark Matter",
        "Mythril Stone", "Lucid Shard", "Lucid Gem", "Lucid Crystal", "Spirit Shard", "Spirit Gem",
        "Power Shard", "Power Gem", "Power Crystal", "Blaze Shard", "Blaze Gem", "Frost Shard",
        "Frost Gem", "Thunder Shard", "Thunder Gem", "Shiny Crystal", "Bright Shard", "Bright Gem",
        "Bright Crystal", "Mystery Goo", "Gale", "Mythril Shard", "Mythril", "Orichalcum",
    )

    /** Unique items synthesized before each tier opens (FM). Tier VI needs all 30 of Tiers I-V. */
    val TIER_UNLOCKS: Map<Int, String> = mapOf(
        1 to "Available when the Traverse Town Moogle workshop opens",
        2 to "After 3 unique items synthesized",
        3 to "After 9 unique items synthesized",
        4 to "After 15 unique items synthesized (also grants Encounter Plus)",
        5 to "After 21 unique items synthesized",
        6 to "After all 30 items of Tiers I-V synthesized",
    )

    private fun r(name: String, tier: Int, category: String, vararg ing: Pair<String, Int>, note: String = "") =
        SynthRecipe(name, tier, category, ing.map { SynthIngredient(it.first, it.second) }, note)

    /** All 33 Final Mix synthesis recipes (khwiki Moogle_Shop, Final Mix table). */
    val RECIPES: List<SynthRecipe> = listOf(
        // Tier I
        r("Mega-Potion", 1, "Consumable", "Spirit Shard" to 1, "Power Shard" to 1, "Mythril Shard" to 4),
        r("Cottage", 1, "Consumable", "Lucid Shard" to 1, "Bright Shard" to 1),
        r("Energy Bangle", 1, "Accessory", "Spirit Shard" to 2, "Bright Shard" to 1),
        r("Power Chain", 1, "Accessory", "Power Shard" to 2, "Lucid Shard" to 1),
        r("Magic Armlet", 1, "Accessory", "Blaze Shard" to 3, "Frost Shard" to 3, "Thunder Shard" to 3),
        r("EXP Earring", 1, "Accessory", "Fury Stone" to 1, "Power Stone" to 1, "Mythril Stone" to 1,
            "Serenity Power" to 1, "Dark Matter" to 3, note = "Final Mix addition"),
        // Tier II
        r("Mega-Ether", 2, "Consumable", "Blaze Shard" to 1, "Frost Shard" to 1, "Thunder Shard" to 1, "Mythril" to 2),
        r("Guard Earring", 2, "Accessory", "Bright Shard" to 3, "Frost Shard" to 1, "Mythril Shard" to 3),
        r("Angel Bangle", 2, "Accessory", "Thunder Shard" to 3, "Bright Gem" to 1),
        r("Golem Chain", 2, "Accessory", "Blaze Shard" to 3, "Spirit Gem" to 1),
        r("Rune Armlet", 2, "Accessory", "Blaze Gem" to 3, "Frost Gem" to 3, "Thunder Gem" to 3),
        r("Moogle Badge", 2, "Accessory", "Blazing Stone" to 1, "Frost Stone" to 1, "Lightning Stone" to 1,
            "Mythril" to 5, "Orichalcum" to 3, note = "Final Mix addition"),
        // Tier III
        r("AP Up", 3, "Stat-up", "Blaze Gem" to 2, "Frost Gem" to 2, "Thunder Gem" to 2, "Mythril" to 4),
        r("Dark Ring", 3, "Accessory", "Lucid Gem" to 2, "Bright Gem" to 2),
        r("Master Earring", 3, "Accessory", "Spirit Shard" to 5, "Spirit Gem" to 3, "Fury Stone" to 1),
        r("Gaia Bangle", 3, "Accessory", "Lucid Shard" to 5, "Lucid Gem" to 3, "Lightning Stone" to 1),
        r("Titan Chain", 3, "Accessory", "Power Shard" to 5, "Power Gem" to 3, "Power Stone" to 1),
        r("Mythril", 3, "Material", "Mythril Shard" to 5, "Mythril Stone" to 1, "Mystery Goo" to 1,
            note = "Final Mix addition; feeds Mega-Ether, AP Up, Moogle Badge, Dark Matter"),
        // Tier IV
        r("Elixir", 4, "Consumable", "Power Crystal" to 1, "Shiny Crystal" to 1, "Bright Crystal" to 2, "Orichalcum" to 3),
        r("Defense Up", 4, "Stat-up", "Lucid Shard" to 3, "Bright Shard" to 3, "Bright Gem" to 2,
            "Power Crystal" to 1, "Orichalcum" to 5),
        r("Heartguard", 4, "Accessory", "Lucid Gem" to 3, "Lucid Crystal" to 1, "Bright Crystal" to 1),
        r("Three Stars", 4, "Accessory", "Power Gem" to 5, "Mystery Goo" to 3, "Shiny Crystal" to 1),
        r("Atlas Armlet", 4, "Accessory", "Blaze Shard" to 5, "Frost Shard" to 5, "Thunder Shard" to 5,
            "Mystery Goo" to 1, "Dark Matter" to 3),
        r("Crystal Crown", 4, "Accessory", "Lucid Crystal" to 5, "Power Crystal" to 1, "Shiny Crystal" to 1,
            "Blazing Stone" to 3, "Frost Stone" to 3),
        // Tier V
        r("Megalixir", 5, "Consumable", "Lucid Gem" to 5, "Lucid Crystal" to 3, "Gale" to 2, "Dark Matter" to 1),
        r("Power Up", 5, "Stat-up", "Spirit Shard" to 5, "Spirit Gem" to 3, "Power Shard" to 5,
            "Power Gem" to 3, "Dark Matter" to 1),
        r("Cosmic Arts", 5, "Accessory", "Bright Shard" to 5, "Bright Gem" to 3, "Bright Crystal" to 1,
            "Mythril Stone" to 3, note = "Final Mix addition"),
        r("EXP Bracelet", 5, "Accessory", "Energy Stone" to 1, "Dazzling Stone" to 1, "Stormy Stone" to 1,
            "Orichalcum" to 8, "Dark Matter" to 3, note = "Final Mix addition"),
        r("Ribbon", 5, "Accessory", "Blaze Gem" to 5, "Frost Gem" to 5, "Thunder Gem" to 5, "Gale" to 1,
            "Serenity Power" to 3),
        r("Dark Matter", 5, "Material", "Lucid Shard" to 9, "Gale" to 1, "Mythril" to 2,
            note = "Final Mix addition; no enemy drops it, so synthesize extras for Ultima Weapon"),
        // Tier VI
        r("Fantasista", 6, "Weapon (Donald)", "Fury Stone" to 3, "Power Stone" to 3, "Mythril Stone" to 3,
            "Energy Stone" to 5, note = "Final Mix addition (sometimes listed as \"Fantasia\")"),
        r("Seven Elements", 6, "Weapon (Goofy)", "Blazing Stone" to 3, "Frost Stone" to 3,
            "Lightning Stone" to 3, "Dazzling Stone" to 5, note = "Final Mix addition"),
        r("Ultima Weapon", 6, "Keyblade", "Thunder Gem" to 5, "Mystery Goo" to 5, "Serenity Power" to 3,
            "Stormy Stone" to 3, "Dark Matter" to 3,
            note = "Final Mix recipe (original KH1: Lucid/Power/Thunder Gem x5, Mystery Goo x3, Gale x3)"),
    )

    /**
     * Where to get each material. Drop enemies are from khwiki's Synthesis_material table; the
     * world listed for each enemy is where it commonly appears (check in game for FM-only foes).
     */
    val SYNTH_FARM_SPOTS: Map<String, String> = linkedMapOf(
        "Fury Stone" to "Gigas Shadow (FM) - Hollow Bastion / End of the World",
        "Power Stone" to "Sniperwild (FM) - late-game Deep Jungle / End of the World (check in game)",
        "Energy Stone" to "Stealth Soldier (FM) - late-game revisits (check in game)",
        "Blazing Stone" to "Chimera (FM) - late-game revisits (check in game)",
        "Frost Stone" to "Grand Ghost (FM) - Halloween Town / late game (check in game)",
        "Lightning Stone" to "Black Ballade (FM) - late-game revisits (check in game)",
        "Dazzling Stone" to "Jet Balloon (FM) - late-game revisits (check in game)",
        "Stormy Stone" to "Neoshadow (FM) - Hollow Bastion / End of the World",
        "Serenity Power" to "Pink Agaricus (FM) - rare mushroom spawn (check in game)",
        "Dark Matter" to "No enemy drops - chests (Wonderland, Agrabah, Monstro, Halloween Town, 100 Acre Wood, " +
            "Hollow Bastion, End of the World) or synthesize (Tier V)",
        "Mythril Stone" to "Pot Scorpion (FM) - Agrabah",
        "Lucid Shard" to "Shadow - Traverse Town (also White Mushroom, Gigas Shadow)",
        "Lucid Gem" to "Wight Knight / Gargoyle - Halloween Town",
        "Lucid Crystal" to "Darkball - Hollow Bastion / End of the World",
        "Spirit Shard" to "Soldier / Large Body - Traverse Town",
        "Spirit Gem" to "Air Soldier - Traverse Town",
        "Power Shard" to "Powerwild / Bouncywild - Deep Jungle",
        "Power Gem" to "Pirate / Air Pirate / Battleship - Neverland",
        "Power Crystal" to "Wyvern - Hollow Bastion",
        "Blaze Shard" to "Red Nocturne - Traverse Town",
        "Blaze Gem" to "Bandit / Fat Bandit - Agrabah",
        "Frost Shard" to "Blue Rhapsody - Traverse Town",
        "Frost Gem" to "Sea Neon / Sheltering Zone - Atlantica",
        "Thunder Shard" to "Yellow Opera - Traverse Town",
        "Thunder Gem" to "Screwdiver / Aquatank - Atlantica",
        "Shiny Crystal" to "Wizard - Hollow Bastion",
        "Bright Shard" to "Green Requiem - Traverse Town / Hollow Bastion",
        "Bright Gem" to "Search Ghost - Monstro / Halloween Town",
        "Bright Crystal" to "Defender - Hollow Bastion",
        "Mystery Goo" to "White Mushroom / Black Fungus / Rare Truffle (mushroom Heartless, several worlds)",
        "Gale" to "Invisible / Angel Star - End of the World",
        "Mythril Shard" to "Pot Spider / Barrel Spider - Agrabah, Behemoth; many chests in every world",
        "Mythril" to "Behemoth - Hollow Bastion / End of the World; Angel Star; or synthesize (Tier III)",
        "Orichalcum" to "Behemoth / Invisible - End of the World; chests; postcard #8 reward (cannot be synthesized)",
    )

    /**
     * Compares a recipe with the save's synthesis stock. Names are matched exactly; materials
     * absent from [stock] count as 0. [RecipeStatus.missing] lists (material, shortfall).
     */
    fun evaluateRecipe(recipe: SynthRecipe, stock: List<SynthesisStock>): RecipeStatus {
        val have = HashMap<String, Int>()
        for (s in stock) have[s.name] = (have[s.name] ?: 0) + s.count.coerceAtLeast(0)
        val owned = linkedMapOf<String, Int>()
        val missing = ArrayList<Pair<String, Int>>()
        for (ing in recipe.ingredients) {
            val n = have[ing.material] ?: 0
            owned[ing.material] = n
            if (n < ing.count) missing += ing.material to (ing.count - n)
        }
        return RecipeStatus(craftableNow = missing.isEmpty(), missing = missing, ownedByMaterial = owned)
    }

    // ---- worlds ---------------------------------------------------------------------------

    val WORLDS: List<WorldGuideEntry> = listOf(
        WorldGuideEntry(
            1, "Destiny Islands",
            "Opening island. Gather raft supplies and spar with Riku, Tidus, Wakka and Selphie.",
            listOf(
                "Collect raft materials (logs, cloth, rope) and the day-2 food items for Kairi",
                "Spar with Tidus, Wakka and Selphie, then race Riku",
                "Open the Secret Place and the island chests before the storm night",
            ),
            listOf("Island chests are only available before the storm; the island cannot be revisited"),
            emptyList(),
            listOf("Darkside (storm night)"),
        ),
        WorldGuideEntry(
            3, "Traverse Town",
            "Hub world. Moogle synthesis workshop, Accessory/Item shops, 10 Trinity marks and 10 postcards.",
            listOf(
                "Mail all 10 postcards in the red mailbox in the First District",
                "Postcard 1: hit the fan in the Item Shop",
                "Postcard 2: chest on the Accessory Shop roof",
                "Postcard 3: balcony chest; activate the Blue Trinity near the Item Shop",
                "Postcard 4: blue safe by the Synthesis Shop door (after talking to Leon or Yuffie in the Green Room)",
                "Postcard 5: examine the messages on the Synthesis Shop wall",
                "Postcard 6: examine the pot in Geppetto's House",
                "Postcard 7: chest on the small awning by the First District door (Second District)",
                "Postcards 8-9: examine the clock in the Gizmo Shop (two postcards)",
                "Postcard 10: end of the Third District balcony, reached from the Second District rooftops",
                "Postcard rewards in order: Cottage, Mythril Shard, Mega-Potion, Mega-Ether, Mythril, Elixir, " +
                    "Megalixir, Orichalcum, AP Up (FM), Defense Up (FM)",
                "Activate all 10 Trinity marks (Blue 4, Red 3, Green 1, Yellow 1, White 1)",
                "Synthesize at the Moogle workshop as new materials come in",
            ),
            listOf(
                "Red/Yellow/White Trinities need Trinity Charge, Push and Detect: revisit after learning them",
                "Dalmatian house in the Third District is where found puppies are returned",
            ),
            listOf("Puppies 4-6: chest in the alley behind the Item Shop (Red Trinity)"),
            listOf("Guard Armor (first visit)", "Opposite Armor (revisit)", "Seal the Keyhole (unlocks Coliseum cups)"),
        ),
        WorldGuideEntry(
            4, "Wonderland",
            "Lotus Forest, Bizarre Room and Queen's Castle; several chests need High Jump or size changes.",
            listOf(
                "Collect the four pieces of evidence and clear the trial",
                "Open the Bizarre Room and Lotus Forest chests (use the bottle potions to shrink/grow)",
                "Activate the 5 Trinity marks (Blue 2, Green 2, White 1)",
                "Seal the Keyhole after the Trickmaster fight",
            ),
            listOf("Lotus Forest hidden chests: revisit with High Jump / Glide (check in game)"),
            listOf("Several trios in chests around Lotus Forest and the Bizarre Room (check in game)"),
            listOf("Trickmaster", "Keyhole"),
        ),
        WorldGuideEntry(
            5, "Deep Jungle",
            "Tarzan's world. Sealing the Keyhole teaches Trinity Charge.",
            listOf(
                "Clear the Treehouse, Camp, Hippos' Lagoon and Vines routes",
                "Activate the 4 Trinity marks (Blue 2, Green 1, White 1)",
                "Seal the Keyhole at the Cliff / Waterfall Cavern to learn Trinity Charge",
            ),
            listOf("Do the Climbing Trees and Tree House chests before leaving (revisit rules: check in game)"),
            listOf("Puppies 34-36: Camp, near the lab equipment (Blue Trinity)"),
            listOf("Sabor", "Powerwild/Clayton + Stealth Sneak", "Keyhole -> Trinity Charge"),
        ),
        WorldGuideEntry(
            6, "100 Acre Wood",
            "Pooh's storybook. Return the 5 Torn Pages to unlock its areas and minigames.",
            listOf(
                "Find the 5 Torn Pages (Agrabah, Monstro, Halloween Town, Neverland, Hollow Bastion)",
                "Clear every minigame for the rewards (Pooh's Swing, Hunny Pot, Tigger, Rabbit, Muddy Path)",
                "Finish Spot of Pooh's Hunny tree / Owl's Nest for the final page reward",
            ),
            listOf("Pages unlock one area at a time; come back after each new page"),
            emptyList(),
            listOf("No bosses; minigame rewards include synthesis materials and Fire/Blizzard upgrades (check in game)"),
        ),
        WorldGuideEntry(
            8, "Agrabah",
            "Desert city and Cave of Wonders; 6 Trinity marks. Kurt Zisa appears here post-game.",
            listOf(
                "Clear the Cave of Wonders and the Treasure Room chests",
                "Activate the 6 Trinity marks (Blue 2, Red 1, Green 1, Yellow 1, White 1)",
                "Defeat Jafar (Genie form) and seal the Keyhole",
            ),
            listOf("Return post-game for Kurt Zisa in the desert"),
            emptyList(),
            listOf("Pot Centipede", "Jafar / Genie Jafar -> Ansem's Report 1", "Kurt Zisa (FM, post-game) -> Ansem's Report 11, Zantetsuken"),
        ),
        WorldGuideEntry(
            9, "Atlantica",
            "Underwater world; 1 White Trinity. Mermaid Kick is learned here.",
            listOf(
                "Clear the Ursula's Lair and Sunken Ship chests",
                "Activate the White Trinity",
                "Defeat Ursula's second form and seal the Keyhole",
            ),
            listOf("Several clam/chest spots need Mermaid Kick on a revisit (check in game)"),
            emptyList(),
            listOf("Ursula", "Giant Ursula -> Ansem's Report 3"),
        ),
        WorldGuideEntry(
            10, "Halloween Town",
            "Jack Skellington's world; Oogie's Manor; 2 Trinity marks.",
            listOf(
                "Clear the Guillotine Square, Graveyard and Moonlight Hill chests",
                "Activate the 2 Trinity marks (Red 1, White 1)",
                "Defeat Oogie Boogie and his Manor",
            ),
            listOf("Oogie's Manor Red Trinity: in FM it sits on the arch below the manor and stays reachable"),
            listOf("Puppies 67-69: Moonlight Hill (FM)"),
            listOf("Oogie Boogie -> Ansem's Report 7", "Oogie's Manor"),
        ),
        WorldGuideEntry(
            11, "Olympus Coliseum",
            "Tournament world: cups, Gold/Platinum matches and post-game secret bosses.",
            listOf(
                "Activate the 5 Trinity marks (Blue 2, Green 1, Yellow 1, White 1)",
                "Clear each cup normally, solo and as a time trial",
                "Win the Hercules Cup to learn Trinity Push",
            ),
            listOf("Cups unlock as Keyholes are sealed elsewhere; return after each one"),
            listOf("Puppies 22-24: Coliseum Gates, under the right-hand statue (Blue Trinity)"),
            listOf("Cerberus", "Phil, Pegasus, Hercules and Hades Cups", "Ice Titan (Gold Match)", "Sephiroth (Platinum Match)"),
        ),
        WorldGuideEntry(
            12, "Monstro",
            "Inside the whale; 5 Trinity marks and Parasite Cage fights.",
            listOf(
                "Clear the Mouth, Throat, Stomach and Chambers 1-6 chests",
                "Activate the 5 Trinity marks (Blue 3, Green 1, White 1)",
            ),
            listOf("Green Trinity and the Mythril Shard on Geppetto's ship roof need High Jump: revisit"),
            emptyList(),
            listOf("Parasite Cage (twice)"),
        ),
        WorldGuideEntry(
            13, "Neverland",
            "Captain Hook's ship and Big Ben; 3 Trinity marks; Phantom post-game.",
            listOf(
                "Clear the Ship Hold, Cabin and Captain's Cabin chests",
                "Activate the 3 Trinity marks (Green 1, Yellow 1, White 1); the Ship Hold needs Trinity Push",
                "Defeat Captain Hook and seal the Keyhole at Big Ben",
            ),
            listOf("Ship Hold Yellow Trinity needs Trinity Push (Hercules Cup)", "Phantom at Big Ben post-game"),
            listOf("Puppies 43-45: back of the Pirate Ship (FM)", "Puppies 85-87: Ship Hold room (Trinity Push)"),
            listOf("Captain Hook -> Ansem's Report 9", "Phantom (post-game)"),
        ),
        WorldGuideEntry(
            15, "Hollow Bastion",
            "Maleficent's castle. Aerith in the Library hands over several Ansem's Reports.",
            listOf(
                "Clear the Rising Falls, Castle Gates, Library and Lift Stop chests",
                "Activate the 5 Trinity marks (Blue 2, Red 1, Green 1, White 1)",
                "Collect the Emblem Pieces (one is behind the Entrance Hall statue, Red Trinity)",
                "Talk to Aerith in the Library for Ansem's Reports 2, 4, 6 and 10",
                "Beating Riku in the Entrance Hall teaches Trinity Detect",
            ),
            listOf("Return after End of the World opens for the FM secret boss \"Unknown\""),
            emptyList(),
            listOf("Riku", "Maleficent / Dragon Maleficent -> Ansem's Report 5", "Riku-Ansem", "Unknown (FM) -> Ansem's Report 13"),
        ),
        WorldGuideEntry(
            16, "End of the World",
            "Final world. Many material chests (gems, Dark Matter, Orichalcum) and the final bosses.",
            listOf(
                "Open every chest on the way down (gems and Dark Matter in FM)",
                "Use the save point before Final Rest to go back for post-game content",
                "Defeat Chernabog and Ansem",
            ),
            listOf("Farm Invisible / Angel Star / Behemoth here for Gale, Mythril and Orichalcum"),
            emptyList(),
            listOf("Behemoth", "Chernabog", "Ansem (final)"),
        ),
    )

    private fun fallback(id: Int): WorldGuideEntry = WorldGuideEntry(
        id,
        when (id) {
            0 -> "Dive into the Heart"
            2 -> "Disney Castle"
            else -> "World $id"
        },
        when (id) {
            0 -> "Tutorial stations; no chests or collectibles to track."
            2 -> "Story-only cutscene world; nothing to collect."
            else -> "No guide data for this world."
        },
        emptyList(), emptyList(), emptyList(), emptyList(),
    )

    /** Guide entry for a world id from the save; 0, 2 and unknown ids get a neutral fallback. */
    fun worldGuide(worldId: Int): WorldGuideEntry = WORLDS.firstOrNull { it.worldId == worldId } ?: fallback(worldId)

    // ---- endgame --------------------------------------------------------------------------

    val ANSEM_REPORTS: List<String> = listOf(
        "Report 1: defeat Jafar (Agrabah)",
        "Report 2: talk to Aerith in the Library (Hollow Bastion)",
        "Report 3: defeat Ursula's second form (Atlantica)",
        "Report 4: talk to Aerith in the Library (Hollow Bastion)",
        "Report 5: defeat Maleficent (Hollow Bastion)",
        "Report 6: talk to Aerith in the Library (Hollow Bastion)",
        "Report 7: defeat Oogie Boogie (Halloween Town)",
        "Report 8: defeat Hades at the end of the Hades Cup (Olympus Coliseum)",
        "Report 9: defeat Captain Hook (Neverland)",
        "Report 10: talk to Aerith in the Library (Hollow Bastion)",
        "Report 11: defeat Kurt Zisa (Agrabah, FM)",
        "Report 12: defeat Sephiroth (Platinum Match, Olympus Coliseum, FM)",
        "Report 13: defeat Unknown (Hollow Bastion, FM)",
    )

    val COLISEUM_AND_SECRET_BOSSES: List<String> = listOf(
        "Phil Cup: early Coliseum cup (unlock: check in game)",
        "Pegasus Cup: mid-game cup (unlock: check in game)",
        "Hercules Cup: seal the Halloween Town and Neverland Keyholes. 9 rounds, time trial 3:00. " +
            "Rewards: Herc's Shield; solo Critical Plus (FM); time trial Gravity Break (FM). Teaches Trinity Push",
        "Hades Cup: clear Phil, Pegasus and Hercules Cups and seal the Hollow Bastion Keyhole. 49 rounds, " +
            "time trial 20:00. Rewards: Trinity Limit; solo Save the Queen; time trial Save the King. " +
            "Hades drops Ansem's Report 8 and a Gravity upgrade",
        "Ice Titan: Gold Match after the Hades Cup. Reward: Diamond Dust",
        "Sephiroth: Platinum Match. Drops Ansem's Report 12 (FM)",
        "Kurt Zisa: Agrabah desert, post-game. Rewards: Zantetsuken, Ansem's Report 11",
        "Phantom: Neverland, Big Ben clock tower, post-game (check in game)",
        "Unknown: Hollow Bastion, FM post-game. Drops Ansem's Report 13",
    )

    val TRINITIES: List<String> = listOf(
        "Total 46 Trinity marks",
        "Blue (Trinity Jump): 17",
        "Red (Trinity Charge, learned sealing Deep Jungle): 6",
        "Green (Trinity Ladder): 9",
        "Yellow (Trinity Push, learned winning the Hercules Cup): 4",
        "White (Trinity Detect, learned beating Riku in Hollow Bastion): 10",
        "By world: Traverse Town 10, Agrabah 6, Wonderland 5, Olympus Coliseum 5, Monstro 5, " +
            "Hollow Bastion 5, Deep Jungle 4, Neverland 3, Halloween Town 2, Atlantica 1",
    )

    val ULTIMATE_WEAPONS: List<String> = listOf(
        "Ultima Weapon: synthesis Tier VI - Thunder Gem x5, Mystery Goo x5, Serenity Power x3, " +
            "Stormy Stone x3, Dark Matter x3",
        "Save the Queen (Donald): win the Hades Cup solo",
        "Save the King (Goofy): win the Hades Cup time trial",
    )

    val ENDGAME_SECTIONS: List<GuideSection> = listOf(
        GuideSection("Ansem's Reports", ANSEM_REPORTS),
        GuideSection("Coliseum Cups & Secret Bosses", COLISEUM_AND_SECRET_BOSSES),
        GuideSection("Trinities", TRINITIES),
        GuideSection("Ultimate Weapons", ULTIMATE_WEAPONS),
    )
}
