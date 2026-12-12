package com.barelyhuman.kamal.data

import java.io.File

/**
 * Notices when the GPU took the app down. A native crash or an out-of-memory kill cannot be caught, so a file is
 * written before the model is put on the GPU and removed when the reply is done (or the person closed the app on
 * purpose). If the file is still there the next time the app starts, the process died while the GPU was in use, and
 * the GPU is switched off until the person turns it back on.
 */
class GpuGuard(private val file: File) {
    fun arm() { file.parentFile?.mkdirs(); file.writeText(System.currentTimeMillis().toString()) }
    fun disarm() { file.delete() }
    fun wasInterrupted(): Boolean = file.exists()
}
