package com.coloros16.liquidglass.hook

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.SystemClock
import java.io.File
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded ADPF hints for the capture worker and host's RenderThread. */
internal class CaptureGpuHint {
    private val running = AtomicBoolean()
    private val executor = RuntimeWorkPolicy.executor("DreamGlass-capture-gpu")
    private val sessionType = PerformanceHintManager.Session::class.java
    private val sendHint by lazy { runCatching { sessionType.getMethod("sendHint", Integer.TYPE) }.getOrNull() }
    private val cpuHint by lazy { runCatching { sessionType.getField("CPU_LOAD_UP").getInt(null) }.getOrNull() }
    private val gpuHint by lazy { runCatching { sessionType.getField("GPU_LOAD_UP").getInt(null) }.getOrNull() }
    private var renderTid = 0

    fun request(context: Context, captureTid: Int?, active: () -> Boolean) {
        if (!running.compareAndSet(false, true)) return
        val expiresAt = SystemClock.uptimeMillis() + 160L
        try {
            executor.execute {
                try {
                    if (SystemClock.uptimeMillis() >= expiresAt || !active()) return@execute
                    val send = sendHint ?: return@execute
                    val cpu = captureTid?.let { cpuHint }
                    val gpu = if (Build.VERSION.SDK_INT >= 35) gpuHint else null
                    if (cpu == null && gpu == null) return@execute
                    val manager = context.getSystemService(PerformanceHintManager::class.java) ?: return@execute
                    if (renderTid == 0) renderTid = findRenderThread()
                    val threads = listOfNotNull(renderTid.takeIf { it > 0 }, captureTid).toIntArray()
                    if (threads.isEmpty() || SystemClock.uptimeMillis() >= expiresAt || !active()) return@execute
                    val session = manager.createHintSession(threads, 8_000_000L)
                    if (session == null) {
                        renderTid = 0
                        return@execute
                    }
                    session.use {
                        if (SystemClock.uptimeMillis() >= expiresAt || !active()) return@use
                        if (cpu != null) runCatching { send.invoke(it, cpu) }
                        if (gpu != null) runCatching { send.invoke(it, gpu) }
                        val remaining = expiresAt - SystemClock.uptimeMillis()
                        if (remaining > 0) Thread.sleep(remaining)
                    }
                } catch (_: Exception) {
                    // Vendor builds can hide or decline the hint. Capture still proceeds.
                    renderTid = 0
                } finally {
                    running.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            running.set(false)
        }
    }

    private fun findRenderThread(): Int {
        val taskDir = File("/proc/self/task")
        for (name in taskDir.list().orEmpty()) {
            val tid = name.toIntOrNull() ?: continue
            val comm = runCatching { File(taskDir, "$name/comm").bufferedReader().use { it.readLine() } }.getOrNull()
            if (comm == "RenderThread") return tid
        }
        return 0
    }
}
