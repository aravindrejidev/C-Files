package com.glassfm.files.fs

import android.content.Context
import com.glassfm.files.core.DirectoryListing
import com.glassfm.files.core.NativeCore
import com.glassfm.files.core.SortKey
import java.io.File
import java.io.IOException

class ListOptions(
    val sort: SortKey = SortKey.Name,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true,
    val showHidden: Boolean = false
)

class OpResult(val ok: Int, val failed: Int, val error: String? = null)

/**
 * Browsing and small edit operations for both location types. All functions block: call them
 * from Dispatchers.IO. (Copy / move run in the Rust engine, not here.)
 */
class FileBackend(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    fun list(loc: Location, o: ListOptions): List<FileEntry> = when (loc) {
        is Location.Fs -> listFs(loc, o)
        is Location.Saf -> listSaf(loc, o)
    }

    /** Unsorted children, including hidden ones (used by the transfer planner). */
    fun children(loc: Location): List<FileEntry> =
        list(loc, ListOptions(showHidden = true, foldersFirst = false))

    private fun listFs(loc: Location.Fs, o: ListOptions): List<FileEntry> {
        if (!NativeCore.isAvailable) throw IOException("Native engine not loaded")
        val bytes = NativeCore.nativeListDir(
            loc.path, o.sort.id, o.ascending, o.foldersFirst, o.showHidden
        ) ?: throw IOException("Cannot read folder")
        return DirectoryListing.decode(bytes).map {
            FileEntry(
                name = it.name,
                isDir = it.isDir,
                isHidden = it.isHidden,
                isSymlink = it.isSymlink,
                size = it.size,
                modifiedMs = it.modifiedMs,
                location = Location.Fs(File(loc.path, it.name).path)
            )
        }
    }

    private fun listSaf(loc: Location.Saf, o: ListOptions): List<FileEntry> {
        val raw = SafOps.list(resolver, loc).let { l ->
            if (o.showHidden) l else l.filter { !it.isHidden }
        }
        return sortEntries(raw, o)
    }

    fun createFolder(parent: Location, name: String): String? {
        val clean = validateName(name) ?: return "Invalid name"
        return when (parent) {
            is Location.Fs -> {
                val f = File(parent.path, clean)
                when {
                    f.exists() -> "'$clean' already exists"
                    f.mkdir() -> null
                    else -> "Could not create folder (permission or storage problem)"
                }
            }

            is Location.Saf -> {
                if (SafOps.list(resolver, parent).any { it.name == clean }) {
                    "'$clean' already exists"
                } else if (SafOps.createFolder(resolver, parent, clean) != null) {
                    null
                } else {
                    "Could not create folder"
                }
            }
        }
    }

    fun rename(entry: FileEntry, newName: String): String? {
        val clean = validateName(newName) ?: return "Invalid name"
        if (clean == entry.name) return null
        return when (val loc = entry.location) {
            is Location.Fs -> {
                val src = File(loc.path)
                val dst = File(src.parentFile, clean)
                when {
                    dst.exists() -> "'$clean' already exists"
                    src.renameTo(dst) -> null
                    else -> "Rename failed"
                }
            }

            is Location.Saf ->
                if (SafOps.rename(resolver, loc, clean)) null else "Rename failed"
        }
    }

    fun delete(entries: List<FileEntry>): OpResult {
        var ok = 0
        var failed = 0
        for (e in entries) {
            val success = when (val loc = e.location) {
                is Location.Fs -> File(loc.path).let { f ->
                    if (f.isDirectory && !isSymlink(f)) f.deleteRecursively() else f.delete()
                }

                is Location.Saf -> SafOps.delete(resolver, loc)
            }
            if (success) ok++ else failed++
        }
        return OpResult(ok, failed, if (failed > 0) "$failed item(s) could not be deleted" else null)
    }

    /** After a Move: remove source folders that are now empty (children before parents). */
    fun removeEmptyDirs(dirs: List<Location>) {
        for (d in dirs) {
            try {
                when (d) {
                    is Location.Fs -> {
                        val f = File(d.path)
                        if (f.isDirectory && f.list().isNullOrEmpty()) f.delete()
                    }

                    is Location.Saf -> {
                        // Never delete a SAF folder that still has content: providers delete recursively.
                        if (SafOps.list(resolver, d).isEmpty()) SafOps.delete(resolver, d)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun isSymlink(f: File): Boolean =
        try {
            java.nio.file.Files.isSymbolicLink(f.toPath())
        } catch (_: Throwable) {
            false
        }

    companion object {
        fun validateName(raw: String): String? {
            val n = raw.trim()
            if (n.isEmpty() || n == "." || n == ".." || n.contains('/') || n.contains('\u0000')) return null
            return n
        }

        fun sortEntries(list: List<FileEntry>, o: ListOptions): List<FileEntry> {
            val cmpName = Comparator<FileEntry> { a, b -> naturalCompare(a.name, b.name) }
            var cmp: Comparator<FileEntry> = when (o.sort) {
                SortKey.Name -> cmpName
                SortKey.Size -> compareBy<FileEntry> { it.size }.then(cmpName)
                SortKey.Modified -> compareBy<FileEntry> { it.modifiedMs }.then(cmpName)
                SortKey.Type -> compareBy<FileEntry> { it.extension }.then(cmpName)
            }
            if (!o.ascending) cmp = cmp.reversed()
            return if (o.foldersFirst) {
                list.sortedWith(compareBy<FileEntry> { !it.isDir }.then(cmp))
            } else {
                list.sortedWith(cmp)
            }
        }

        /** Case-insensitive natural order ("file2" < "file10"). */
        fun naturalCompare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val x = a[i]
                val y = b[j]
                if (x.isDigit() && y.isDigit()) {
                    var ei = i
                    while (ei < a.length && a[ei].isDigit()) ei++
                    var ej = j
                    while (ej < b.length && b[ej].isDigit()) ej++
                    val na = a.substring(i, ei).trimStart('0')
                    val nb = b.substring(j, ej).trimStart('0')
                    if (na.length != nb.length) return na.length - nb.length
                    val c = na.compareTo(nb)
                    if (c != 0) return c
                    i = ei
                    j = ej
                } else {
                    val c = x.lowercaseChar().compareTo(y.lowercaseChar())
                    if (c != 0) return c
                    i++
                    j++
                }
            }
            return (a.length - i) - (b.length - j)
        }
    }
}
