package com.glassfm.files.core

import android.content.Context
import java.io.File

/**
 * Callbacks invoked from Rust worker threads (never the main thread).
 *
 * The JNI signatures are fixed in rust-core/src/jni_bridge.rs – change both sides together.
 */
interface HostCallbacks {
    fun onProgress(
        jobId: Long,
        phase: Int,
        bytesDone: Long,
        bytesTotal: Long,
        verifiedBytes: Long,
        filesDone: Int,
        filesTotal: Int,
        failedFiles: Int,
        speedBps: Long,
        currentName: String
    )

    fun onState(jobId: Long, state: Int, code: Int, a: Int, b: Int, message: String)

    fun onTaskFailed(jobId: Long, name: String, code: Int, message: String)

    /** Return a *detached* file descriptor (ParcelFileDescriptor.detachFd()) or -1. */
    fun openFd(uri: String, mode: Int): Int

    fun deleteUri(uri: String): Boolean
}

/**
 * Thin JNI facade over libfm_core.so (Rust). Heavy lifting – listing, sorting, chunked copy,
 * BLAKE3 verification, journal, queue – happens in Rust.
 *
 * NOTE: the JNI symbols in Rust are named after this class:
 * `Java_com_glassfm_files_core_NativeCore_<method>`.
 */
object NativeCore {
    @Volatile
    private var initialized = false

    @Volatile
    var loadError: Throwable? = null
        private set

    init {
        try {
            System.loadLibrary("fm_core")
        } catch (t: Throwable) {
            loadError = t
        }
    }

    val isAvailable: Boolean get() = loadError == null

    @Synchronized
    fun ensureInit(context: Context, callbacks: HostCallbacks): Boolean {
        if (initialized) return true
        if (!isAvailable) return false
        val dir = File(context.filesDir, "transfer-journal")
        dir.mkdirs()
        initialized = nativeInit(dir.absolutePath, callbacks, 1)
        return initialized
    }

    @JvmStatic
    external fun nativeInit(journalDir: String, callbacks: HostCallbacks, maxParallel: Int): Boolean

    @JvmStatic
    external fun nativeConfigure(
        chunkKiB: Int,
        syncEveryMiB: Int,
        verify: Boolean,
        maxRetries: Int,
        progressMs: Int,
        fastRename: Boolean
    )

    @JvmStatic
    external fun nativeVersion(): String?

    /** Packed listing, see [DirectoryListing.decode]. Throws IOException on failure. */
    @JvmStatic
    external fun nativeListDir(
        path: String,
        sortKey: Int,
        ascending: Boolean,
        foldersFirst: Boolean,
        showHidden: Boolean
    ): ByteArray?

    @JvmStatic
    external fun nativeSubmitPaths(
        kind: Int,
        sources: Array<String>,
        destDir: String,
        conflict: Int
    ): Long

    @JvmStatic
    external fun nativeSubmitTasks(
        kind: Int,
        srcs: Array<String>,
        dsts: Array<String>,
        names: Array<String>,
        sizes: LongArray,
        cleanup: IntArray,
        conflict: Int
    ): Long

    @JvmStatic
    external fun nativePause(jobId: Long)

    @JvmStatic
    external fun nativeResume(jobId: Long)

    @JvmStatic
    external fun nativeCancel(jobId: Long)

    /** A storage volume (re)appeared: resume jobs that were parked because it vanished. */
    @JvmStatic
    external fun nativeResumeDisconnected()

    /** Loads journals of interrupted jobs; they come back as Paused(Recovered). */
    @JvmStatic
    external fun nativeRecover(): LongArray?

    /** BLAKE3 hex digest of a file. Throws IOException on failure. */
    @JvmStatic
    external fun nativeHashFile(path: String): String?

    @JvmStatic
    external fun nativeShutdown()
}
