package com.barelyhuman.kamal.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CpuInfoTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A phone whose cores report [clocks] (in kHz), the way /sys/devices/system/cpu looks. */
    private fun phone(vararg clocks: Long): File {
        val root = tmp.newFolder("cpu")
        clocks.forEachIndexed { i, clock ->
            File(root, "cpu$i/cpufreq").mkdirs()
            File(root, "cpu$i/cpufreq/cpuinfo_max_freq").writeText("$clock\n")
        }
        return root
    }

    @Test fun `four fast cores and four slow ones means automatic uses three`() {
        // A Snapdragon 7s Gen 3: four fast cores at 2.4-2.8 GHz, four at 1.9.
        val cpu = CpuInfo.read(phone(2808000, 2419200, 2419200, 2419200, 1900800, 1900800, 1900800, 1900800))
        assertEquals(4, cpu.fastCores)
        assertEquals(3, cpu.autoThreads)
    }

    @Test fun `every fast core in use is the case that makes the app stutter`() {
        val cpu = CpuInfo.read(phone(2808000, 2419200, 2419200, 2419200, 1900800, 1900800, 1900800, 1900800))
        assertTrue(cpu.usesEveryFastCore(4))
        assertTrue(cpu.usesEveryFastCore(6))
        assertFalse(cpu.usesEveryFastCore(3))
        assertFalse(cpu.usesEveryFastCore(0))
    }

    @Test fun `cores of the same speed are not split into fast and slow`() {
        val cpu = CpuInfo.read(phone(2000000, 2000000, 2000000, 2000000))
        assertEquals(0, cpu.fastCores)
        assertEquals(3, cpu.autoThreads) // one fewer than four, kept at the 2-3 the engine uses
        assertFalse(cpu.usesEveryFastCore(4))
    }

    @Test fun `a phone that will not say gives no numbers rather than wrong ones`() {
        val cpu = CpuInfo.read(tmp.newFolder("empty"))
        assertEquals(0, cpu.fastCores)
        assertEquals(0, cpu.autoThreads)
    }

    @Test fun `two fast cores are not overcommitted`() {
        val cpu = CpuInfo.read(phone(2400000, 2400000, 1800000, 1800000))
        assertEquals(2, cpu.fastCores)
        assertEquals(2, cpu.autoThreads)
        assertTrue(cpu.usesEveryFastCore(2))
    }
}
