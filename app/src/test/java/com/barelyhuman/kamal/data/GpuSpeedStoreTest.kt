package com.barelyhuman.kamal.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GpuSpeedStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `the best speed of each kind is kept, per model`() {
        val s = GpuSpeedStore(File(tmp.newFolder("d"), "gpu-speed.txt"))
        assertNull(s.cpu("a.gguf"))
        assertEquals(4.6, s.record("a.gguf", onGpu = false, 4.6)!!, 0.001)
        assertEquals(4.9, s.record("a.gguf", onGpu = false, 4.9)!!, 0.001)
        assertEquals("a slow reply does not replace the best", 4.9, s.record("a.gguf", onGpu = false, 2.0)!!, 0.001)
        s.record("a.gguf", onGpu = true, 3.8)
        assertEquals(3.8, s.gpu("a.gguf")!!, 0.001)
        assertEquals(4.9, s.cpu("a.gguf")!!, 0.001)
        assertNull("another model is measured separately", s.cpu("b.gguf"))
    }

    @Test fun `values survive a new instance reading the same file`() {
        val f = File(tmp.newFolder("d"), "gpu-speed.txt")
        GpuSpeedStore(f).record("Qwen__x__Q4_K_M.gguf", onGpu = false, 4.94)
        GpuSpeedStore(f).record("Qwen__x__Q4_K_M.gguf", onGpu = true, 3.83)
        val again = GpuSpeedStore(f)
        assertEquals(4.9, again.cpu("Qwen__x__Q4_K_M.gguf")!!, 0.001)
        assertEquals(3.8, again.gpu("Qwen__x__Q4_K_M.gguf")!!, 0.001)
    }

    @Test fun `nonsense is ignored rather than stored`() {
        val s = GpuSpeedStore(File(tmp.newFolder("d"), "gpu-speed.txt"))
        assertNull(s.record("a.gguf", onGpu = false, 0.0))
        assertNull(s.record("a.gguf", onGpu = false, Double.NaN))
        assertNull(s.cpu("a.gguf"))
    }

    @Test fun `a damaged line does not stop the others`() {
        val f = File(tmp.newFolder("d"), "gpu-speed.txt")
        f.writeText("good.gguf\tcpu=4.9\ngarbage line\n\tcpu=1.0\n")
        val s = GpuSpeedStore(f)
        assertEquals(4.9, s.cpu("good.gguf")!!, 0.001)
        assertNull(s.cpu("garbage line"))
    }
}
