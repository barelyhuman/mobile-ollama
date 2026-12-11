package com.barelyhuman.kamal.data

import android.content.Context
import com.barelyhuman.kamal.agent.AgentJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A boxd machine the app created but could not delete. It may still be billing, so it is remembered with its region. */
@Serializable
data class BoxdOrphan(val id: String, val region: String)

interface BoxdOrphanStore {
    fun list(): List<BoxdOrphan>
    fun add(orphan: BoxdOrphan)
    fun remove(id: String)
}

class InMemoryBoxdOrphanStore : BoxdOrphanStore {
    private val items = linkedMapOf<String, BoxdOrphan>()
    override fun list() = items.values.toList()
    override fun add(orphan: BoxdOrphan) { items[orphan.id] = orphan }
    override fun remove(id: String) { items.remove(id) }
}

class PrefsBoxdOrphanStore(context: Context) : BoxdOrphanStore {
    private val prefs = context.getSharedPreferences("orphan-boxd", Context.MODE_PRIVATE)
    private val serializer = ListSerializer(BoxdOrphan.serializer())
    override fun list(): List<BoxdOrphan> =
        prefs.getString("all", null)?.let { runCatching { AgentJson.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
    override fun add(orphan: BoxdOrphan) = write(list().filterNot { it.id == orphan.id } + orphan)
    override fun remove(id: String) = write(list().filterNot { it.id == id })
    private fun write(items: List<BoxdOrphan>) { prefs.edit().putString("all", AgentJson.encodeToString(serializer, items)).apply() }
}
