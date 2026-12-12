package com.barelyhuman.kamal.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Earlier versions of Kamal could create DigitalOcean droplets and boxd machines, and kept a record of them in the
 * app's private storage. This version cannot delete them, but they keep billing until someone does, so what the old
 * records say is shown once, with where to remove them. Nothing here talks to a provider.
 */
object LegacyMachines {
    @Serializable private data class Env(val name: String = "", val provider: String? = null, val providerId: String? = null, val region: String? = null)
    @Serializable private data class BoxdOrphan(val id: String = "", val region: String = "")

    private val json = Json { ignoreUnknownKeys = true }

    /** Pure, so it can be tested: turns the old stored records into one readable line per machine. */
    fun describe(environmentsJson: String?, orphanDropletIds: Set<String>, orphanBoxdJson: String?): List<String> {
        val lines = linkedMapOf<String, String>()
        val envs = environmentsJson?.let { runCatching { json.decodeFromString(ListSerializer(Env.serializer()), it) }.getOrNull() }.orEmpty()
        for (e in envs) {
            val id = e.providerId ?: continue
            when (e.provider) {
                "digitalocean" -> lines["do:$id"] = "DigitalOcean droplet $id (\"${e.name}\")"
                "boxd" -> lines["boxd:$id"] = "boxd machine \"${e.name}\" ($id${e.region?.let { ", $it" }.orEmpty()})"
            }
        }
        for (id in orphanDropletIds.filter { it.isNotBlank() }.sorted()) {
            lines.putIfAbsent("do:$id", "DigitalOcean droplet $id (a failed setup could not delete it)")
        }
        val boxdOrphans = orphanBoxdJson?.let { runCatching { json.decodeFromString(ListSerializer(BoxdOrphan.serializer()), it) }.getOrNull() }.orEmpty()
        for (o in boxdOrphans.filter { it.id.isNotBlank() }) {
            lines.putIfAbsent("boxd:${o.id}", "boxd machine ${o.id} (a failed setup could not delete it)")
        }
        return lines.values.toList()
    }

    /** What the old records list, unless the person already dismissed the notice. */
    fun read(context: Context): List<String> {
        if (context.getSharedPreferences("legacy-notice", Context.MODE_PRIVATE).getBoolean("dismissed", false)) return emptyList()
        return describe(
            context.getSharedPreferences("remote-environments", Context.MODE_PRIVATE).getString("all", null),
            context.getSharedPreferences("orphan-droplets", Context.MODE_PRIVATE).getStringSet("ids", emptySet()).orEmpty(),
            context.getSharedPreferences("orphan-boxd", Context.MODE_PRIVATE).getString("all", null),
        )
    }

    fun dismiss(context: Context) {
        context.getSharedPreferences("legacy-notice", Context.MODE_PRIVATE).edit().putBoolean("dismissed", true).apply()
    }
}
