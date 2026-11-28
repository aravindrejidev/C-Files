package com.glassfm.files.fs

import android.net.Uri
import java.io.File

/**
 * Where a folder or file lives.
 *
 * * [Fs]  – a normal path (internal storage, or a USB/SD volume mounted under /storage when the
 *           app has All-files access). Handled by the Rust engine directly.
 * * [Saf] – a document inside a Storage Access Framework tree (USB OTG on older Android, or any
 *           volume the user granted through the system picker). The engine receives raw file
 *           descriptors for these.
 */
sealed interface Location {
    /** Stable identity, used for selection and equality checks. */
    val key: String

    /** Human readable name of this folder/file. */
    val displayName: String

    data class Fs(val path: String) : Location {
        override val key: String get() = path
        override val displayName: String
            get() = File(path).name.ifEmpty { path }
    }

    data class Saf(
        val treeUri: Uri,
        val docId: String,
        val name: String
    ) : Location {
        override val key: String get() = "$treeUri|$docId"
        override val displayName: String get() = name
    }
}

data class FileEntry(
    val name: String,
    val isDir: Boolean,
    val isHidden: Boolean,
    val isSymlink: Boolean,
    val size: Long,
    val modifiedMs: Long,
    val location: Location
) {
    val key: String get() = location.key
    val extension: String
        get() = if (isDir) "" else name.substringAfterLast('.', "").lowercase()
}
