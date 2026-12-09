package com.diptych.app.kh2

/**
 * Static KH2 Final Mix (HD 2.5 ReMIX) 100% guide data: per-world checklists, the Moogle
 * synthesis recipes, material farming hints and the post-game checklist.
 *
 * Sources: khwiki.com (Moogle_Shop KH2/FM recipe tables, Synthesis_material KH2 drops and
 * treasures, Ultima_Weapon, Save_the_Queen, Save_the_King, Winner's_Proof, Fenrir), read
 * 2026-12-08. Text marked "(check in game)" was not confirmed by those pages.
 *
 * Material names are exactly the 60 [Kh2Data.SYNTH_DEFS] names, so they line up with the
 * [Kh2SynthView] stock read from the save.
 */

data class Kh2WorldGuideEntry(
    val worldId: Int,
    val worldName: String,
    val summary: String,
    val visit1Steps: List<String>,
    val visit2Steps: List<String>,
    val puzzleAndMissables: List<String>,
    val bossesAndUnlocks: List<String>,
)

data class Kh2SynthIngredient(val material: String, val count: Int)

data class Kh2SynthRecipe(
    val name: String,
    val category: String,
    val ingredients: List<Kh2SynthIngredient>,
    val note: String = "",
)

data class Kh2RecipeStatus(
    val craftableNow: Boolean,
    val missing: List<Pair<String, Int>>,
    val ownedByMaterial: Map<String, Int>,
)

data class Kh2GuideSection(val title: String, val entries: List<String>)

object Kh2Guide {

    // ---- synthesis ------------------------------------------------------------------------

    private fun r(name: String, category: String, vararg ing: Pair<String, Int>, note: String = "") =
        Kh2SynthRecipe(name, category, ing.map { Kh2SynthIngredient(it.first, it.second) }, note)

    /** KH2 "+" items are the base item's ingredients plus one Serenity modifier. */
    private fun plus(base: Kh2SynthRecipe, name: String, modifier: String, note: String = base.note) =
        Kh2SynthRecipe(name, base.category, base.ingredients + Kh2SynthIngredient(modifier, 1), note)

