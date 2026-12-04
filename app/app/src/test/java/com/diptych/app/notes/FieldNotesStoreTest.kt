package com.diptych.app.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FieldNotesStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun addToggleRemoveAndPersistRoundTrip() {
        val backing = File(tmp.root, "notes_ttw.json")
        val s1 = FieldNotesStore(backing)
        assertNull(s1.add("   "))
        val first = s1.add("Talk to Simms", tag = "QUEST")!!
        val second = s1.add("Check secret room")!!
        assertEquals(listOf(second, first), s1.notes.value)

        s1.toggle(first.id)
        assertTrue(s1.notes.value.first { it.id == first.id }.done)

        // Reload from disk and verify state & id monotonic increment.
        val s2 = FieldNotesStore(backing)
        assertEquals(2, s2.notes.value.size)
        assertTrue(s2.notes.value.first { it.id == first.id }.done)
        assertFalse(s2.notes.value.first { it.id == second.id }.done)

        s2.clearCompleted()
        assertEquals(listOf(second), s2.notes.value)
        s2.remove(second.id)
        assertTrue(s2.notes.value.isEmpty())
    }
}
