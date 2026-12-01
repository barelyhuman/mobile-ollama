package com.barelyhuman.mobileollama.data

import android.content.Context

/** Droplets the app created but could not delete (failed setup, no network). They may still be billing, so they are remembered. */
interface OrphanDropletStore {
    fun list(): List<Long>
    fun add(id: Long)
    fun remove(id: Long)
}

class InMemoryOrphanDropletStore : OrphanDropletStore {
    private val ids = linkedSetOf<Long>()
    override fun list() = ids.toList()
    override fun add(id: Long) { ids += id }
    override fun remove(id: Long) { ids -= id }
}

class PrefsOrphanDropletStore(context: Context) : OrphanDropletStore {
    private val prefs = context.getSharedPreferences("orphan-droplets", Context.MODE_PRIVATE)
    override fun list() = prefs.getStringSet("ids", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.sorted()
    override fun add(id: Long) = write(list() + id)
    override fun remove(id: Long) = write(list() - id)
    private fun write(ids: List<Long>) { prefs.edit().putStringSet("ids", ids.map { it.toString() }.toSet()).apply() }
}