    private val saveTheQueen = r(
        "Save the Queen", "Weapon (Donald)", "Orichalcum" to 1, "Dense Crystal" to 3, "Dense Gem" to 5,
        "Dense Stone" to 7, "Dense Shard" to 9, note = "Queen Recipe (chest, Throne Room); Amateur Moogle LV1",
    )
    private val saveTheKing = r(
        "Save the King", "Weapon (Goofy)", "Orichalcum" to 1, "Twilight Crystal" to 3, "Twilight Gem" to 5,
        "Twilight Stone" to 7, "Twilight Shard" to 9,
        note = "King Recipe (chest, Ship Graveyard: Seadrift Row); Amateur Moogle LV1",
    )
    private val powerBand = r(
        "Power Band", "Accessory", "Mythril Stone" to 5, "Power Stone" to 1, "Dark Stone" to 1, "Lucid Stone" to 1,
        note = "Free development: obtain 20 types of materials",
    )
    private val acrisius = r(
        "Acrisius", "Armor", "Mythril Stone" to 5, "Blazing Stone" to 1, "Frost Stone" to 1, "Lightning Stone" to 1,
        note = "Free development: obtain 20 types of materials",
    )
    private const val FD5 = "Free development: obtain 5 types of materials"
    private const val FD20 = "Free development: obtain 20 types of materials"
    private val firaga = r("Firaga Bangle", "Armor", "Mythril Shard" to 5, "Blazing Stone" to 1, "Blazing Shard" to 1, note = FD5)
    private val blizzaga = r("Blizzaga Armlet", "Armor", "Mythril Shard" to 5, "Frost Stone" to 1, "Frost Shard" to 1, note = FD5)
    private val thundaga = r("Thundaga Trinket", "Armor", "Mythril Shard" to 5, "Lightning Stone" to 1, "Lightning Shard" to 1, note = FD5)
    private val midnight = r("Midnight Anklet", "Armor", "Mythril Shard" to 5, "Lucid Stone" to 1, "Lucid Shard" to 1, note = FD5)
    private val garnet = r("Garnet Ring", "Accessory", "Mythril Stone" to 3, "Power Stone" to 1, "Power Shard" to 1, "Dark Shard" to 1, note = FD5)
    private val mythrilRing = r("Mythril Ring", "Accessory", "Mythril Stone" to 3, "Power Stone" to 1, "Dark Stone" to 1, "Dark Shard" to 1, note = FD5)
    private val soldier = r("Soldier Earring", "Accessory", "Mythril Gem" to 3, "Dark Gem" to 1, "Frost Gem" to 1, "Lucid Gem" to 1, note = FD20)
    private val mage = r("Mage Earring", "Accessory", "Mythril Gem" to 3, "Power Gem" to 1, "Blazing Gem" to 1, "Lightning Gem" to 1, note = FD20)
    private val experts = r(
        "Expert's Ring", "Accessory", "Mythril Crystal" to 3, "Dark Crystal" to 1, "Dark Gem" to 1, "Dark Stone" to 1,
        "Dark Shard" to 1, note = FD20,
    )
    private val petiteRibbon = r(
        "Petite Ribbon", "Armor", "Mythril Crystal" to 3, "Orichalcum" to 1, "Dense Stone" to 1, "Dense Shard" to 1,
        note = "Style Recipe (chest, Starry Hill)",
    )
    private val defenseBoost = r(
        "Defense Boost", "Stat boost", "Mythril Crystal" to 1, "Blazing Crystal" to 3, "Lightning Crystal" to 3,
        "Lucid Crystal" to 3, note = "Guard Recipe (100 Acre Wood, Spooky Cave Exposition minigame)",
    )
    private val apBoost = r(
        "AP Boost", "Stat boost", "Mythril Gem" to 1, "Power Crystal" to 3, "Dark Crystal" to 3, "Frost Crystal" to 3,
        note = "Skill Recipe (chest, Ansem's Study)",
    )
    private val driveRecovery = r(
        "Drive Recovery", "Consumable", "Mythril Shard" to 3, "Dark Shard" to 3, "Frost Shard" to 1, "Lightning Shard" to 1,
        note = "Recovery Recipe (chest, Mountain Trail, The Land of Dragons)",
    )
    private val megaPotion = r(
        "Mega-Potion", "Consumable", "Mythril Shard" to 3, "Power Shard" to 1, "Blazing Shard" to 1, "Lucid Shard" to 1,
        note = "Mega Recipe (chest, Belle's Room)",
    )
    private val elixir = r(
        "Elixir", "Consumable", "Mythril Stone" to 3, "Power Stone" to 1, "Dark Stone" to 1,
        note = "Star Recipe (chest, Disney Castle Courtyard)",
    )
    private val moonAmulet = r(
        "Moon Amulet", "Accessory", "Orichalcum" to 3, "Mythril Crystal" to 1, "Twilight Stone" to 1, "Twilight Shard" to 1,
        note = "Moon Recipe (chest, Restoration Site)",
    )
    private val shockCharm = r(
        "Shock Charm", "Accessory", "Lost Illusion" to 1, "Remembrance Stone" to 1, "Remembrance Gem" to 3,
        "Tranquility Stone" to 1, "Tranquility Gem" to 3, note = "FM: Cloaked Thunder (Larxene's Absent Silhouette)",
    )
    private val drawRing = r(
        "Draw Ring", "Accessory", "Manifest Illusion" to 1, "Remembrance Shard" to 3, "Bright Gem" to 3,
        "Bright Stone" to 5, "Bright Shard" to 9, note = "FM: Rare Document (Jiminy's Journal \"Duality\" puzzle)",
    )
    private val shadowArchive = r(
        "Shadow Archive", "Armor", "Lost Illusion" to 1, "Manifest Illusion" to 1, "Remembrance Crystal" to 1,
        "Serenity Gem" to 3, "Remembrance Shard" to 7, note = "FM: Book of Shadows (Zexion's Absent Silhouette)",
    )
    private val fullBloom = r(
        "Full Bloom", "Accessory", "Lost Illusion" to 1, "Manifest Illusion" to 1, "Tranquility Crystal" to 1,
        "Serenity Gem" to 3, note = "FM: Eternal Blossom (Marluxia's Absent Silhouette)",
    )
    private val frozenPride = r(
        "Frozen Pride", "Weapon (Donald)", "Lost Illusion" to 1, "Tranquility Crystal" to 1, "Tranquility Gem" to 3,
        "Tranquility Stone" to 5, "Tranquility Shard" to 7, note = "FM: Road to Discovery (Vexen's Absent Silhouette)",
    )
    private val centurion = r(
        "Centurion", "Weapon (Goofy)", "Lost Illusion" to 1, "Remembrance Crystal" to 1, "Remembrance Gem" to 3,
        "Remembrance Stone" to 5, "Remembrance Shard" to 7,
        note = "FM: Strength Beyond Strength (Lexaeus's Absent Silhouette)",
    )

