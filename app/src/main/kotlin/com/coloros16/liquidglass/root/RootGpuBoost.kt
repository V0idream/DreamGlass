package com.coloros16.liquidglass.root

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import com.coloros16.liquidglass.config.Prefs
import com.coloros16.liquidglass.diagnostics.RuntimeStore
import com.coloros16.liquidglass.hook.RuntimeWorkPolicy
import com.coloros16.liquidglass.log.Lg
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** SystemUI requests a bounded lease. Only the DreamGlass app invokes its own authorized su. */
internal object RootGpuBoost {
    const val CALL = "capture-gpu-boost"
    private const val DEADLINE = "deadline"
    private const val PEAK = "peak"
    private const val LEASE_MS = 410L
    private val lane by lazy { RuntimeWorkPolicy.executor("DreamGlass-root-gpu") }
    private val busy = AtomicBoolean()
    private var retryAt = 0L
    // Only the app-side serial executor touches the root process and its pipe.
    private var lease: Process? = null
    private var lastDeadline = 0L

    fun enabled(context: Context): Boolean =
        RuntimeStore.local(context).getBoolean(Prefs.KEY_BG_LOW_LATENCY_ROOT_BOOST, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        RuntimeStore.local(context).edit().putBoolean(Prefs.KEY_BG_LOW_LATENCY_ROOT_BOOST, enabled).apply()
    }

    fun request(context: Context, peak: Boolean, active: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + LEASE_MS
        submit {
            if (SystemClock.elapsedRealtime() < deadline && active()) {
                val data = Bundle().apply {
                    putLong(DEADLINE, deadline)
                    putBoolean(PEAK, peak)
                }
                context.contentResolver.call(RuntimeStore.URI, CALL, null, data)
            }
        }
    }

    @Synchronized fun accept(context: Context, extras: Bundle?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val deadline = extras?.getLong(DEADLINE, 0L) ?: return false
        val phase = if (extras.getBoolean(PEAK, false)) "peak" else "sustain"
        if (deadline <= now || deadline > now + LEASE_MS || now < retryAt || !enabled(context)) return false
        return submit {
            if (SystemClock.elapsedRealtime() >= deadline || !enabled(context)) return@submit
            renewLease(context, deadline, phase)
        }
    }

    private fun submit(action: () -> Unit): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        return try {
            lane.execute {
                try {
                    RuntimeWorkPolicy.guarded({ Lg.w("DreamGlass-root-gpu", "GPU boost request failed", it) }, action)
                } finally {
                    busy.set(false)
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            busy.set(false)
            false
        }
    }

    private fun backOff() {
        synchronized(this) { retryAt = SystemClock.elapsedRealtime() + 15_000L }
    }

    private fun renewLease(context: Context, deadline: Long, phase: String) {
        val existing = lease
        if (existing != null) {
            if (existing.isAlive && SystemClock.elapsedRealtime() < lastDeadline) {
                val sent = runCatching {
                    existing.outputStream.write("$phase $deadline\n".toByteArray(Charsets.US_ASCII))
                    existing.outputStream.flush()
                }.isSuccess
                if (sent) {
                    lastDeadline = deadline
                    return
                }
            }
            runCatching { existing.outputStream.close() }
            lease = null
            if (existing.isAlive) {
                // A normal lease restores on EOF. A stuck root manager can be terminated.
                existing.destroy()
            } else {
                val status = existing.exitValue()
                if (status != 0 && status != 22 && status != 24) {
                    backOff()
                    Lg.w("DreamGlass-root-gpu", "Root performance lease unavailable (status=$status)")
                    return
                }
            }
        }
        if (!RootGrant.canTryAutomatically(context)) {
            backOff()
            return
        }
        if (SystemClock.elapsedRealtime() >= deadline) return
        val script = context.assets.open("root_gpu_burst.sh").bufferedReader().use { it.readText() }
            .replace("\r\n", "\n")
        // The command accepts a validated deadline and one of two fixed modes.
        val command = "exec >/dev/null 2>&1\nset -- $deadline $phase\n$script"
        lease = ProcessBuilder("su", "-c", command).start()
        lastDeadline = deadline
    }
}
