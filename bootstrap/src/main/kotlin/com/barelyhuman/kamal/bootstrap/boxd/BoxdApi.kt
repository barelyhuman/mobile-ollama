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

data class BoxdExec(val output: String, val exitCode: Int)

/**
 * What the app needs from boxd. A boxd machine needs no runner: it is a workspace the agent reaches through
 * [exec]. A narrow interface so setup can be tested without the network.
 */
interface BoxdApi {
    /** The user id for the key. Doubles as the check that the key works, before anything is created. */
    suspend fun whoami(): String
    suspend fun createMachine(name: String, size: BoxdSize, deleteAfterSecs: Long?): BoxdMachine
    suspend fun machine(id: String): BoxdMachine
    suspend fun exec(id: String, command: String): BoxdExec
    suspend fun clearDeleteAfter(id: String)
    /** Destroying something that is already gone counts as success. */
    suspend fun destroyMachine(id: String)
}
