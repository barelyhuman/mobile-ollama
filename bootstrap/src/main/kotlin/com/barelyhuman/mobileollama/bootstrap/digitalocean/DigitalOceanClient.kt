package com.barelyhuman.mobileollama.bootstrap.digitalocean

import com.barelyhuman.mobileollama.agent.AgentJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class DigitalOceanException(message: String, val status: Int? = null) : Exception(message)

data class DoRegion(val slug: String, val name: String, val available: Boolean)

data class DoSize(
    val slug: String,
    val memoryMb: Int,
    val vcpus: Int,
    val diskGb: Int,
    val monthlyUsd: Double,
    val hourlyUsd: Double,
    val regions: List<String>,
    val available: Boolean,
) {
    val label: String get() = "${vcpus} vCPU, ${memoryMb / 1024.0}".removeSuffix(".0") + " GB RAM, $diskGb GB disk"
}

data class DoDroplet(val id: Long, val name: String, val status: String, val publicIpv4: String?)

/** What the app needs from DigitalOcean. A narrow interface so setup can be tested without the network. */
interface DigitalOceanApi {
    suspend fun regions(): List<DoRegion>
    suspend fun sizes(): List<DoSize>
    suspend fun createDroplet(name: String, region: String, size: String, image: String, userData: String): DoDroplet
    suspend fun droplet(id: Long): DoDroplet
    /** Deleting something that is already gone counts as success. */
    suspend fun deleteDroplet(id: Long)

    /**
     * Read permissions the token lacks that creating a droplet depends on, as short names like "image read".
     * Checked without creating anything, so a bad token is caught before the person waits or pays.
     */
    suspend fun missingPermissions(): List<String> = emptyList()
}

/**
 * DigitalOcean API v2. A custom-scoped token works, which is worth telling people so they do not hand over a
 * full-access token. Per DigitalOcean's scope docs, creating a droplet needs droplet:create plus read access to
 * everything it touches: droplet, regions, sizes, actions, image, snapshot and vpc. Deleting needs droplet:delete.
 * (The OpenAPI spec lists only droplet:create for that endpoint; the scope docs are what is enforced.)
 */
class DigitalOceanClient(
    private val token: String,
    baseUrl: String = "https://api.digitalocean.com",
    http: OkHttpClient = OkHttpClient(),
) : DigitalOceanApi {
    private val base = baseUrl.trimEnd('/').toHttpUrl()
    private val http = http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()

    override suspend fun regions(): List<DoRegion> =
        AgentJson.decodeFromString<RegionsResponse>(call("GET", "v2/regions?per_page=200")).regions.map { DoRegion(it.slug, it.name, it.available) }

    override suspend fun sizes(): List<DoSize> =
        AgentJson.decodeFromString<SizesResponse>(call("GET", "v2/sizes?per_page=200")).sizes.map {
            DoSize(it.slug, it.memory, it.vcpus, it.disk, it.priceMonthly, it.priceHourly, it.regions, it.available)
        }

    override suspend fun createDroplet(name: String, region: String, size: String, image: String, userData: String): DoDroplet {
        val body = buildJsonObject {
            put("name", name)
            put("region", region)
            put("size", size)
            put("image", image)
            put("user_data", userData)
        }
        return AgentJson.decodeFromString<DropletResponse>(call("POST", "v2/droplets", body.toString())).droplet.toModel()
    }

    override suspend fun droplet(id: Long): DoDroplet =
        AgentJson.decodeFromString<DropletResponse>(call("GET", "v2/droplets/$id")).droplet.toModel()

    override suspend fun deleteDroplet(id: Long) {
        try {
            call("DELETE", "v2/droplets/$id")
        } catch (e: DigitalOceanException) {
            if (e.status != 404) throw e
        }
    }

    override suspend fun missingPermissions(): List<String> {
        // regions and sizes are proven by the calls that load the choices, so check the others.
        val checks = listOf("droplet" to "v2/droplets?per_page=1", "actions" to "v2/actions?per_page=1", "image" to "v2/images?per_page=1",
            "snapshot" to "v2/snapshots?per_page=1", "vpc" to "v2/vpcs?per_page=1")
        return checks.mapNotNull { (scope, path) ->
            try { call("GET", path); null } catch (e: DigitalOceanException) { if (e.status == 403) "$scope read" else throw e }
        }
    }

    private suspend fun call(method: String, path: String, json: String? = null): String = withContext(Dispatchers.IO) {
        val url = base.resolve("/$path") ?: throw DigitalOceanException("bad address")
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .method(method, json?.toRequestBody(JSON) ?: if (method == "POST") "".toRequestBody() else null).build()
        try {
            http.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw DigitalOceanException(describe(resp.code, text), resp.code)
                text
            }
        } catch (e: IOException) {
            throw DigitalOceanException("Could not reach DigitalOcean (${e.message ?: e::class.simpleName}). Check the connection and try again.")
        }
    }

    private fun describe(status: Int, body: String): String {
        val detail = runCatching { AgentJson.decodeFromString<ErrorBody>(body).message }.getOrNull()?.takeIf { it.isNotBlank() }
        return when (status) {
            401 -> "DigitalOcean did not accept that token. Check that it is current and copied completely."
            403 -> "That token is not allowed to do this${detail?.let { " ($it)" } ?: ""}. It needs: droplet create, read and delete, plus read for regions, sizes, actions, images, snapshots and VPCs."
            404 -> detail ?: "DigitalOcean could not find that."
            422 -> detail ?: "DigitalOcean could not create that."
            429 -> "DigitalOcean is limiting requests. Wait a minute and try again."
            in 500..599 -> "DigitalOcean had a problem (HTTP $status). Try again shortly."
            else -> detail ?: "DigitalOcean answered HTTP $status."
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/** Basic shared machines with at least 2 GB of memory in [region], cheapest first. Builds and tests need the memory. */
fun suggestedSizes(sizes: List<DoSize>, region: String, limit: Int = 3): List<DoSize> =
    sizes.filter { it.available && region in it.regions && it.memoryMb >= 2048 && it.slug.startsWith("s-") }
        .sortedBy { it.monthlyUsd }.take(limit)

@Serializable private data class ErrorBody(val message: String? = null)
@Serializable private data class RegionsResponse(val regions: List<RegionDto> = emptyList())
@Serializable private data class RegionDto(val slug: String, val name: String = "", val available: Boolean = true)
@Serializable private data class SizesResponse(val sizes: List<SizeDto> = emptyList())
@Serializable private data class SizeDto(
    val slug: String,
    val memory: Int = 0,
    val vcpus: Int = 0,
    val disk: Int = 0,
    @SerialName("price_monthly") val priceMonthly: Double = 0.0,
    @SerialName("price_hourly") val priceHourly: Double = 0.0,
    val regions: List<String> = emptyList(),
    val available: Boolean = true,
)
@Serializable private data class DropletResponse(val droplet: DropletDto)
@Serializable private data class DropletDto(val id: Long, val name: String = "", val status: String = "new", val networks: NetworksDto = NetworksDto()) {
    fun toModel() = DoDroplet(id, name, status, networks.v4.firstOrNull { it.type == "public" }?.ipAddress)
}
@Serializable private data class NetworksDto(val v4: List<V4Dto> = emptyList())
@Serializable private data class V4Dto(@SerialName("ip_address") val ipAddress: String = "", val type: String = "")
