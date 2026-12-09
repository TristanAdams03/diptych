package com.diptych.app.kh2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Kh2GuideTest {
    private val materials = Kh2Data.SYNTH_DEFS.map { it.name }.toSet()

    private fun view(name: String, count: Int?) = Kh2SynthView(name.lowercase().replace(' ', '_'), name, "", count)

    @Test fun synthDefsHaveUniqueMaterials() {
        // 14 families x shard/stone/gem/crystal + Orichalcum, Orichalcum+, Lost/Manifest Illusion.
        assertEquals(60, Kh2Data.SYNTH_DEFS.size)
        assertEquals(Kh2Data.SYNTH_DEFS.size, materials.size)
    }

    @Test fun allRecipeMaterialsAreSynthDefs() {
        assertTrue(Kh2Guide.RECIPES.size >= 50)
        assertEquals(Kh2Guide.RECIPES.size, Kh2Guide.RECIPES.map { it.name }.toSet().size)
        for (recipe in Kh2Guide.RECIPES) {
            assertTrue("${recipe.name} has no ingredients", recipe.ingredients.isNotEmpty())
            assertEquals("${recipe.name} repeats a material", recipe.ingredients.size,
                recipe.ingredients.map { it.material }.toSet().size)
            for (ing in recipe.ingredients) {
                assertTrue("${recipe.name}: unknown material '${ing.material}'", ing.material in materials)
                assertTrue("${recipe.name}: ${ing.material} x${ing.count}", ing.count > 0)
            }
        }
        val names = Kh2Guide.RECIPES.map { it.name }.toSet()
        for (key in listOf(
            "Ultima Weapon", "Save the Queen+", "Save the King+", "Buster Band", "Ribbon", "Full Bloom+",
            "Shadow Archive+", "Shock Charm+", "Draw Ring", "Lucky Ring", "Elixir", "Megalixir",
            "AP Boost", "Power Boost", "Defense Boost", "Magic Boost",
        )) assertTrue("missing recipe $key", key in names)
    }

    @Test fun plusRecipesAddOneSerenityModifier() {
        val byName = Kh2Guide.RECIPES.associateBy { it.name }
        val queen = byName.getValue("Save the Queen")
        val queenPlus = byName.getValue("Save the Queen+")
        assertEquals(queen.ingredients + Kh2SynthIngredient("Serenity Crystal", 1), queenPlus.ingredients)
        assertEquals(
            byName.getValue("Petite Ribbon").ingredients + Kh2SynthIngredient("Serenity Gem", 1),
            byName.getValue("Ribbon").ingredients,
        )
        val ultima = byName.getValue("Ultima Weapon")
        assertEquals(7, ultima.ingredients.first { it.material == "Orichalcum+" }.count)
    }

    @Test fun everyMaterialHasAFarmSpot() {
        assertEquals(materials, Kh2Guide.SYNTH_FARM_SPOTS.keys)
        for ((m, spot) in Kh2Guide.SYNTH_FARM_SPOTS) assertTrue("$m has an empty farm spot", spot.isNotBlank())
    }

    @Test fun playableWorldsResolveWithSteps() {
        val playable = listOf(2, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 18)
        assertEquals(playable.toSet(), Kh2Guide.WORLDS.map { it.worldId }.toSet())
        for (id in playable) {
            val g = Kh2Guide.worldGuide(id)
            assertEquals(id, g.worldId)
            assertTrue("world $id summary", g.summary.isNotBlank())
            assertTrue("world $id visit 1", g.visit1Steps.isNotEmpty())
            assertTrue("world $id visit 2", g.visit2Steps.isNotEmpty())
            assertTrue("world $id bosses", g.bossesAndUnlocks.isNotEmpty())
        }
        assertEquals("Hollow Bastion", Kh2Guide.worldGuide(4).worldName)
        assertTrue(Kh2Guide.worldGuide(4).visit2Steps.any { "Cavern of Remembrance" in it })
        assertEquals("The World That Never Was", Kh2Guide.worldGuide(18).worldName)
    }

    @Test fun fallbacks() {
        assertEquals("End of Sea", Kh2Guide.worldGuide(1).worldName)
        assertEquals("Destiny Island", Kh2Guide.worldGuide(3).worldName)
        assertEquals("World Map", Kh2Guide.worldGuide(15).worldName)
        assertEquals("World 99", Kh2Guide.worldGuide(99).worldName)
        val none = Kh2Guide.worldGuide(null)
        assertEquals("Unknown world", none.worldName)
        assertEquals(-1, none.worldId)
        for (id in listOf(1, 3, 15, 99, null)) {
            val g = Kh2Guide.worldGuide(id)
            assertTrue(g.visit1Steps.isEmpty())
            assertTrue(g.summary.isNotBlank())
        }
    }

    @Test fun evaluateRecipeFullStock() {
        val elixir = Kh2Guide.RECIPES.first { it.name == "Elixir" }
        val stock = elixir.ingredients.map { view(it.material, it.count) } + view("Orichalcum", 9)
        val s = Kh2Guide.evaluateRecipe(elixir, stock)
        assertTrue(s.craftableNow)
        assertTrue(s.missing.isEmpty())
        assertEquals(mapOf("Mythril Stone" to 3, "Power Stone" to 1, "Dark Stone" to 1), s.ownedByMaterial)
    }

    @Test fun evaluateRecipePartialStock() {
        val megaPotion = Kh2Guide.RECIPES.first { it.name == "Mega-Potion" }
        val s = Kh2Guide.evaluateRecipe(
            megaPotion,
            listOf(view("Mythril Shard", 1), view("Power Shard", 4), view("Lucid Shard", 1)),
        )
        assertFalse(s.craftableNow)
        assertEquals(listOf("Mythril Shard" to 2, "Blazing Shard" to 1), s.missing)
        assertEquals(4, s.ownedByMaterial["Power Shard"])
        assertEquals(0, s.ownedByMaterial["Blazing Shard"])
    }

    @Test fun evaluateRecipeNullNegativeAndEmptyStock() {
        val elixir = Kh2Guide.RECIPES.first { it.name == "Elixir" }
        val nulls = Kh2Guide.evaluateRecipe(
            elixir,
            listOf(view("Mythril Stone", null), view("Power Stone", -3), view("Dark Stone", 1)),
        )
        assertFalse(nulls.craftableNow)
        assertEquals(listOf("Mythril Stone" to 3, "Power Stone" to 1), nulls.missing)
        assertEquals(mapOf("Mythril Stone" to 0, "Power Stone" to 0, "Dark Stone" to 1), nulls.ownedByMaterial)

        val empty = Kh2Guide.evaluateRecipe(elixir, emptyList())
        assertEquals(elixir.ingredients.map { it.material to it.count }, empty.missing)

        // Live stock shape: every SYNTH_DEFS row present, counts unknown (save not read yet).
        val unknown = Kh2Data.SYNTH_DEFS.map { Kh2SynthView(it.id, it.name, it.family, null) }
        assertFalse(Kh2Guide.evaluateRecipe(elixir, unknown).craftableNow)
    }

    @Test fun endgameSections() {
        val titles = Kh2Guide.ENDGAME_SECTIONS.map { it.title }
        assertEquals(
            listOf("Drive Form & Summon Leveling", "Proofs & Crown Upgrades", "Paradox Cups",
                "Secret Bosses & Data Org XIII", "Ultimate Weapons"),
            titles,
        )
        val all = Kh2Guide.ENDGAME_SECTIONS.flatMap { it.entries }.joinToString("\n")
        for (k in listOf("Valor", "Wisdom", "Limit", "Master", "Final", "Summon", "Bronze", "Silver", "Gold",
                "Pain & Panic", "Cerberus", "Titan", "Hades", "Data Organization XIII", "Ultima Weapon",
                "Save the Queen+", "Save the King+", "Winner's Proof", "Fenrir"))
            assertTrue("endgame missing $k", k in all)
        for (s in Kh2Guide.ENDGAME_SECTIONS) assertTrue(s.title, s.entries.isNotEmpty())
    }
}
