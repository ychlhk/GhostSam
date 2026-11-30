package com.snothin.ghostsam.data.manager

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import com.snothin.ghostsam.R
import com.snothin.ghostsam.data.device.DeviceMatcher
import com.snothin.ghostsam.data.device.DeviceSnapshot
import com.snothin.ghostsam.data.prefs.KsudVariant
import com.snothin.ghostsam.data.prefs.SettingsPrefs
import java.io.File

/**
 * Root-manager discovery, ported from ghostlock's manager scanner.
 *
 * Every KernelSU-family manager (KernelSU, KernelSU-Next, SukiSU Ultra, ReSukiSU, BakaSU, KowSU)
 * and APatch ship their own userspace daemon inside the APK: `lib/arm64/libksud.so` / `libapd.so`.
 * That daemon carries the matching kernel module (kernelsu.ko / kernelpatch.ko) for every KMI, so
 * `ksud|apd late-load` always matches the installed manager's uapi version, manager package/signature
 * and module name. GhostSam therefore prefers the installed manager's daemon and only falls back to
 * its bundled ksud assets (the KernelSU / KernelSU-Next builds under `payloads/ksud/`).
 *
 * Selection order:
 *  1. `SettingsPrefs.managerPackage` = package name -> that manager (if still installed),
 *  2. `SettingsPrefs.managerPackage` = [BUNDLED] -> never use an installed manager,
 *  3. otherwise auto: first installed catalog entry with a daemon, then any installed entry, then
 *     the first manager found by scanning.
 */
object RootManagers {

    /** Marker for `SettingsPrefs.managerPackage`: use the bundled ksud, ignore installed managers. */
    const val BUNDLED = "bundled"

    /** Catalog, in preference order. Pre-release packages precede their stable counterpart so a
     *  user running the `-pr` build is not matched to the stable app of the same family. */
    val BUILTIN: List<RootManager> = listOf(
        RootManager("me.weishu.kernelsu.pr", "KernelSU (pre-release)", RootManagerKind.KernelSU, true),
        RootManager("me.weishu.kernelsu", "KernelSU", RootManagerKind.KernelSU, true),
        RootManager("com.rifsxd.ksunext", "KernelSU-Next", RootManagerKind.KernelSU, true),
        RootManager("com.sukisu.ultra.pr", "SukiSU Ultra (pre-release)", RootManagerKind.KernelSU, true),
        RootManager("com.sukisu.ultra", "SukiSU Ultra", RootManagerKind.KernelSU, true),
        RootManager("com.resukisu.resukisu", "ReSukiSU", RootManagerKind.KernelSU, true),
        RootManager("org.bakasu.bakasu", "BakaSU", RootManagerKind.KernelSU, true),
        RootManager("com.kowx712.supermanager", "KowSU", RootManagerKind.KernelSU, true),
        RootManager("me.bmax.apatch", "APatch", RootManagerKind.APatch, true),
    )

    /** Names the daemon binary takes inside a manager APK (native library slot, not JNI). */
    private val DAEMON_LIBS = listOf("libksud.so", "libapd.so")

    private const val SCAN_TTL_MS = 30_000L

    private val lock = Any()

    @Volatile
    private var scannedAt = 0L

    @Volatile
    private var installedCache: List<RootManager> = emptyList()

    @Volatile
    private var daemonCache: Map<String, File> = emptyMap()

    /** Force the next [installed]/[selected] to re-scan (resume, after the user installs a manager). */
    fun invalidate() {
        scannedAt = 0L
    }

    fun installed(context: Context): List<RootManager> {
        scan(context)
        return installedCache
    }

    /** Resolved manager (manual pick or auto). `null` means "bundled ksud fallback". */
    fun selected(context: Context): RootManager? {
        val pref = SettingsPrefs.managerPackage(context)
        if (pref == BUNDLED) return null
        // Auto mode: a series may pin the bundled ksud (its manager daemon/ko is known to misbehave
        // on that platform). An explicit manager pick still wins.
        if (pref.isEmpty() && prefersBundled(context)) return null
        scan(context)
        if (pref.isNotEmpty()) {
            installedCache.firstOrNull { it.packageName == pref }?.let { return it }
            // The pinned manager is gone: fall back to auto instead of failing the run.
        }
        return installedCache.firstOrNull { daemonCache.containsKey(it.packageName) }
            ?: installedCache.firstOrNull()
    }

    /** The selected manager plus the daemon binary taken from its APK native lib dir. */
    fun daemonFor(context: Context): RootManagerDaemon? {
        scan(context)
        val manager = selected(context) ?: return null
        val binary = daemonCache[manager.packageName]
            ?: daemonFile(context.packageManager, manager.packageName)
            ?: return null
        return RootManagerDaemon(manager, binary)
    }

    fun daemonFile(context: Context, packageName: String): File? =
        daemonFile(context.packageManager, packageName)

