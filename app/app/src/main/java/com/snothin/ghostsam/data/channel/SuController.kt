package com.snothin.ghostsam.data.channel

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** su (root) channel, parallel to Shizuku: a manager's su is independent of Shizuku;
 *  unified entry is [ShizukuController.execPrivileged].
 *
 *  The manager's su path differs per fork (APatch: /data/adb/ap/bin, KernelSU family:
 *  /data/adb/ksu/bin, both usually also symlinked into /system/bin), so every probe walks the
 *  candidate list instead of trusting PATH alone. */
object SuController {

    private val SU_CANDIDATES = listOf(
        "/system/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "su",
    )

    /** First existing candidate (absolute paths win over the PATH lookup). */
    private fun suBinary(): String =
        SU_CANDIDATES.firstOrNull { it == "su" || File(it).canExecute() } ?: "su"

    private const val CACHE_TTL_OK_MILLIS = Long.MAX_VALUE

    private const val CACHE_TTL_FAIL_MILLIS = 10_000L

    private const val PROBE_TIMEOUT_MILLIS = 10_000L

    private val probeLock = Any()

    @Volatile
    private var cachedAvailable: Boolean? = null

    @Volatile
    private var cachedAtMillis = 0L

    fun invalidateCache() {
        cachedAvailable = null
    }

    /** Is su available: `su -c id` answers uid=0; cached process-wide (success forever, failure 10s).
     *  IO THREADS ONLY (forks su and holds the single-flight lock; main thread = ANR). */
    fun isAvailable(): Boolean {
        val cached = cachedAvailable
        if (cached != null) {
            val ttl = if (cached) CACHE_TTL_OK_MILLIS else CACHE_TTL_FAIL_MILLIS
            if (SystemClock.elapsedRealtime() - cachedAtMillis < ttl) return cached
        }
        synchronized(probeLock) {
            val doubleCheck = cachedAvailable
            if (doubleCheck != null) {
                val ttl = if (doubleCheck) CACHE_TTL_OK_MILLIS else CACHE_TTL_FAIL_MILLIS
                if (SystemClock.elapsedRealtime() - cachedAtMillis < ttl) return doubleCheck
            }
            val result = runCatching {
                val process = Runtime.getRuntime().exec(arrayOf(suBinary(), "-c", "id"))
                val output = collectProcessOutput(process, timeoutMillis = PROBE_TIMEOUT_MILLIS)
                output.contains("uid=0")
            }.getOrDefault(false)
            cachedAvailable = result
            cachedAtMillis = SystemClock.elapsedRealtime()
            return result
        }
    }

    suspend fun execCommand(
        command: String,
        timeoutMillis: Long = 20_000,
    ): String = withContext(Dispatchers.IO) {
        try {
            val process = Runtime.getRuntime().exec(arrayOf(suBinary(), "-c", command))
            try {
                collectProcessOutput(process, timeoutMillis)
            } finally {
                if (process.isAlive) process.destroy()
            }
        } catch (error: Throwable) {
            channelError(error)
        }
    }

    fun spawnShell(): Process? = runCatching {
        Runtime.getRuntime().exec(arrayOf(suBinary()))
    }.getOrNull()
}