    /** KH2FM Moogle synthesis recipes (khwiki Moogle_Shop tables, FM counts). */
    val RECIPES: List<Kh2SynthRecipe> = listOf(
        r(
            "Ultima Weapon", "Keyblade", "Orichalcum+" to 7, "Orichalcum" to 13, "Mythril Crystal" to 1,
            "Dense Crystal" to 1, "Twilight Crystal" to 1, "Serenity Crystal" to 3,
            note = "Ultimate Recipe (chest, Mansion: Basement Corridor); Novice Moogle LV2. " +
                "Uses all 7 Orichalcum+ in the game",
        ),
        saveTheQueen,
        plus(saveTheQueen, "Save the Queen+", "Serenity Crystal", "Queen Recipe; Junior Moogle LV3"),
        saveTheKing,
        plus(saveTheKing, "Save the King+", "Serenity Crystal", "King Recipe; Junior Moogle LV3"),
        plus(powerBand, "Buster Band", "Serenity Stone"),
        powerBand,
        acrisius,
        plus(acrisius, "Acrisius+", "Serenity Stone"),
        firaga, plus(firaga, "Firagun Bangle", "Serenity Shard"),
        blizzaga, plus(blizzaga, "Blizzagun Armlet", "Serenity Shard"),
        thundaga, plus(thundaga, "Thundagun Trinket", "Serenity Shard"),
        midnight, plus(midnight, "Chaos Anklet", "Serenity Shard"),
        garnet, plus(garnet, "Diamond Ring", "Serenity Shard"),
        mythrilRing, plus(mythrilRing, "Orichalcum Ring", "Serenity Shard"),
        soldier, plus(soldier, "Fencer Earring", "Serenity Stone"),
        mage, plus(mage, "Slayer Earring", "Serenity Stone"),
        experts, plus(experts, "Master's Ring", "Serenity Gem"),
        petiteRibbon, plus(petiteRibbon, "Ribbon", "Serenity Gem"),
        defenseBoost, plus(defenseBoost, "Power Boost", "Serenity Crystal"),
        apBoost, plus(apBoost, "Magic Boost", "Serenity Crystal"),
        driveRecovery, plus(driveRecovery, "High Drive Recovery", "Serenity Shard"),
        megaPotion, plus(megaPotion, "Mega-Ether", "Serenity Stone"),
        elixir, plus(elixir, "Megalixir", "Serenity Gem"),
        moonAmulet, plus(moonAmulet, "Star Charm", "Serenity Gem"),
        shockCharm, plus(shockCharm, "Shock Charm+", "Serenity Crystal"),
        drawRing, plus(drawRing, "Lucky Ring", "Serenity Crystal"),
        shadowArchive, plus(shadowArchive, "Shadow Archive+", "Serenity Crystal"),
        fullBloom, plus(fullBloom, "Full Bloom+", "Serenity Crystal"),
        frozenPride, plus(frozenPride, "Frozen Pride+", "Serenity Crystal"),
        centurion, plus(centurion, "Centurion+", "Serenity Crystal"),
    )

    /** Moogle levels and what each unlocks. */
    val MOOGLE_LEVELS: List<String> = listOf(
        "LV1 Amateur: Recipe and Free Development items",
        "LV2 Novice: Bright and Energy materials (Ultima Weapon)",
        "LV3 Junior: Serenity materials (all \"+\" items)",
        "LV4 Skilled: two special materials at once",
        "LV5 Senior: Rank C items at half cost",
        "LV6 Artisan: Rank B items at half cost",
        "LV7 Master: Rank A items at half cost",
        "LV8 Superior: strongest Free Development items",
        "LV9 Primo: Rank S items at half cost",
        "Depositing 30 shards / 25 stones / 20 gems of one type adds it to every Moogle shop's stock",
    )

