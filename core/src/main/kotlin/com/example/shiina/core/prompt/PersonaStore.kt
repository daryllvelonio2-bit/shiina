package com.example.shiina.core.prompt

import com.example.shiina.core.prompt.PersonaPrompt
import com.example.shiina.core.prompt.PersonaStyle
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * A persona: a name, a brief, a set of options and a prompt body. Options and body are spliced into the system prompt by [com.example.shiina.core.prompt.PersonaPrompt],
 * with the fixed head and tail hardcoded in code. A persona carries no tools, permissions, memory or model, and takes no part in choosing them.
 */
@Serializable
data class Persona(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val prompt: String,
    /** Options chosen in the UI; all defaults when an old file lacks this item. */
    val style: PersonaStyle = PersonaStyle.DEFAULT,
    /** Name: the assistant's self-name; empty means the default Shiina. Cleaned by [PersonaPrompt.nickname] before entering the prompt. */
    val nickname: String = "",
    /** +1 on every save; v1 keeps only the latest body, old revisions are not kept. */
    val revision: Int = 1,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** v1 ships no built-in examples; the field is reserved for publishing with a package later. */
    val builtin: Boolean = false,
)

/** This persona's self-name: the cleaned name, Shiina when none was given. */
val Persona.assistant: String get() = PersonaPrompt.nickname(nickname)

/** This persona in fact changes nothing: all options default, no instructions, and the default name. */
val Persona.changesNothing: Boolean
    get() = style.isDefault && prompt.isBlank() && assistant == PersonaPrompt.DEFAULT_NICKNAME

@Serializable
private data class PersonaFile(
    val version: Int = 1,
    val personas: List<Persona> = emptyList(),
    /** The id of the persona chosen in settings and currently in use; null when none (old files lack this item, meaning none in use). */
    val active: String? = null,
)

/**
 * Persona settings: `files/settings/personas.json`. Written atomically with a version number; when unreadable the original file is kept aside as `.bad-<time>` and treated as an empty list.
 * Besides the persona list it also records the settings-selected "persona in use" ([activeId]); it lands in the same write as the list,
 * so "in use" can never point at a persona no longer present.
 * Contains no secrets and is not encrypted; one per process, provided by [com.example.shiina.core.prompt.PersonaStore].
 */
class PersonaStore(private val dir: File) {
    private val file = File(dir, "personas.json")
    // coerceInputValues: unknown values in options (later versions, hand-edited files) are read as defaults rather than condemning the whole file
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val _personas: MutableStateFlow<List<Persona>>
    private val _activeId: MutableStateFlow<String?>

    init {
        val loaded = load()
        _personas = MutableStateFlow(loaded.personas)
        _activeId = MutableStateFlow(loaded.active)
    }

    val personas: StateFlow<List<Persona>> = _personas.asStateFlow()

    /** The id of the persona in use selected in settings; null when none selected, or the selected one was deleted. */
    val activeId: StateFlow<String?> = _activeId.asStateFlow()

    /** The persona in use; null when none (Shiina speaks in the usual way). */
    fun active(): Persona? = get(_activeId.value)

    /** Selects a persona ([id] must be in the list), or passes null to return to none in use. Returns true when written. */
    @Synchronized fun setActive(id: String?): Boolean {
        if (id != null && get(id) == null) return false
        if (id == _activeId.value) return true
        return runCatching { save(_personas.value, id); true }.getOrDefault(false)
    }

    fun get(id: String?): Persona? = id?.takeIf(ID::matches)?.let { key -> _personas.value.firstOrNull { it.id == key } }

    @Synchronized fun add(
        name: String, description: String, prompt: String, style: PersonaStyle = PersonaStyle.DEFAULT,
    ): Result<Persona> = runCatching {
        val now = System.currentTimeMillis()
        val persona = Persona(
            name = name.trim(), description = description.trim(), prompt = prompt.trim(), style = style,
            createdAt = now, updatedAt = now,
        )
        validate(persona)
        checkRoom()
        save(_personas.value + persona)
        persona
    }

    /**
     * Changes the persona in use and writes it immediately. When none is in use yet, creates one named [defaultName] and makes it active (same write),
     * so the user need not "create a persona" first and then tune it; but when after the change it still changes nothing (all options default, empty instructions, default name) nothing is created, avoiding an empty leftover.
     */
    @Synchronized fun editActive(defaultName: String, change: (Persona) -> Persona): Result<Persona> = runCatching {
        val current = active()
        if (current != null) return@runCatching update(change(current)).getOrThrow()
        val now = System.currentTimeMillis()
        val created = change(Persona(name = defaultName.trim().take(PersonaPrompt.MAX_NAME), prompt = "", createdAt = now, updatedAt = now))
        if (created.changesNothing) return@runCatching created
        validate(created)
        checkRoom()
        save(_personas.value + created, created.id)
        created
    }

