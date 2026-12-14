package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.assistant.AppSettings
import com.barelyhuman.kamal.data.GpuGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** The model could not be loaded (as opposed to the reply failing after it was). */
class ModelLoadException(cause: Throwable) : Exception(cause.message, cause)

/** What identifies a loaded model: a change in any of these needs a different load. */
data class EngineKey(
    val path: String,
    val length: Long,
    val lastModified: Long,
    val numCtx: Int,
    val threads: Int,
    /** What was asked for. A GPU that failed to load falls back to the CPU but is not retried on every reply. */
    val gpu: Boolean,
)

/**
 * Keeps one model loaded between replies, so each reply does not pay the seconds it takes to load.
 *
 * - One model at a time: a different key closes the old model before the new one is loaded.
 * - The lock is held for the whole run, so replies in different threads go one after another. A reply waiting for
 *   the lock is cancellable.
 * - It unloads after [idleMs] with no use, on memory pressure, when its file is deleted or its settings change.
 * - The GPU guard is armed only while the GPU is loading or generating, never while an idle model sits there.
 * - Temperature is not part of the key; it is given to the model per reply (see [LoadedModel.client]).
 */
class EngineHolder(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val guard: GpuGuard,
    private val loader: (file: File, settings: AppSettings, gpu: Boolean) -> LoadedModel,
    private val log: (tag: String, message: String) -> Unit = { _, _ -> },
    private val logError: (tag: String, message: String, e: Throwable) -> Unit = { _, _, _ -> },
    private val idleMs: Long = IDLE_UNLOAD_MS,
) {
    private val lock = Mutex()
    private var model: LoadedModel? = null
    private var key: EngineKey? = null
    private var onGpu = false
    private var idleTimer: Job? = null
    private val releaseAfterRun = AtomicBoolean(false)

    /** True while a model is in memory (for tests and the log). */
    val isLoaded: Boolean get() = model != null

    /** True when the model in memory has its layers on the GPU (false for the CPU, including Mamba models). */
    val loadedOnGpu: Boolean get() = model != null && onGpu

    /** The file name of the model in memory, for measuring and reporting its speed per model. */
    val loadedModelName: String? get() = key?.path?.let { File(it).name }

    fun keyFor(file: File, settings: AppSettings) =
        EngineKey(file.path, file.length(), file.lastModified(), settings.numCtx, settings.threads, settings.useGpu)

    /**
     * Runs [block] with the model for [file], loading it first if it is not the one already loaded. [onLoading] is
     * called only when a load actually happens (so a reply that finds the model ready shows no "Loading").
     */
    suspend fun <T> withModel(
        file: File,
        settings: AppSettings,
        onLoading: () -> Unit = {},
        block: suspend (LoadedModel) -> T,
    ): T = lock.withLock {
        idleTimer?.cancel()
        val wanted = keyFor(file, settings)
        if (model != null && key == wanted) {
            log("model", "reused loaded model ${file.name}")
        } else {
            onLoading()
            closeLocked(if (model != null) "a different model or settings are needed" else null)
            loadLocked(file, settings, wanted)
        }
        val current = model!!
        if (onGpu) guard.arm()
        try {
            block(current)
        } finally {
            // Reached after a normal end, an error or a Stop; not after a crash or a kill, which is the point.
            guard.disarm()
            if (releaseAfterRun.getAndSet(false)) {
                closeLocked("the system is short of memory")
            } else if (model != null) {
                log("model", "kept loaded; unloads after ${idleMs / 1000}s idle")
                startIdleTimer()
            }
        }
    }

    private suspend fun loadLocked(file: File, settings: AppSettings, wanted: EngineKey) {
        val started = System.nanoTime()
        var gpu = settings.useGpu
        val loaded = try {
            if (gpu) {
                guard.arm()
                try {
                    withContext(ioDispatcher) { loader(file, settings, true) }
                } catch (e: CancellationException) {
                    guard.disarm()
                    throw e
                } catch (e: Throwable) {
                    guard.disarm()
                    logError("model", "loading ${file.name} on the GPU failed; using the CPU", e)
                    gpu = false
                    withContext(ioDispatcher) { loader(file, settings, false) }
                }
            } else {
                withContext(ioDispatcher) { loader(file, settings, false) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logError("model", "loading ${file.name} failed", e)
            guard.disarm()
            throw ModelLoadException(e)
        }
        // Loaded: an idle model on the GPU must not look like "the GPU is in use".
        guard.disarm()
        // Hybrid models stay on the CPU even with the GPU on (the engine decides, from the model's architecture):
        // their scan is sequential and OpenCL was measured slower than the CPU for them.
        if (gpu && loaded.recurrent) {
            log("model", "${file.name} has Mamba layers, which are slower on the GPU; running it on the CPU")
            gpu = false
        }
        // "On the GPU" has to mean the weights are on it: llama.cpp can take no layers at all (an unsupported model,
        // a driver without the memory) and then the model runs on the CPU while the setting says GPU. Ask it.
        if (gpu && loaded.gpuLayers == 0) {
            log("model", "loaded ${file.name} with the GPU on, but it took no layers; running on the CPU instead")
            gpu = false
        }
        model = loaded
        key = wanted
        onGpu = gpu
        val ms = (System.nanoTime() - started) / 1_000_000
        val where = when {
            loaded.recurrent && settings.useGpu -> "CPU, Mamba model (the GPU is slower for it)"
            !gpu && settings.gpuTurnedOff -> "CPU, the GPU was turned off after a stop"
            !gpu && !settings.useGpu -> "CPU, GPU off"
            !gpu -> "CPU, the GPU took no layers"
            loaded.gpuLayers > 0 -> "GPU, ${loaded.gpuLayers} layers"
            else -> "GPU"
        }
        log("model", "loaded ${file.name} (${humanSize(file.length())}, context ${settings.numCtx}, ${settings.threads} threads, $where) in ${"%.1fs".format(java.util.Locale.US, ms / 1000.0)}")
        loaded.backend.lines().filter { it.isNotBlank() }.take(12).forEach { log("backend", it.trim()) }
    }

    /** Must hold [lock]. */
    private fun closeLocked(reason: String?) {
        val old = model ?: return
        model = null; key = null; onGpu = false
        try { old.close() } catch (e: Throwable) { logError("model", "closing the model failed", e) }
        if (reason != null) log("model", "unloaded: $reason")
    }

    private fun startIdleTimer() {
        idleTimer?.cancel()
        idleTimer = scope.launch {
            delay(idleMs)
            lock.withLock { closeLocked("idle for ${idleMs / 1000}s") }
        }
    }

    /** Unloads when the model's file is [fileName]'s file, e.g. because it was deleted. Waits for a running reply. */
    fun unloadIfFile(path: String) = unloadIf("its file was deleted") { it.path == path }

    /** Unloads when [settings] would need a different load than the one in memory. */
    fun unloadIfSettingsDiffer(settings: AppSettings) =
        unloadIf("settings changed") { it.numCtx != settings.numCtx || it.threads != settings.threads || it.gpu != settings.useGpu }

    private fun unloadIf(reason: String, matches: (EngineKey) -> Boolean) {
        scope.launch {
            lock.withLock {
                val k = key
                if (k != null && matches(k)) closeLocked(reason)
            }
        }
    }

    /** The system is short of memory: close now if idle, else right after the running reply. */
    fun trimMemory() {
        releaseAfterRun.set(true)
        scope.launch {
            if (lock.tryLock()) {
                try {
                    if (releaseAfterRun.getAndSet(false)) closeLocked("the system is short of memory")
                } finally {
                    lock.unlock()
                }
            }
        }
    }

    /** The view model is going away. The process is usually about to end; free the memory if it is not. */
    fun shutdown() {
        idleTimer?.cancel()
        if (lock.tryLock()) {
            try { closeLocked("closing") } finally { lock.unlock() }
        } else {
            releaseAfterRun.set(true)
        }
    }

    companion object {
        const val IDLE_UNLOAD_MS = 5 * 60 * 1000L
    }
}
