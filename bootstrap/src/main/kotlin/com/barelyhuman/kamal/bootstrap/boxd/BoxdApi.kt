package com.barelyhuman.kamal.bootstrap.boxd

enum class BoxdStatus {
    UNAUTHENTICATED, PERMISSION_DENIED, NOT_FOUND, RESOURCE_EXHAUSTED, INVALID_ARGUMENT,
    FAILED_PRECONDITION, ABORTED, UNAVAILABLE, INTERNAL, OTHER,
}

class BoxdException(message: String, val code: BoxdStatus? = null) : Exception(message)

/** boxd sizes are fixed classes; there is no catalog call, so these are the documented four. */
data class BoxdSize(val vcpu: Int, val memoryGib: Int) {
    val label: String get() = "$vcpu vCPU, $memoryGib GB RAM"
    companion object { val ALL = listOf(BoxdSize(1, 4), BoxdSize(2, 8), BoxdSize(4, 16), BoxdSize(8, 32)) }
}

data class BoxdMachine(val id: String, val name: String, val status: String, val accessDomain: String, val vcpu: Int, val memoryBytes: Long) {
    val httpsUrl: String get() = "https://$name.$accessDomain"
    val running: Boolean get() = status == "running"
}

/**
 * A boxd region. Machines live in one region for life and every call about a machine goes to that region's
 * endpoint, so the id and [apiUrl] must be kept with the machine. [enabled] is false when the org has not
 * switched the region on ("requested" or "available"), in which case creating there fails.
 */
data class BoxdRegion(val id: String, val name: String, val apiUrl: String, val home: Boolean = false, val enabled: Boolean = true, val orgState: String = "enabled") {
    companion object {
        /** Used before the list could be fetched. Frankfurt is the home region, where account calls go. */
        val FRANKFURT = BoxdRegion("fra", "Frankfurt", "https://boxd.sh:9443", home = true)
        val NEW_YORK = BoxdRegion("nyc", "New York", "https://nyc.boxd.sh:9443")
        val DEFAULTS = listOf(FRANKFURT, NEW_YORK)
    }
}

/** Picks the region to create in: [id] if given, else the home region. Fails clearly for a region the org has not enabled. */
fun chooseRegion(regions: List<BoxdRegion>, id: String?): BoxdRegion {
    val list = regions.ifEmpty { BoxdRegion.DEFAULTS }
    val region = if (id == null) list.firstOrNull { it.home && it.enabled } ?: list.firstOrNull { it.enabled }
    else list.firstOrNull { it.id == id } ?: throw BoxdException("boxd has no region '$id'. Choose one of: ${list.joinToString { it.id }}.", BoxdStatus.INVALID_ARGUMENT)
    if (region == null) throw BoxdException("No boxd region is enabled for this key's organization.", BoxdStatus.FAILED_PRECONDITION)
    if (!region.enabled) throw BoxdException("${region.name} is not enabled for your boxd organization (${region.orgState}). Ask an org admin to enable it, or choose another region.", BoxdStatus.FAILED_PRECONDITION)
    return region
}

data class BoxdExec(val output: String, val exitCode: Int)

/**
 * What the app needs from boxd. A boxd machine needs no runner: it is a workspace the agent reaches through
 * [exec]. A narrow interface so setup can be tested without the network.
 */
interface BoxdApi {
    /** The user id for the key. Doubles as the check that the key works, before anything is created. */
    suspend fun whoami(): String
    /** The regions, from the home endpoint. Account-level, so it works whichever region this client is bound to. */
    suspend fun regions(): List<BoxdRegion>
    suspend fun createMachine(name: String, size: BoxdSize, deleteAfterSecs: Long?): BoxdMachine
    suspend fun machine(id: String): BoxdMachine
    suspend fun exec(id: String, command: String): BoxdExec
    suspend fun clearDeleteAfter(id: String)
    /** Destroying something that is already gone counts as success. */
    suspend fun destroyMachine(id: String)
}
