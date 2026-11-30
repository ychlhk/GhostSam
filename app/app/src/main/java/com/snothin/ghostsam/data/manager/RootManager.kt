package com.snothin.ghostsam.data.manager

/**
 * Kernel-side implementations a late-loaded manager can provide. [moduleName] is what shows up in
 * `/proc/modules` (and usually `/sys/module/<name>`) after the late-load: APatch's KernelPatch
 * registers `kernelpatch`, every KernelSU family fork registers `kernelsu`.
 */
enum class RootManagerKind(val moduleName: String, val daemonName: String) {
    KernelSU("kernelsu", "ksud"),
    APatch("kernelpatch", "apd"),
}

/** One installable root manager. [builtin] marks the packaged catalog entries (vs. apps discovered
 *  by scanning the launcher set for `libksud.so` / `libapd.so`, which covers renamed builds). */
data class RootManager(
    val packageName: String,
    val label: String,
    val kind: RootManagerKind,
    val builtin: Boolean = false,
) {
    val isApatch: Boolean get() = kind == RootManagerKind.APatch
}

/** A manager plus the userspace daemon shipped inside its APK (`lib/arm64/libksud.so` / `libapd.so`). */
data class RootManagerDaemon(
    val manager: RootManager,
    val binary: java.io.File,
) {
    val moduleName: String get() = manager.kind.moduleName
}
