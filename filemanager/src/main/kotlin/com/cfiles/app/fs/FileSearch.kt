package com.cfiles.app.fs

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Name search for normal (non-SAF) storage: a breadth-first walk that publishes results in small batches,
 * so the list fills while the walk is still running. Cancel the calling coroutine to stop it.
 */
object FileSearch {
    const val LIMIT = 300

    /**
     * @param onBatch called on the main thread with *all* matches found so far; `done` is true for the last call.
     * @return true when the walk stopped early because [LIMIT] matches were found.
     */
    suspend fun run(
        roots: List<File>,
        query: String,
        showHidden: Boolean,
        onBatch: (found: List<FileEntry>, done: Boolean) -> Unit
    ): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        val found = ArrayList<FileEntry>()
        var capped = false
        var lastPublish = SystemClock.uptimeMillis()
        var published = 0

        withContext(Dispatchers.IO) {
            val queue = ArrayDeque<File>()
            roots.forEach { queue.addLast(it) }
            while (queue.isNotEmpty() && !capped) {
                ensureActive()
                val dir = queue.removeFirst()
                val children = try {
                    dir.listFiles()
                } catch (_: SecurityException) {
                    null
                } ?: continue
                for (f in children) {
                    val name = f.name
                    if (!showHidden && name.startsWith(".")) continue
                    val isDir = f.isDirectory
                    if (name.lowercase().contains(q)) {
                        found.add(
                            FileEntry(
                                name = name,
                                isDir = isDir,
                                isHidden = name.startsWith("."),
                                isSymlink = false,
                                size = if (isDir) 0L else f.length(),
                                modifiedMs = f.lastModified(),
                                location = Location.Fs(f.path)
                            )
                        )
                        if (found.size >= LIMIT) {
                            capped = true
                            break
                        }
                    }
                    if (isDir && !isLink(f)) queue.addLast(f)
                }
                val now = SystemClock.uptimeMillis()
                if (found.size > published && now - lastPublish > 250) {
                    published = found.size
                    lastPublish = now
                    val snapshot = found.toList()
                    withContext(Dispatchers.Main) { onBatch(snapshot, false) }
                }
            }
        }
        onBatch(found.toList(), true)
        return capped
    }

    /** Symbolic links to folders are not followed (they could loop). */
    private fun isLink(f: File): Boolean = try {
        f.canonicalPath != f.absolutePath
    } catch (_: IOException) {
        true
    }
}