    /**
     * Where to get each material. Drop enemies and treasure worlds are from khwiki's
     * Synthesis_material table (no drop rates are published); room hints are general guidance.
     */
    val SYNTH_FARM_SPOTS: Map<String, String> = linkedMapOf(
        "Blazing Shard" to "Minute Bomb / Hammer Frame; chests in Beast's Castle, Disney Castle (FM)",
        "Blazing Stone" to "Cannon Gun / Tornado Step; chest in Disney Castle (FM)",
        "Blazing Gem" to "Fiery Globe / Fat Bandit (Agrabah)",
        "Blazing Crystal" to "Crimson Jazz / Crescendo",
        "Frost Shard" to "Hook Bat / Lance Soldier; chests in The Land of Dragons, Timeless River (FM)",
        "Frost Stone" to "Aeroplane / Hot Rod; chest in Timeless River (FM)",
        "Frost Gem" to "Fortuneteller / Icy Cube; chest in Pride Land (FM)",
        "Frost Crystal" to "Living Bone; chests in Hollow Bastion, Space Paranoids (FM)",
        "Lightning Shard" to "Rapid Thruster / Bolt Tower; chests in The Land of Dragons, Halloween Town (FM)",
        "Lightning Stone" to "Emerald Blues / Driller Mole; chest in Halloween Town (FM)",
        "Lightning Gem" to "Armored Knight / Surveillance Robot",
        "Lightning Crystal" to "Strafer / Devastator",
        "Lucid Shard" to "Trick Ghost / Rabid Dog; chests in Beast's Castle, Olympus Coliseum (FM)",
        "Lucid Stone" to "Wight Knight / Graveyard / Toy Soldier; chest in Olympus Coliseum (FM)",
        "Lucid Gem" to "Bookmaster / Magnum Loader; chest in Pride Land (FM)",
        "Lucid Crystal" to "Neoshadow (Hollow Bastion / The World That Never Was)",
        "Power Shard" to "Large Body / Creeper Plant; chests in Beast's Castle, Agrabah (FM)",
        "Power Stone" to "Silver Rock / Luna Bandit; chests in Port Royal, Agrabah (FM)",
        "Power Gem" to "Shaman / Aerial Knocker; chests in Hollow Bastion, Space Paranoids (FM)",
        "Power Crystal" to "Morning Star",
        "Dark Shard" to "Shadow / Soldier; chests in Hollow Bastion, The Land of Dragons, Port Royal, Agrabah (FM)",
        "Dark Stone" to "Assault Rider / Nightwalker; chest in Port Royal (FM)",
        "Dark Gem" to "Gargoyle Knight / Gargoyle Warrior; chest in Pride Land (FM)",
        "Dark Crystal" to "Air Pirate (Port Royal); chests in Hollow Bastion, Space Paranoids (FM)",
        "Dense Shard" to "Creeper / Dragoon (Nobodies)",
        "Dense Stone" to "Sniper (Nobody)",
        "Dense Gem" to "Samurai (Nobody)",
        "Dense Crystal" to "Berserker (Nobody)",
        "Twilight Shard" to "Dusk / Gambler (Nobodies)",
        "Twilight Stone" to "Dancer (Nobody)",
        "Twilight Gem" to "Assassin (Nobody)",
        "Twilight Crystal" to "Sorcerer (Nobody)",
        "Mythril Shard" to "Chests only (Twilight Town, Hollow Bastion, Land of Dragons, Beast's Castle, Olympus, " +
            "Disney Castle, Timeless River, Port Royal, Agrabah, Halloween Town, Pride Land)",
        "Mythril Stone" to "Chests only (Twilight Town, Hollow Bastion, Olympus, Disney Castle, Timeless River, " +
            "Agrabah, Halloween Town, Pride Land, Space Paranoids, 100 Acre Wood, TWTNW)",
        "Mythril Gem" to "Chests only (Twilight Town, Hollow Bastion, Port Royal, Agrabah, Halloween Town, " +
            "Pride Land, Space Paranoids, 100 Acre Wood, TWTNW)",
        "Mythril Crystal" to "Chests only (Twilight Town, Hollow Bastion, Land of Dragons, Port Royal, " +
            "Space Paranoids, 100 Acre Wood, TWTNW)",
        "Bright Shard" to "Soldier / Rabid Dog / Hook Bat / Minute Bomb / Creeper Plant / Bulky Vendor",
        "Bright Stone" to "Silver Rock / Luna Bandit / Wight Knight / Cannon Gun / Bulky Vendor; chests in Beast's Castle, Pride Land (FM)",
        "Bright Gem" to "Magnum Loader / Aerial Knocker / Surveillance Robot / Bulky Vendor",
        "Bright Crystal" to "Air Pirate / Strafer / Crescendo / Neoshadow / Bulky Vendor",
        "Energy Shard" to "Gargoyle Knight / Gargoyle Warrior / Nightwalker / Bolt Tower; chest in Halloween Town (FM)",
        "Energy Stone" to "Trick Ghost / Hammer Frame / Lance Soldier; chest in Pride Land (FM)",
        "Energy Gem" to "Emerald Blues / Fortuneteller",
        "Energy Crystal" to "Bookmaster / Shaman; chest in Hollow Bastion (FM)",
        "Serenity Shard" to "Large Body / Fat Bandit / Toy Soldier / Hot Rod / Assault Rider / Creeper; FM Bulky Vendor; chest in Agrabah",
        "Serenity Stone" to "Crimson Jazz / Morning Star / Devastator / Living Bone / Dusk; FM Cavern Nobodies; chest in Pride Land",
        "Serenity Gem" to "Dragoon / Sniper / Dancer / Gambler; FM Cavern of Remembrance Nobodies; FM chests",
        "Serenity Crystal" to "Assassin / Samurai / Berserker / Sorcerer; FM Bulky Vendor; FM chests (Twilight Town, Hollow Bastion, Pride Land)",
        "Remembrance Shard" to "FM: Beffudler / Iron Hammer / Camo Cannon (Cavern of Remembrance)",
        "Remembrance Stone" to "FM: Aerial Viking / Magic Phantom / Lance Warrior / Necromancer / Aerial Champ (Cavern of Remembrance)",
        "Remembrance Gem" to "FM: Spring Metal / Runemaster / Mad Ride (Cavern of Remembrance); chest in Hollow Bastion",
        "Remembrance Crystal" to "FM: Reckless (Cavern of Remembrance); chest in Hollow Bastion",
        "Tranquility Shard" to "FM: Mushroom XIII (all 13 mushrooms drop Tranquility materials)",
        "Tranquility Stone" to "FM: Mushroom XIII",
        "Tranquility Gem" to "FM: Mushroom XIII",
        "Tranquility Crystal" to "FM: Mushroom XIII",
        "Orichalcum" to "Bulky Vendor; chests in Twilight Town, Land of Dragons, Port Royal, 100 Acre Wood, TWTNW",
        "Orichalcum+" to "Chests/rewards only (Twilight Town, Space Paranoids, TWTNW); 7 exist in total",
        "Lost Illusion" to "FM: each Absent Silhouette (Zexion, Larxene, Lexaeus, Vexen, Marluxia) and its Data rematch; chest in Hollow Bastion",
        "Manifest Illusion" to "FM: Lingering Will; chest in Hollow Bastion",
    )

