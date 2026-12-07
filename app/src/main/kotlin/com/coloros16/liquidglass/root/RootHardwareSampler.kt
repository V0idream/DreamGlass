package com.coloros16.liquidglass.root

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import com.coloros16.liquidglass.hook.HardwareSensorPipe
import com.coloros16.liquidglass.hook.RuntimeWorkPolicy
import java.util.concurrent.atomic.AtomicBoolean

/** Only previously authorized DreamGlass can open the read-only root sampler. */
internal object RootHardwareSampler {
    const val CALL = "status-bar-hardware"
    const val DATA = "hardware"
    const val SAMPLED_AT = "sampledAt"
    private const val FRESH_MS = 2500L
    private data class Snapshot(val time: Long, val data: String)
    private val running = AtomicBoolean()
    private val worker by lazy { RuntimeWorkPolicy.executor("DreamGlass-root-hardware") }
    private val pipe = HardwareSensorPipe(root = true)
    @Volatile private var snapshot: Snapshot? = null
    @Volatile private var nextSample = 0L

    fun get(context: Context): Bundle? {
        val now = SystemClock.elapsedRealtime()
        if (now >= nextSample && running.compareAndSet(false, true)) {
            runCatching { worker.execute {
                try {
                    if (!RootGrant.canTryAutomatically(context)) {
                        snapshot = null
                        pipe.close()
                        nextSample = SystemClock.elapsedRealtime() + 5000L
                    } else {
                        pipe.read(context)?.let { snapshot = Snapshot(SystemClock.elapsedRealtime(), it) }
                    }
                } finally {
                    running.set(false)
                }
            } }.onFailure { running.set(false) }
        }
        val current = snapshot?.takeIf { now - it.time < FRESH_MS } ?: return null
        return Bundle().apply {
            putString(DATA, current.data)
            putLong(SAMPLED_AT, current.time)
        }
    }
}
