package com.barelyhuman.kamal.bootstrap.boxd

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private class FakeBoxd : BoxdApi {
    var created: Triple<String, BoxdSize, Long?>? = null
    var polls = 0
    var runningAfterPolls = 2
    var neverRunning = false
    var whoamiError: BoxdException? = null
    var createError: BoxdException? = null
    var pollError: BoxdException? = null
    var destroyError: Exception? = null
    var execResult = BoxdExec("ok\n", 0)
    var execError: Exception? = null
    var clearError: BoxdException? = null
    var terminalStatus: String? = null
    var leaseCleared = false
    val destroyed = mutableListOf<String>()
    val commands = mutableListOf<String>()

    override suspend fun regions() = BoxdRegion.DEFAULTS
    override suspend fun whoami(): String { whoamiError?.let { throw it }; return "usr_1" }
    override suspend fun createMachine(name: String, size: BoxdSize, deleteAfterSecs: Long?): BoxdMachine {
        createError?.let { throw it }
        created = Triple(name, size, deleteAfterSecs)
        return BoxdMachine("vm_1", name, "creating", "boxd.sh", size.vcpu, 0)
    }
    override suspend fun machine(id: String): BoxdMachine {
        polls++
        pollError?.let { throw it }
        terminalStatus?.let { return BoxdMachine(id, "my-box", it, "boxd.sh", 2, 0) }
        val up = !neverRunning && polls > runningAfterPolls
        return BoxdMachine(id, "my-box", if (up) "running" else "creating", "boxd.sh", 2, 0)
    }
    override suspend fun exec(id: String, command: String): BoxdExec { commands += command; execError?.let { throw it }; return execResult }
    override suspend fun clearDeleteAfter(id: String) { clearError?.let { throw it }; leaseCleared = true }
    override suspend fun destroyMachine(id: String) { destroyed += id; destroyError?.let { throw it } }
}

class BoxdMachineSetupTest {
    private val api = FakeBoxd()
    private var clock = 0L
    private val undeleted = mutableListOf<String>()
    private val log = mutableListOf<String>()
    private val setup = BoxdMachineSetup(
        api, BoxdTimeouts(startMs = 60_000, pollMs = 1_000),
        sleep = { clock += it }, now = { clock }, onUndeleted = { undeleted += it }, deleteBackoffMs = 1,
    )
    private val spec = BoxdSpec("my-box")

    @Test fun happyPathCreatesWithALeaseThenClearsIt() = runBlocking {
        val r = setup.create(spec) { log += it }
        assertEquals("vm_1", r.machineId); assertEquals(3, api.polls)
        assertEquals("https://my-box.boxd.sh", r.url)
        assertEquals(1800L, api.created!!.third)
        assertTrue(api.leaseCleared)
        assertTrue(api.commands.single().contains("mkdir -p '/home/boxd/kamal'"))
        assertTrue(api.destroyed.isEmpty())
    }