    /**
     * Compares a recipe with the save's stock. Names are matched exactly; a null or negative
     * count and a material missing from [stock] count as 0. [Kh2RecipeStatus.missing] lists
     * (material, shortfall) in ingredient order.
     */
    fun evaluateRecipe(recipe: Kh2SynthRecipe, stock: List<Kh2SynthView>): Kh2RecipeStatus {
        val have = HashMap<String, Int>()
        for (s in stock) have[s.name] = (have[s.name] ?: 0) + (s.count ?: 0).coerceAtLeast(0)
        val owned = linkedMapOf<String, Int>()
        val missing = ArrayList<Pair<String, Int>>()
        for (ing in recipe.ingredients) {
            val n = have[ing.material] ?: 0
            owned[ing.material] = n
            if (n < ing.count) missing += ing.material to (ing.count - n)
        }
        return Kh2RecipeStatus(missing.isEmpty(), missing, owned)
    }

    // ---- worlds ---------------------------------------------------------------------------

    val WORLDS: List<Kh2WorldGuideEntry> = listOf(
        Kh2WorldGuideEntry(
            2, "Twilight Town",
            "Prologue as Roxas, then Sora's hub world with the Mansion, the Old Mansion and the Usual Spot.",
            listOf(
                "Roxas prologue: finish the summer-vacation days (Struggle, wonders, Mansion)",
                "Sora: get the gummi ship at the Mysterious Tower and return through the Station",
            ),
            listOf(
                "Revisit the Mansion: Basement Corridor chest has the Ultimate Recipe (Ultima Weapon)",
                "Open the remaining Sunset Terrace / Tram Common chests",
                "Struggle tournament rematches and the Twilight Town minigames for Jiminy's Journal",
            ),
            listOf("Prologue chests and minigames are only available during the Roxas days"),
            listOf("Axel (Roxas)", "Twilight Thorn", "Mysterious Tower", "Nobody fights in the Mansion"),
        ),
        Kh2WorldGuideEntry(
            4, "Hollow Bastion",
            "Radiant Garden restoration. Home of the 1000 Heartless battle and, in FM, the Cavern of Remembrance.",
            listOf(
                "Meet the Restoration Committee; Merlin's House unlocks Drive forms practice",
                "Clear the Bailey, Borough and Ansem's Study (Skill Recipe chest)",
            ),
            listOf(
                "Ravine Trail, Great Maw and the 1000 Heartless battle",
                "Restoration Site chest: Moon Recipe",
                "FM: Cavern of Remembrance (Depths, Mining Area, Engine Chamber, Mineshaft) needs High Jump, " +
                    "Quick Run, Aerial Dodge and Glide at high levels; ends at the Garden of Assemblage",
                "Garden of Assemblage: Data Organization XIII and the Absent Silhouette rematches",
            ),
            listOf("Cavern of Remembrance growth gates: level Drive forms first", "Collect every Cavern chest for Remembrance materials"),
            listOf(
                "Demyx", "1000 Heartless", "Sephiroth (optional, Radiant Garden) -> Fenrir via Cloud",
                "FM Data Organization XIII (Garden of Assemblage)",
            ),
        ),
        Kh2WorldGuideEntry(
            5, "Beast's Castle",
            "Help the Beast face his doubts; Belle's Room holds the Mega Recipe.",
            listOf("Free Belle and the servants, open the Undercroft and West Wing", "Belle's Room chest: Mega Recipe"),
            listOf("Return for Xaldin at the Bridge after the Beast's doubts resurface"),
            listOf("Collect the West Wing / Undercroft chests before Xaldin"),
            listOf("Thresholder", "Dark Thorn", "Shadow Stalker", "Xaldin"),
        ),
        Kh2WorldGuideEntry(
            6, "Olympus Coliseum",
            "Underworld and Coliseum with the Underdrome cups, including the Paradox cups.",
            listOf("Underworld: Cerberus, the Lock and Pete", "Hydra in the Coliseum"),
            listOf("Underworld caverns and Hades", "Underdrome cups and the Paradox cups"),
            listOf("Cups open as the story advances"),
            listOf("Cerberus", "Hydra", "Hades", "Pain & Panic / Cerberus / Titan / Goddess of Fate / Paradox Cups"),
        ),
        Kh2WorldGuideEntry(
            7, "Agrabah",
            "Desert city: carpet escape, Sandswept Ruins and the Peddler's treasures.",
            listOf("Find the Peddler's lamp and the Cave of Wonders treasure", "Volcanic Lord and Blizzard Lord"),
            listOf("Free Jafar from the lamp storyline: Sandswept Ruins and Genie Jafar"),
            listOf("Cave of Wonders Treasure Room chests"),
            listOf("Volcanic Lord / Blizzard Lord", "Genie Jafar"),
        ),
        Kh2WorldGuideEntry(
            8, "The Land of Dragons",
            "Mulan's world; the Mountain Trail chest has the Recovery Recipe.",
            listOf("Missions in the Encampment", "Mountain Trail chest: Recovery Recipe", "Shan-Yu at the Summit"),
            listOf("Riku/Imposter Storm Rider at the Imperial Square"),
            listOf("Mission ratings count for Jiminy's Journal"),
            listOf("Shan-Yu", "Storm Rider"),
        ),
        Kh2WorldGuideEntry(
            9, "100 Acre Wood",
            "Pooh's storybook; recover the torn pages to unlock each area and its minigame.",
            listOf("Find the Torn Pages in other worlds and return them to Merlin's book"),
            listOf("Clear every minigame for its reward; the Spooky Cave Exposition minigame gives the Guard Recipe"),
            listOf("Each page unlocks one area; revisit after every page"),
            listOf("No bosses; minigame rewards (Starry Hill chest: Style Recipe)"),
        ),
        Kh2WorldGuideEntry(
            10, "Pride Land",
            "Simba's world: Sora as a lion cub, Pride Rock and the Wildebeest Valley.",
            listOf("Find Simba and reach Pride Rock", "Scar"),
            listOf("Groundshaker at Pride Rock"),
            listOf("Several FM material chests (Frost/Lucid/Dark Gem) are in the Pride Land caves"),
            listOf("Scar", "Groundshaker"),
        ),
        Kh2WorldGuideEntry(
            11, "Atlantica",
            "Musical rhythm world.",
            listOf("Complete the musical numbers (Swim This Way, Part of Your World)"),
            listOf("Under the Sea, Ursula's Revenge and A New Day is Dawning"),
            listOf("Each song's score counts for Jiminy's Journal"),
            listOf("Ursula (musical)"),
        ),
        Kh2WorldGuideEntry(
            12, "Disney Castle",
            "The castle under siege; gateway to Timeless River and, in FM, Lingering Will.",
            listOf("Clear the Hall of the Cornerstone defence", "Courtyard chest: Star Recipe"),
            listOf("Return after Timeless River for the remaining chests"),
            listOf("FM: Lingering Will appears at Cornerstone Hill post-game"),
            listOf("Minnie escort", "FM: Lingering Will (Proof of Connection, Manifest Illusion)"),
        ),
        Kh2WorldGuideEntry(
            13, "Timeless River",
            "Black-and-white Steamboat Willie era; windows lead to the other scenes.",
            listOf("Clear each window scene", "Pete on the Steamboat"),
            listOf("Return for any windows and chests skipped"),
            listOf("FM chests: Frost Stone / Frost Shard"),
            listOf("Pete"),
        ),
        Kh2WorldGuideEntry(
            14, "Halloween Town",
            "Christmas Town and Halloween Town: the present-stealing plot.",
            listOf("Prison Keeper", "Oogie Boogie"),
            listOf("Christmas Town: the Experiment"),
            listOf("FM chests: Lightning Stone / Energy Shard"),
            listOf("Prison Keeper", "Oogie Boogie", "The Experiment"),
        ),
        Kh2WorldGuideEntry(
            16, "Port Royal",
            "Pirates world: Isla de Muerta and the Black Pearl; the Seadrift Row chest has the King Recipe.",
            listOf("Isla de Muerta medallion chase", "Ship Graveyard: Seadrift Row chest: King Recipe", "Barbossa"),
            listOf("Grim Reaper (twice)"),
            listOf("Moonlight mechanics: fight pirates only in moonlight"),
            listOf("Barbossa", "Grim Reaper"),
        ),
        Kh2WorldGuideEntry(
            17, "Space Paranoids",
            "Tron's digital world: light cycles and the MCP.",
            listOf("Hostile Program", "Light cycle race"),
            listOf("Sark and the MCP"),
            listOf("Orichalcum+ and crystal chests (check in game)"),
            listOf("Hostile Program", "Sark / MCP"),
        ),
        Kh2WorldGuideEntry(
            18, "The World That Never Was",
            "Final world. Many Mythril and Orichalcum+ chests and the last Organization fights.",
            listOf(
                "Roxas at Memory's Skyscraper",
                "Clear every chest on the way up the castle",
                "Xigbar, Luxord, Saix, Xemnas",
            ),
            listOf("Return via the Garden of Assemblage / save points for post-game"),
            listOf("Orichalcum+ chests: get them before the final fights"),
            listOf("Roxas", "Xigbar", "Luxord", "Saix", "Xemnas", "Final Xemnas"),
        ),
    )