    /** True when the matched series asks for the bundled ksud in auto mode. */
    private fun prefersBundled(context: Context): Boolean = runCatching {
        DeviceMatcher.match(DeviceSnapshot.current()).series?.preferBundledKsud == true
    }.getOrDefault(false)

    /** `--package-name` for the late-load argv: the manager owning the ko, or the bundled fork. */
    fun lateLoadPackage(context: Context): String =
        daemonFor(context)?.manager?.packageName ?: bundledPackage(context)

    /** Package name of the bundled ksud fork selected as fallback. */
    fun bundledPackage(context: Context): String =
        when (SettingsPrefs.effectiveKsudVariant(context)) {
            KsudVariant.Next -> "com.rifsxd.ksunext"
            KsudVariant.Default -> "me.weishu.kernelsu"
        }

    fun moduleName(context: Context): String =
        selected(context)?.kind?.moduleName ?: RootManagerKind.KernelSU.moduleName

    /** Manager package candidates for UI / error messages: installed first, catalog as fallback. */
    fun candidates(context: Context): List<String> {
        val installed = installed(context).map { it.packageName }
        return installed.ifEmpty { BUILTIN.map { it.packageName } }
    }

    /** Human-readable manager name for status cards and logs ("KernelSU" when nothing is installed
     *  and the bundled fallback would be used). */
    fun label(context: Context): String =
        daemonFor(context)?.manager?.label
            ?: selected(context)?.label
            ?: when (SettingsPrefs.effectiveKsudVariant(context)) {
                KsudVariant.Next -> "KernelSU-Next"
                KsudVariant.Default -> "KernelSU"
            }

    /** `package · daemon` detail line for settings/logs. */
    fun detail(context: Context): String {
        val daemon = daemonFor(context)
        if (daemon != null) {
            return "${daemon.manager.packageName} · ${daemon.binary.name} (${daemon.moduleName})"
        }
        val manager = selected(context)
        if (manager != null) {
            return "${manager.packageName} · ${context.getString(R.string.settings_manager_no_daemon)}"
        }
        return context.getString(R.string.settings_manager_bundled)
    }

    fun hasDaemon(context: Context): Boolean = daemonFor(context) != null

    private fun scan(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (scannedAt != 0L && now - scannedAt < SCAN_TTL_MS) return
        synchronized(lock) {
            val started = SystemClock.elapsedRealtime()
            if (scannedAt != 0L && started - scannedAt < SCAN_TTL_MS) return
            val pm = context.packageManager
            val builtin = BUILTIN.filter { isInstalled(pm, it.packageName) }
            val daemons = LinkedHashMap<String, File>()
            for (manager in builtin) {
                daemonFile(pm, manager.packageName)?.let { daemons[manager.packageName] = it }
            }
            // The launcher scan is the fallback for renamed/spoofed builds: only pay for it when no
            // catalog manager ships a daemon (the common case stays ~9 cheap getApplicationInfo calls,
            // so this can also run from composition without a visible hitch).
            val discovered = if (daemons.isEmpty()) {
                val known = builtin.map { it.packageName }.toSet() + context.packageName
                discoverDaemonApps(pm, known)
            } else {
                emptyList()
            }
            for (manager in discovered) {
                daemonFile(pm, manager.packageName)?.let { daemons[manager.packageName] = it }
            }
            // Managers that actually ship a daemon come first: those can late-load anything.
            installedCache = (builtin.sortedByDescending { daemons.containsKey(it.packageName) } + discovered)
                .distinctBy { it.packageName }
            daemonCache = daemons
            scannedAt = SystemClock.elapsedRealtime()
        }
    }

    /** Apps outside the catalog that still ship `libksud.so` / `libapd.so` (renamed or spoofed builds). */
    private fun discoverDaemonApps(pm: PackageManager, skip: Set<String>): List<RootManager> =
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .asSequence()
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it !in skip }
                .mapNotNull { pkg ->
                    val file = daemonFile(pm, pkg) ?: return@mapNotNull null
                    val kind = if (file.name == "libapd.so") {
                        RootManagerKind.APatch
                    } else {
                        RootManagerKind.KernelSU
                    }
                    RootManager(pkg, appLabel(pm, pkg), kind, builtin = false)
                }
                .toList()
        }.getOrDefault(emptyList())

    private fun daemonFile(pm: PackageManager, packageName: String): File? = runCatching {
        val info = pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        val dir = info.nativeLibraryDir
        if (dir.isNullOrBlank()) return@runCatching null
        DAEMON_LIBS.firstNotNullOfOrNull { name ->
            File(dir, name).takeIf { it.isFile && it.canRead() }
        }
    }.getOrNull()

    private fun isInstalled(pm: PackageManager, packageName: String): Boolean =
        runCatching {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        }.isSuccess

    private fun appLabel(pm: PackageManager, packageName: String): String = runCatching {
        pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            .loadLabel(pm)
            .toString()
    }.getOrDefault(packageName)
}
