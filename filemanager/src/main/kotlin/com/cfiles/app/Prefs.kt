package com.cfiles.app

import android.content.Context
import com.cfiles.app.core.ConflictPolicy
import com.cfiles.app.core.NativeCore
import com.cfiles.app.core.SortKey

/** Tiny SharedPreferences wrapper. Changing a transfer option re-configures the Rust engine. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("cfiles_prefs", Context.MODE_PRIVATE)

    var chunkMiB: Int
        get() = sp.getInt("chunk_mib", 4)
        set(v) = sp.edit().putInt("chunk_mib", v).apply()

    var verify: Boolean
        get() = sp.getBoolean("verify", true)
        set(v) = sp.edit().putBoolean("verify", v).apply()

    var conflict: ConflictPolicy
        get() = ConflictPolicy.entries.firstOrNull { it.id == sp.getInt("conflict", 2) } ?: ConflictPolicy.KeepBoth
        set(v) = sp.edit().putInt("conflict", v.id).apply()

    var showHidden: Boolean
        get() = sp.getBoolean("show_hidden", false)
        set(v) = sp.edit().putBoolean("show_hidden", v).apply()

    var sort: SortKey
        get() = SortKey.entries.firstOrNull { it.id == sp.getInt("sort", 0) } ?: SortKey.Name
        set(v) = sp.edit().putInt("sort", v.id).apply()

    var ascending: Boolean
        get() = sp.getBoolean("ascending", true)
        set(v) = sp.edit().putBoolean("ascending", v).apply()

    var foldersFirst: Boolean
        get() = sp.getBoolean("folders_first", true)
        set(v) = sp.edit().putBoolean("folders_first", v).apply()

    /** Tighter file rows (more items on screen). */
    var compactRows: Boolean
        get() = sp.getBoolean("compact_rows", false)
        set(v) = sp.edit().putBoolean("compact_rows", v).apply()

    /** Liquid Glass quality (GlassMode id). -1 = never chosen: the UI picks a default for the device. */
    var glassModeId: Int
        get() = sp.getInt("glass_mode", -1)
        set(v) = sp.edit().putInt("glass_mode", v).apply()

    var askedNotifications: Boolean
        get() = sp.getBoolean("asked_notifications", false)
        set(v) = sp.edit().putBoolean("asked_notifications", v).apply()

    /** Pushes the transfer tunables to the Rust engine (new jobs use them). */
    fun applyToEngine() {
        if (!NativeCore.isAvailable) return
        try {
            NativeCore.nativeConfigure(
                chunkKiB = chunkMiB * 1024,
                syncEveryMiB = maxOf(32, chunkMiB),
                verify = verify,
                maxRetries = 12,
                progressMs = 100,
                fastRename = true
            )
        } catch (_: Throwable) {
        }
    }
}
