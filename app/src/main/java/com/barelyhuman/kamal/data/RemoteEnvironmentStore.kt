package com.barelyhuman.kamal.data

import android.content.Context
import com.barelyhuman.kamal.agent.AgentJson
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
    /** "digitalocean" when the app created the machine (and so can delete it), otherwise null. */
    val provider: String? = null,
    /** The provider's id for the machine, e.g. the droplet id. */
    val providerId: String? = null,
    val monthlyUsd: Double? = null,
    /** boxd only: the region id the machine lives in ("fra", "nyc"). Calls about it must go to that region's endpoint. */
    val region: String? = null,
    /** boxd only: the absolute folder on the machine where this app's threads work. */
    val workspaceRoot: String? = null,
    /** boxd only: the region's API endpoint, kept so later calls never have to guess it. */
    val apiUrl: String = "",
) {
    val tokenSecretName: String get() = "remote-token:$id"
    val isDigitalOcean: Boolean get() = provider == DIGITALOCEAN && providerId != null
    /** A boxd machine: no runner, no token and no certificate; the app drives it through boxd's exec API. */
    val isBoxd: Boolean get() = provider == BOXD && providerId != null

    companion object {
        const val DIGITALOCEAN = "digitalocean"
        const val BOXD = "boxd"
        /** The boxd API key (bxd_...), stored encrypted like any other key. */
        const val BOXD_KEY_SECRET = "boxd-api-key"
        /** The account token used to create and delete machines. Stored encrypted like any other key. */
        const val DIGITALOCEAN_TOKEN_SECRET = "digitalocean-token"
    }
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
