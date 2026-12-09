package com.diptych.app.kh1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Kh1GuideTest {
    private val canonical = setOf(
        "Fury Stone", "Power Stone", "Energy Stone", "Blazing Stone", "Frost Stone", "Lightning Stone",
        "Dazzling Stone", "Stormy Stone", "Serenity Power", "Dark Matter", "Mythril Stone", "Lucid Shard",
        "Lucid Gem", "Lucid Crystal", "Spirit Shard", "Spirit Gem", "Power Shard", "Power Gem", "Power Crystal",
        "Blaze Shard", "Blaze Gem", "Frost Shard", "Frost Gem", "Thunder Shard", "Thunder Gem", "Shiny Crystal",
        "Bright Shard", "Bright Gem", "Bright Crystal", "Mystery Goo", "Gale", "Mythril Shard", "Mythril",
        "Orichalcum",
    )

    @Test fun materialListMatchesPartyJsonNames() {
        assertEquals(34, canonical.size)
        assertEquals(canonical, Kh1Guide.SYNTH_MATERIALS.toSet())
        assertEquals(34, Kh1Guide.SYNTH_MATERIALS.size)
    }

    @Test fun allRecipeMaterialsAreCanonical() {
        assertEquals(33, Kh1Guide.RECIPES.size)
        assertEquals(Kh1Guide.RECIPES.size, Kh1Guide.RECIPES.map { it.name }.toSet().size)
        for (recipe in Kh1Guide.RECIPES) {
            assertTrue("${recipe.name} has no ingredients", recipe.ingredients.isNotEmpty())
            assertTrue("${recipe.name} tier ${recipe.tier}", recipe.tier in 1..6)
            for (ing in recipe.ingredients) {
                assertTrue("${recipe.name}: unknown material '${ing.material}'", ing.material in canonical)
                assertTrue("${recipe.name}: ${ing.material} count ${ing.count}", ing.count > 0)
            }
        }
        // Tier VI holds the three FM ultimate items.
        assertEquals(
            setOf("Fantasista", "Seven Elements", "Ultima Weapon"),
            Kh1Guide.RECIPES.filter { it.tier == 6 }.map { it.name }.toSet(),
        )
        // Tiers I-V hold exactly the 30 items that unlock Tier VI.
        assertEquals(30, Kh1Guide.RECIPES.count { it.tier in 1..5 })
    }

    @Test fun everyMaterialHasAFarmSpot() {
        assertEquals(canonical, Kh1Guide.SYNTH_FARM_SPOTS.keys)
        for ((m, spot) in Kh1Guide.SYNTH_FARM_SPOTS) assertTrue("$m has an empty farm spot", spot.isNotBlank())
    }

    @Test fun playableWorldsResolve() {
        val playable = listOf(1, 3, 4, 5, 6, 8, 9, 10, 11, 12, 13, 15, 16)
        for (id in playable) {
            val g = Kh1Guide.worldGuide(id)
            assertEquals(id, g.worldId)
            assertTrue("world $id has no steps", g.steps.isNotEmpty())
            assertTrue("world $id has no summary", g.summary.isNotBlank())
        }
        assertEquals(playable.toSet(), Kh1Guide.WORLDS.map { it.worldId }.toSet())
        assertEquals("Traverse Town", Kh1Guide.worldGuide(3).worldName)
        val tt = Kh1Guide.worldGuide(3).steps
        for (n in listOf(1, 2, 3, 4, 5, 6, 7, 10)) assertTrue("postcard $n", tt.any { it.startsWith("Postcard $n:") })
        assertTrue("postcards 8-9", tt.any { it.startsWith("Postcards 8-9:") })
        assertEquals("Dive into the Heart", Kh1Guide.worldGuide(0).worldName)
        assertEquals("Disney Castle", Kh1Guide.worldGuide(2).worldName)
        assertTrue(Kh1Guide.worldGuide(2).steps.isEmpty())
        assertEquals("World 99", Kh1Guide.worldGuide(99).worldName)
    }

    @Test fun worldNamesMatchWorldsJson() {
        val names = mapOf(
            1 to "Destiny Islands", 3 to "Traverse Town", 4 to "Wonderland", 5 to "Deep Jungle",
            6 to "100 Acre Wood", 8 to "Agrabah", 9 to "Atlantica", 10 to "Halloween Town",
            11 to "Olympus Coliseum", 12 to "Monstro", 13 to "Neverland", 15 to "Hollow Bastion",
            16 to "End of the World",
        )
        for ((id, name) in names) assertEquals(name, Kh1Guide.worldGuide(id).worldName)
    }

    @Test fun evaluateRecipeFullStock() {
        val ultima = Kh1Guide.RECIPES.first { it.name == "Ultima Weapon" }
        val stock = ultima.ingredients.map { SynthesisStock(it.material, it.count + 1) } +
            SynthesisStock("Gale", 4)
        val s = Kh1Guide.evaluateRecipe(ultima, stock)
        assertTrue(s.craftableNow)
        assertTrue(s.missing.isEmpty())
        assertEquals(ultima.ingredients.map { it.material }, s.ownedByMaterial.keys.toList())
        assertEquals(6, s.ownedByMaterial["Thunder Gem"])
        assertFalse(s.ownedByMaterial.containsKey("Gale"))
    }

    @Test fun evaluateRecipeExactStockIsEnough() {
        val cottage = Kh1Guide.RECIPES.first { it.name == "Cottage" }
        val s = Kh1Guide.evaluateRecipe(cottage, listOf(SynthesisStock("Lucid Shard", 1), SynthesisStock("Bright Shard", 1)))
        assertTrue(s.craftableNow)
    }

    @Test fun evaluateRecipePartialStock() {
        val megaPotion = Kh1Guide.RECIPES.first { it.name == "Mega-Potion" }
        val s = Kh1Guide.evaluateRecipe(
            megaPotion,
            listOf(SynthesisStock("Spirit Shard", 3), SynthesisStock("Mythril Shard", 1)),
        )
        assertFalse(s.craftableNow)
        assertEquals(listOf("Power Shard" to 1, "Mythril Shard" to 3), s.missing)
        assertEquals(mapOf("Spirit Shard" to 3, "Power Shard" to 0, "Mythril Shard" to 1), s.ownedByMaterial)
    }

    @Test fun evaluateRecipeEmptyStock() {
        val ribbon = Kh1Guide.RECIPES.first { it.name == "Ribbon" }
        val s = Kh1Guide.evaluateRecipe(ribbon, emptyList())
        assertFalse(s.craftableNow)
        assertEquals(ribbon.ingredients.map { it.material to it.count }, s.missing)
        assertTrue(s.ownedByMaterial.values.all { it == 0 })
    }

    @Test fun evaluateRecipeSumsDuplicateStockAndIgnoresNegatives() {
        val cottage = Kh1Guide.RECIPES.first { it.name == "Cottage" }
        val s = Kh1Guide.evaluateRecipe(
            cottage,
            listOf(SynthesisStock("Lucid Shard", -2), SynthesisStock("Bright Shard", 0), SynthesisStock("Bright Shard", 1)),
        )
        assertEquals(listOf("Lucid Shard" to 1), s.missing)
        assertEquals(1, s.ownedByMaterial["Bright Shard"])
    }

    @Test fun endgameSections() {
        val sections = Kh1Guide.ENDGAME_SECTIONS.associateBy { it.title }
        assertEquals(13, sections.getValue("Ansem's Reports").entries.size)
        Kh1Guide.ANSEM_REPORTS.forEachIndexed { i, e -> assertTrue(e, e.startsWith("Report ${i + 1}:")) }
        val bosses = sections.getValue("Coliseum Cups & Secret Bosses").entries.joinToString("\n")
        for (b in listOf("Phil", "Pegasus", "Hercules", "Hades", "Ice Titan", "Sephiroth", "Kurt Zisa", "Phantom", "Unknown"))
            assertTrue("missing $b", b in bosses)
        val trin = sections.getValue("Trinities").entries.joinToString("\n")
        for (t in listOf("46", "Blue (Trinity Jump): 17", "Red (Trinity Charge", "): 6", "Green (Trinity Ladder): 9",
                ": 4", ": 10"))
            assertTrue("trinity text '$t'", t in trin)
        val weapons = sections.getValue("Ultimate Weapons").entries.joinToString("\n")
        for (w in listOf("Ultima Weapon", "Save the Queen", "Save the King")) assertTrue(w in weapons)
    }
}
