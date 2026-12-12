package com.barelyhuman.kamal.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class KillSwitchTest {
    private val original = KillSwitch.kill
    private val events = mutableListOf<String>()

    @Before fun setUp() { KillSwitch.kill = { events += "kill" } }
    @After fun tearDown() { KillSwitch.kill = original }

    @Test fun `the cleanup runs first, then the process is killed`() {
        val stop = { events += "stop" }
        KillSwitch.register(stop)
        KillSwitch.engage("test")
        assertEquals(listOf("stop", "kill"), events)
        KillSwitch.unregister(stop)
    }

    @Test fun `the process is killed even if the cleanup throws or nothing is registered`() {
        val broken: () -> Unit = { throw IllegalStateException("boom") }
        KillSwitch.register(broken)
        KillSwitch.engage("test")
        KillSwitch.unregister(broken)
        KillSwitch.engage("again, with nothing registered")
        assertEquals(listOf("kill", "kill"), events)
    }

    @Test fun `a view model that went away no longer gets called`() {
        val stop = { events += "stop" }
        KillSwitch.register(stop)
        KillSwitch.unregister(stop)
        KillSwitch.engage("test")
        assertEquals(listOf("kill"), events)
    }
}
