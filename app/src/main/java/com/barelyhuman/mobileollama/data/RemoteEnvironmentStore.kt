package com.barelyhuman.mobileollama.data

import android.content.Context
import com.barelyhuman.mobileollama.agent.AgentJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A machine set up as a workspace. The access token is a secret and lives in the SecretStore, not here. */
@Serializable
data class RemoteEnvironment(
    val id: String,
    val name: String,
    val url: String,
    /** SHA-256 of the runner's certificate, read over SSH during setup. Empty only for plain-http test servers. */
    val certSha256: String,
) {
    val tokenSecretName: String get() = "remote-token:$id"
}

interface RemoteEnvironmentStore {
    fun list(): List<RemoteEnvironment>
    fun save(env: RemoteEnvironment)
    fun remove(id: String)
}

class InMemoryRemoteEnvironmentStore : RemoteEnvironmentStore {
    private val items = linkedMapOf<String, RemoteEnvironment>()
    override fun list() = items.values.toList()
    override fun save(env: RemoteEnvironment) { items[env.id] = env }
    override fun remove(id: String) { items.remove(id) }
}

class PrefsRemoteEnvironmentStore(context: Context) : RemoteEnvironmentStore {
    private val prefs = context.getSharedPreferences("remote-environments", Context.MODE_PRIVATE)
    private val serializer = ListSerializer(RemoteEnvironment.serializer())

    override fun list(): List<RemoteEnvironment> =
        prefs.getString("all", null)?.let { runCatching { AgentJson.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

    override fun save(env: RemoteEnvironment) = write(list().filterNot { it.id == env.id } + env)
    override fun remove(id: String) = write(list().filterNot { it.id == id })

    private fun write(items: List<RemoteEnvironment>) {
        prefs.edit().putString("all", AgentJson.encodeToString(serializer, items)).apply()
    }
}