    /** Creates an all-default persona and makes it active: creating one is to tune it right away, and an all-default persona would not change Shiina's look at all. */
    @Synchronized fun create(name: String): Result<Persona> = runCatching {
        val now = System.currentTimeMillis()
        val persona = Persona(name = name.trim(), prompt = "", createdAt = now, updatedAt = now)
        validate(persona)
        checkRoom()
        save(_personas.value + persona, persona.id)
        persona
    }

    @Synchronized fun rename(id: String, name: String): Result<Persona> = runCatching {
        update((get(id) ?: error("persona not found")).copy(name = name.trim())).getOrThrow()
    }

    @Synchronized fun update(persona: Persona): Result<Persona> = runCatching {
        validate(persona)
        val existing = _personas.value.firstOrNull { it.id == persona.id } ?: error("persona not found")
        // Content unchanged: do not write and do not bump the revision (the user tapped the tier already selected)
        if (persona.copy(revision = existing.revision, createdAt = existing.createdAt, updatedAt = existing.updatedAt, builtin = existing.builtin) == existing) {
            return@runCatching existing
        }
        val next = persona.copy(
            revision = existing.revision + 1,
            createdAt = existing.createdAt,
            updatedAt = System.currentTimeMillis(),
            builtin = existing.builtin,
        )
        save(_personas.value.map { if (it.id == persona.id) next else it })
        next
    }

    /** Copies one, named by the UI (each language's "copy" wording differs), truncated when too long; the copy is not the active one. */
    @Synchronized fun duplicate(id: String, name: (String) -> String = { "$it (copy)" }): Result<Persona> = runCatching {
        val source = get(id) ?: error("persona not found")
        val now = System.currentTimeMillis()
        val copy = source.copy(
            id = UUID.randomUUID().toString(), name = name(source.name).trim().take(PersonaPrompt.MAX_NAME),
            revision = 1, createdAt = now, updatedAt = now, builtin = false,
        )
        validate(copy)
        checkRoom()
        save(_personas.value + copy)
        copy
    }

    @Synchronized fun delete(id: String): Boolean {
        val existing = get(id) ?: return false
        if (existing.builtin) return false
        val next = _personas.value.filterNot { it.id == id }
        // The deleted one was the active persona: clear active in the same write
        return runCatching { save(next, _activeId.value.takeIf { it != id }); true }.getOrDefault(false)
    }

    private fun checkRoom() = check(_personas.value.size < MAX_PERSONAS) { "too many personas" }

    private fun validate(persona: Persona) {
        require(ID.matches(persona.id)) { "invalid persona id" }
        require(persona.name.isNotBlank()) { "name is required" }
        require(persona.name.length <= PersonaPrompt.MAX_NAME) { "name is too long" }
        require(persona.description.length <= MAX_DESCRIPTION) { "description is too long" }
        require(persona.prompt.length <= PersonaPrompt.MAX_PROMPT_CHARS) { "prompt is too long" }
        require(PersonaPrompt.nicknameAccepted(persona.nickname)) { "nickname has characters that cannot be used" }
    }

    @Synchronized private fun save(list: List<Persona>, active: String? = _activeId.value) {
        dir.mkdirs()
        val text = json.encodeToString(PersonaFile(personas = list, active = active))
        AtomicFiles.write(file, text, durable = false, move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.WriteDirect)
        _personas.value = list
        _activeId.value = active
    }

    private class Loaded(val personas: List<Persona>, val active: String?)

    private fun load(): Loaded {
        if (!file.isFile) return Loaded(emptyList(), null)
        return runCatching {
            val stored = json.decodeFromString<PersonaFile>(file.readText())
            val personas = stored.personas.filter { ID.matches(it.id) }
            // Active must point at a persona still in the list (a hand-edited file's or an old version's dangling id both count as none)
            Loaded(personas, stored.active?.takeIf { id -> personas.any { it.id == id } })
        }.getOrElse {
            // Keep an unreadable old file rather than letting the next save overwrite it directly
            runCatching { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.RenameBad, dedupe = false) }
            Loaded(emptyList(), null)
        }
    }

    companion object {
        const val MAX_DESCRIPTION = 160
        /** At most this many personas are stored; enough, yet not so many the list becomes unusable. */
        const val MAX_PERSONAS = 20
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")

        fun isValidId(id: String?): Boolean = id != null && ID.matches(id)
    }
}