    private fun fallback(id: Int?): Kh2WorldGuideEntry {
        val name = when (id) {
            1 -> "End of Sea"
            3 -> "Destiny Island"
            15 -> "World Map"
            null -> "Unknown world"
            else -> "World $id"
        }
        val summary = when (id) {
            1, 3 -> "Story-only area; nothing to collect."
            15 -> "Gummi ship world map: open new routes and missions from here."
            else -> "No guide data for this world."
        }
        return Kh2WorldGuideEntry(id ?: -1, name, summary, emptyList(), emptyList(), emptyList(), emptyList())
    }

    /** Guide entry for a world id from the save; 1, 3, 15, null and unknown ids get a fallback. */
    fun worldGuide(id: Int?): Kh2WorldGuideEntry = WORLDS.firstOrNull { it.worldId == id } ?: fallback(id)

    // ---- endgame --------------------------------------------------------------------------

    val ENDGAME_SECTIONS: List<Kh2GuideSection> = listOf(
        Kh2GuideSection(
            "Drive Form & Summon Leveling",
            listOf(
                "Valor: levels per hit; growth High Jump",
                "Wisdom: levels per Heartless defeated; growth Quick Run",
                "Limit (FM): levels by using limits; growth Dodge Roll",
                "Master: levels by collecting drive orbs; growth Aerial Dodge",
                "Final: levels per Nobody defeated; growth Glide",
                "Summons: level by time spent summoned",
                "Best spots (check in game): dense Heartless rooms for Wisdom/Valor, Nobody-heavy " +
                    "Twilight Town / TWTNW rooms for Final, drive-orb-rich fights for Master",
            ),
        ),
        Kh2GuideSection(
            "Proofs & Crown Upgrades",
            listOf(
                "Proof of Connection: defeat Lingering Will (FM)",
                "Proof of Nonexistence: defeat every Data Organization XIII member (FM)",
                "Proof of Peace: satisfy all Mushroom XIII (FM)",
                "Crown: Bronze -> Silver -> Gold by completing more of Jiminy's Journal (check in game for exact thresholds)",
            ),
        ),
        Kh2GuideSection(
            "Paradox Cups",
            listOf(
                "Pain & Panic Paradox Cup",
                "Cerberus Paradox Cup",
                "Titan Paradox Cup",
                "Hades Paradox Cup (the longest cup; ends with Hades)",
                "Unlocks and rewards: check the Underdrome board",
            ),
        ),
        Kh2GuideSection(
            "Secret Bosses & Data Org XIII",
            listOf(
                "Sephiroth: Hollow Bastion / Radiant Garden (optional). Speak with Cloud afterwards for Fenrir",
                "Lingering Will (FM): Disney Castle, Cornerstone Hill. Drops Proof of Connection and Manifest Illusion",
                "Mushroom XIII (FM): 13 challenges across the worlds; No. 13 gives Winner's Proof; drops Tranquility materials",
                "Absent Silhouettes (FM): Vexen, Lexaeus, Zexion, Larxene, Marluxia (one per world; check in game); " +
                    "each drops Lost Illusion and an FM recipe",
                "Data Organization XIII (FM): Garden of Assemblage; Data Xemnas, Xigbar, Xaldin, Saix, Axel, Demyx, " +
                    "Luxord, Roxas, plus Data versions of the Absent Silhouettes",
            ),
        ),
        Kh2GuideSection(
            "Ultimate Weapons",
            listOf(
                "Ultima Weapon: synthesis (Ultimate Recipe, Mansion: Basement Corridor). Orichalcum+ x7, Orichalcum x13, " +
                    "Mythril Crystal x1, Dense Crystal x1, Twilight Crystal x1, Serenity Crystal x3",
                "Save the Queen+: synthesis (Queen Recipe, Throne Room), Junior Moogle LV3",
                "Save the King+: synthesis (King Recipe, Ship Graveyard: Seadrift Row), Junior Moogle LV3",
                "Winner's Proof (FM keychain): satisfy Mushroom XIII No. 13",
                "Fenrir (keychain): speak with Cloud after defeating Sephiroth",
            ),
        ),
    )
}