    @Test fun badKeyFailsBeforeAnythingIsCreated() = runBlocking {
        api.whoamiError = BoxdException("no", BoxdStatus.UNAUTHENTICATED)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertNull(api.created); assertTrue(api.destroyed.isEmpty()) }
    }

    @Test fun quotaErrorIsSurfacedAndNothingToClean() = runBlocking {
        api.createError = BoxdException("machine limit reached", BoxdStatus.RESOURCE_EXHAUSTED)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertTrue(e.message!!.contains("machine limit reached")); assertTrue(api.destroyed.isEmpty()) }
    }

    @Test fun neverRunningTimesOutAndDestroysTheMachine() = runBlocking {
        api.neverRunning = true
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) {
            assertTrue(e.message!!.contains("did not start")); assertEquals(listOf("vm_1"), api.destroyed); assertFalse(api.leaseCleared)
        }
    }

    @Test fun unauthenticatedWhilePollingIsNotRetried() = runBlocking {
        api.pollError = BoxdException("expired", BoxdStatus.UNAUTHENTICATED)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertEquals(1, api.polls); assertEquals(listOf("vm_1"), api.destroyed) }
    }

    @Test fun workspaceFailureDestroysAndKeepsTheLease() = runBlocking {
        api.execResult = BoxdExec("", 1)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertEquals(listOf("vm_1"), api.destroyed); assertFalse(api.leaseCleared) }
    }

    @Test fun failedDestroyIsRememberedAndNamed() = runBlocking {
        api.execResult = BoxdExec("", 1)
        api.destroyError = BoxdException("down", BoxdStatus.UNAVAILABLE)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) {
            assertEquals(listOf("vm_1"), undeleted); assertTrue(e.message!!.contains("vm_1")); assertEquals(4, api.destroyed.size)
        }
    }

    @Test fun cancellationDestroysTheMachine() = runBlocking {
        api.neverRunning = true
        val s = BoxdMachineSetup(api, BoxdTimeouts(startMs = 60_000, pollMs = 1_000), sleep = { yield() }, now = { clock }, deleteBackoffMs = 1)
        val job = launch { s.create(spec) }
        repeat(5) { yield() }
        job.cancelAndJoin()
        assertEquals(listOf("vm_1"), api.destroyed)
    }

    @Test fun terminalStatusFailsFastAndDestroys() = runBlocking {
        api.terminalStatus = "failed"
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertTrue(e.message!!.contains("failed")); assertEquals(1, api.polls); assertEquals(listOf("vm_1"), api.destroyed) }
    }

    @Test fun ambiguousCreateFailureMentionsPossibleOrphan() = runBlocking {
        api.createError = BoxdException("could not reach boxd", BoxdStatus.UNAVAILABLE)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertTrue(e.message!!.contains("may have been created")) }
    }

    @Test fun clearFailureDestroysTheMachine() = runBlocking {
        api.clearError = BoxdException("nope", BoxdStatus.INTERNAL)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertEquals(listOf("vm_1"), api.destroyed); assertFalse(api.leaseCleared) }
    }

    @Test fun leaseAlreadyExpiredIsExplained() = runBlocking {
        api.clearError = BoxdException("gone", BoxdStatus.NOT_FOUND)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertTrue(e.message!!.contains("time limit")) }
    }

    @Test fun execFailureDestroysTheMachine() = runBlocking {
        api.execError = BoxdException("exec failed", BoxdStatus.INTERNAL)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertTrue(e.message!!.contains("exec failed")); assertEquals(listOf("vm_1"), api.destroyed) }
    }

    @Test fun refusedTokenDuringCleanupIsNotRetried() = runBlocking {
        api.execResult = BoxdExec("", 1)
        api.destroyError = BoxdException("denied", BoxdStatus.PERMISSION_DENIED)
        try { setup.create(spec); fail() } catch (e: BoxdSetupException) { assertEquals(1, api.destroyed.size); assertEquals(listOf("vm_1"), undeleted) }
    }

    @Test fun badNameOrFolderIsRejectedBeforeAnyCall() = runBlocking {
        for (bad in listOf(BoxdSpec("Bad Name"), BoxdSpec("ok", workspaceRoot = "~/kamal"), BoxdSpec("ok", workspaceRoot = ""))) {
            try { setup.create(bad); fail() } catch (e: BoxdSetupException) { assertNull(api.created) }
        }
    }

    @Test fun resultCarriesTheRegionForLaterCalls() = runBlocking {
        assertEquals("nyc", setup.create(BoxdSpec("my-box", region = "nyc")).region)
    }

    @Test fun chooseRegionDefaultsToHomeAndExplainsDisabledOnes() {
        val regions = listOf(BoxdRegion("nyc", "New York", "https://nyc.boxd.sh:9443", enabled = false, orgState = "available"), BoxdRegion.FRANKFURT)
        assertEquals("fra", chooseRegion(regions, null).id)
        assertEquals("fra", chooseRegion(emptyList(), null).id)
        try { chooseRegion(regions, "nyc"); fail() } catch (e: BoxdException) { assertTrue(e.message!!.contains("not enabled")); assertEquals(BoxdStatus.FAILED_PRECONDITION, e.code) }
        try { chooseRegion(regions, "xyz"); fail() } catch (e: BoxdException) { assertTrue(e.message!!.contains("fra")); assertEquals(BoxdStatus.INVALID_ARGUMENT, e.code) }
    }

    @Test fun workspacePathIsQuoted() = runBlocking {
        setup.create(BoxdSpec("x", workspaceRoot = "/w/it's"))
        assertTrue(api.commands.single().contains("'/w/it'\\''s'"))
    }
}
