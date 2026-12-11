package com.barelyhuman.kamal.data

import android.content.Context
import com.barelyhuman.kamal.agent.AgentJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A boxd machine the app created but could not delete. It may still be billing, so it is remembered with its region. */
@Serializable
data class BoxdOrphan(val id: String, val region: String, val apiUrl: String = "")

/**
 * A create that was started and whose outcome is not known: the machine's id never arrived (or the app died first).
 * boxd deletes such a machine by itself after its lease, so this only warns the person.
 */
@Serializable
data class BoxdPending(val id: String, val name: String, val region: String, val apiUrl: String, val createdAt: Long)

interface BoxdOrphanStore {
    fun list(): List<BoxdOrphan>
    fun add(orphan: BoxdOrphan)
    fun remove(id: String)
    fun pending(): List<BoxdPending>
    fun addPending(p: BoxdPending)
    fun removePending(id: String)
}

class InMemoryBoxdOrphanStore : BoxdOrphanStore {
    private val items = linkedMapOf<String, BoxdOrphan>()
    override fun list() = items.values.toList()
    override fun add(orphan: BoxdOrphan) { items[orphan.id] = orphan }
    override fun remove(id: String) { items.remove(id) }
    private val marks = linkedMapOf<String, BoxdPending>()
    override fun pending() = marks.values.toList()
    override fun addPending(p: BoxdPending) { marks[p.id] = p }
    override fun removePending(id: String) { marks.remove(id) }
}

class PrefsBoxdOrphanStore(context: Context) : BoxdOrphanStore {
    private val prefs = context.getSharedPreferences("orphan-boxd", Context.MODE_PRIVATE)
    private val serializer = ListSerializer(BoxdOrphan.serializer())
    override fun list(): List<BoxdOrphan> =
        prefs.getString("all", null)?.let { runCatching { AgentJson.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
    override fun add(orphan: BoxdOrphan) = write(list().filterNot { it.id == orphan.id } + orphan)
    override fun remove(id: String) = write(list().filterNot { it.id == id })
    private val pendingSerializer = ListSerializer(BoxdPending.serializer())
    override fun pending(): List<BoxdPending> =
        prefs.getString("pending", null)?.let { runCatching { AgentJson.decodeFromString(pendingSerializer, it) }.getOrNull() }.orEmpty()
    override fun addPending(p: BoxdPending) = writePending(pending().filterNot { it.id == p.id } + p)
    override fun removePending(id: String) = writePending(pending().filterNot { it.id == id })
    private fun writePending(items: List<BoxdPending>) { prefs.edit().putString("pending", AgentJson.encodeToString(pendingSerializer, items)).apply() }
    private fun write(items: List<BoxdOrphan>) { prefs.edit().putString("all", AgentJson.encodeToString(serializer, items)).apply() }
}
