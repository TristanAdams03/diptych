package com.diptych.app.notes

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicLong

@Immutable
@Serializable
data class FieldNote(
    val id: Long,
    val text: String,
    val done: Boolean = false,
    val tag: String? = null,
)

private val notesJson = Json { ignoreUnknownKeys = true }

/**
 * Persistent in-memory + JSON-file checklist store for second-screen game notes ("Make a note").
 * Safe on unit tests when [file] is null (in-memory only).
 */
class FieldNotesStore(private val file: File? = null) {
    private val nextId = AtomicLong(1L)
    private val _notes = MutableStateFlow<List<FieldNote>>(emptyList())
    val notes: StateFlow<List<FieldNote>> = _notes.asStateFlow()

    init {
        load()
    }

    fun add(rawText: String, tag: String? = null): FieldNote? {
        val clean = rawText.trim()
        if (clean.isEmpty()) return null
        val item = FieldNote(id = nextId.getAndIncrement(), text = clean, done = false, tag = tag?.trim()?.takeIf { it.isNotEmpty() })
        _notes.update { cur ->
            val updated = listOf(item) + cur
            save(updated)
            updated
        }
        return item
    }

    fun toggle(id: Long) {
        _notes.update { cur ->
            val updated = cur.map { if (it.id == id) it.copy(done = !it.done) else it }
            save(updated)
            updated
        }
    }

    fun remove(id: Long) {
        _notes.update { cur ->
            val updated = cur.filterNot { it.id == id }
            save(updated)
            updated
        }
    }

    fun clearCompleted() {
        _notes.update { cur ->
            val updated = cur.filterNot { it.done }
            save(updated)
            updated
        }
    }

    private fun load() {
        val f = file ?: return
        if (!f.isFile) return
        val loaded = runCatching {
            notesJson.decodeFromString<List<FieldNote>>(f.readText(Charsets.UTF_8))
        }.getOrNull() ?: return
        val maxId = loaded.maxOfOrNull { it.id } ?: 0L
        nextId.set(maxId + 1L)
        _notes.value = loaded
    }

    private fun save(list: List<FieldNote>) {
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(notesJson.encodeToString(list), Charsets.UTF_8)
        }
    }
}
