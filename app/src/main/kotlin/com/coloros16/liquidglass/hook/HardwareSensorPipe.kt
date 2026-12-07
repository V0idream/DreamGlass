package com.coloros16.liquidglass.hook

import android.content.Context
import android.os.SystemClock
import java.io.ByteArrayOutputStream

/** One reusable read-only shell. Owned by the sampling worker. */
internal class HardwareSensorPipe(private val root: Boolean) {
    private var child: Process? = null
    private var script: String? = null
    private var retryAt = 0L
    private var retryDelay = 750L

    fun read(moduleContext: Context): String? {
        if (SystemClock.elapsedRealtime() < retryAt) return null
        return runCatching {
            val process = child?.takeIf { it.isAlive } ?: launch(moduleContext)
            process.outputStream.write("sample\n".toByteArray(Charsets.US_ASCII))
            process.outputStream.flush()
            val reply = readReply(process) ?: error("Hardware sensor reply timed out")
            retryDelay = 750L
            reply
        }.getOrElse {
            stopChild()
            retryAt = SystemClock.elapsedRealtime() + retryDelay
            retryDelay = (retryDelay * 2).coerceAtMost(4_000L)
            null
        }
    }

    private fun launch(context: Context): Process {
        val command = script ?: context.assets.open("status_bar_hardware.sh")
            .bufferedReader().use { it.readText() }.replace("\r\n", "\n").also { script = it }
        val executable = if (root) "su" else "/system/bin/sh"
        return ProcessBuilder(executable, "-c", command).redirectErrorStream(true).start().also { child = it }
    }

    private fun readReply(process: Process): String? {
        val output = ByteArrayOutputStream()
        val input = process.inputStream
        val chunk = ByteArray(512)
        val deadline = SystemClock.elapsedRealtime() + 700L
        var lineStart = 0
        var endMatch = 0
        val end = "end\n".toByteArray(Charsets.US_ASCII)
        while (SystemClock.elapsedRealtime() < deadline && output.size() < 3072) {
            val available = input.available()
            if (available == 0) {
                if (!process.isAlive) return null
                SystemClock.sleep(10)
                continue
            }
            val count = input.read(chunk, 0, minOf(chunk.size, available))
            if (count <= 0) return null
            for (i in 0 until count) {
                val byte = chunk[i]
                if (endMatch >= 0) endMatch = if (byte == end[endMatch]) endMatch + 1 else -1
                if (endMatch == end.size) {
                    return String(output.toByteArray(), 0, lineStart, Charsets.US_ASCII)
                }
                output.write(byte.toInt())
                if (byte == '\n'.code.toByte()) {
                    lineStart = output.size()
                    endMatch = 0
                }
            }
        }
        return null
    }

    fun close() {
        stopChild()
        retryAt = 0L
        retryDelay = 750L
    }

    private fun stopChild() {
        child?.let {
            runCatching { it.outputStream.close() }
            if (it.isAlive) it.destroy()
        }
        child = null
    }
}
