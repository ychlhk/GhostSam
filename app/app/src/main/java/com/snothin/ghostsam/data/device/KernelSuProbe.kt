package com.snothin.ghostsam.data.device

import android.content.Context
import android.util.Log
import java.io.File
import com.snothin.ghostsam.data.channel.ExploitChannel
import com.snothin.ghostsam.data.channel.SuController
import com.snothin.ghostsam.data.manager.RootManagers
import com.snothin.ghostsam.data.prefs.ExploitPrefs

/** Root-manager probe. Every KernelSU-family fork registers the `kernelsu` module while APatch's
 *  KernelPatch registers `kernelpatch`, so the probes accept either; which manager is present is
 *  resolved by [RootManagers] (the daemon comes from that manager's APK).
 *
 *  A Shizuku grant != root; on Samsung file probes alone are unreliable (/sys/module hidden, app
 *  uid cannot read /proc/modules) - prefer the channel probe once ready. */
object KernelSuProbe {

    /** Module names a late-loaded manager can register. */
    private val MODULES = listOf("kernelsu", "kernelpatch")

    private const val MODULE_GREP = "grep -qE '^(kernelsu|kernelpatch) ' /proc/modules 2>/dev/null"

    private const val LOG_TAG = "GhostSam"

    private const val MODULE_PROBE_TTL_MS = 5_000L

    @Volatile
    private var moduleProbeValue: Boolean = false

    @Volatile
    private var moduleProbeAt: Long = 0L

    /** Manager packages, installed first then the catalog (used by the "open manager" action). */
    fun managerPackageCandidates(context: Context): List<String> = RootManagers.candidates(context)

    fun preferredManagerPackage(context: Context): String {
        val candidates = managerPackageCandidates(context)
        return candidates.firstOrNull { launchIntentVisible(context, it) } ?: candidates.first()
    }

    /** Rooted but su denied: rooted = this-boot receipt or module fallback; denied = SuController.isAvailable
     *  false. A no-ksu session has no su by design (unless upgraded - then expect a pending grant). */
    fun isRootedWithSuDenied(context: Context): Boolean {
        if (SuController.isAvailable()) return false
        if (ExploitPrefs.receiptMode(context) == "noksu" && !ExploitPrefs.isKsudUpgraded(context)) return false
        val token = ExploitPrefs.currentBootToken()
        return (token != null && ExploitPrefs.isReceiptVerified(context, token)) || isActive()
    }

    fun isManagerInstalled(context: Context): Boolean = RootManagers.installed(context).isNotEmpty()

    /** Re-scan the package list first (the manager may have been installed since the last scan). */
    fun probeManagerInstalled(context: Context): Boolean {
        RootManagers.invalidate()
        return isManagerInstalled(context)
    }

    fun isActive(): Boolean =
        MODULES.any { File("/sys/module/$it").exists() } || loadedModule() != null

    /** Module name currently loaded (`kernelsu` / `kernelpatch`), null when none is readable. */
    fun loadedModule(): String? = runCatching {
        File("/proc/modules").readText().lineSequence().firstNotNullOfOrNull { line ->
            MODULES.firstOrNull { line.startsWith("$it ") }
        }
    }.getOrNull()

    fun isActiveViaShizuku(): Boolean = runCatching {
        val process = ExploitChannel.exec(
            arrayOf("sh", "-c", "$MODULE_GREP && su -c id"),
        )
        val output = readProcessBounded(process)
        process.waitFor() == 0 && output.contains("uid=0")
    }.getOrDefault(false)

    fun isModuleLoadedViaChannel(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (moduleProbeAt != 0L && now - moduleProbeAt < MODULE_PROBE_TTL_MS) return moduleProbeValue
        val result = runCatching {
            val process = ExploitChannel.exec(
                arrayOf("sh", "-c", "$MODULE_GREP && echo LOADED"),
            )
            val output = readProcessBounded(process)
            process.waitFor()
            output.contains("LOADED")
        }.getOrDefault(false)
        moduleProbeValue = result
        moduleProbeAt = now
        return result
    }

    private fun readProcessBounded(process: Process, timeoutMs: Long = 5_000): String {
        val holder = arrayOf("")
        val reader = Thread {
            runCatching { holder[0] = process.inputStream.bufferedReader().use { it.readText() } }
        }.apply { isDaemon = true }
        reader.start()
        reader.join(timeoutMs)
        if (reader.isAlive) runCatching { process.destroy() }
        return holder[0]
    }

    enum class SuAuthState { Rooted, Denied, Unavailable }

    private const val SU_AUTH_NO_MODULE = "NO_MODULE"

    private const val SU_AUTH_NO_SU = "NO_SU"

    /** `su` locations differ per manager (APatch: /data/adb/ap/bin, KernelSU: /data/adb/ksu/bin,
     *  both usually also symlinked into /system/bin); try them in order, then PATH. */
    private val SU_PICK =
        "SU=; for p in /system/bin/su /data/adb/ksu/bin/su /data/adb/ap/bin/su; do " +
            "[ -x \"${'$'}p\" ] && { SU=\"${'$'}p\"; break; }; done; " +
            "[ -n \"${'$'}SU\" ] || SU=\"${'$'}(command -v su 2>/dev/null)\"; "

    private val SU_AUTH_PROBE =
        "if ! $MODULE_GREP; then echo $SU_AUTH_NO_MODULE; " +
            "else $SU_PICK" +
            "if [ -n \"${'$'}SU\" ]; then \"${'$'}SU\" -c id; else echo $SU_AUTH_NO_SU; fi; fi"

    // Module check comes first: after a reboot su binaries may linger while the module is gone;
    // that is "needs re-exploit", NOT "not granted".
    fun suAuthState(): SuAuthState = runCatching {
        val process = ExploitChannel.exec(arrayOf("sh", "-c", SU_AUTH_PROBE))
        val output = readProcessBounded(process)
        process.waitFor()
        when {
            output.contains(SU_AUTH_NO_MODULE) -> SuAuthState.Unavailable
            output.contains("uid=0") -> SuAuthState.Rooted
            output.contains(SU_AUTH_NO_SU) -> {
                Log.i(LOG_TAG, "su probe: module up, no su binary (manager not installed properly)")
                SuAuthState.Denied
            }
            output.isNotBlank() -> SuAuthState.Denied
            else -> SuAuthState.Unavailable
        }
    }.getOrDefault(SuAuthState.Unavailable)

    private fun launchIntentVisible(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getLaunchIntentForPackage(pkg) != null
    }.getOrDefault(false)
}
