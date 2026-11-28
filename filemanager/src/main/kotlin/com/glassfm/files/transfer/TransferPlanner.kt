package com.glassfm.files.transfer

import android.content.Context
import com.glassfm.files.core.ConflictPolicy
import com.glassfm.files.core.NativeCore
import com.glassfm.files.core.TransferKind
import com.glassfm.files.fs.FileBackend
import com.glassfm.files.fs.FileEntry
import com.glassfm.files.fs.Location
import com.glassfm.files.fs.SafOps
import java.io.File

sealed interface PlanResult {
    data class Started(val jobId: Long) : PlanResult
    data class Rejected(val message: String) : PlanResult
}

/**
 * Turns "copy/move these items here" into an engine job.
 *
 *  * path -> path          : one call, Rust walks the folders itself (fastest).
 *  * anything with SAF     : Kotlin enumerates the tree (DocumentsContract), creates destination
 *                            folders/documents, and hands Rust explicit file tasks. Rust then opens
 *                            raw file descriptors through [TransferStore.openFd] on demand.
 *
 * Blocking: call from Dispatchers.IO.
 */
class TransferPlanner(
    context: Context,
    private val backend: FileBackend,
    private val store: TransferStore
) {
    private val resolver = context.applicationContext.contentResolver

    fun start(
        kind: TransferKind,
        sources: List<FileEntry>,
        dest: Location,
        policy: ConflictPolicy,
        verify: Boolean
    ): PlanResult {
        if (!NativeCore.isAvailable) return PlanResult.Rejected("Native engine not loaded")
        if (sources.isEmpty()) return PlanResult.Rejected("Nothing selected")

        for (s in sources) {
            if (s.isDir && isInside(dest, s.location)) {
                return PlanResult.Rejected("Cannot ${verb(kind)} a folder into itself")
            }
        }
        val title = buildTitle(kind, sources, dest)

        // ---- fast path: plain paths on both sides
        if (dest is Location.Fs && sources.all { it.location is Location.Fs }) {
            val paths = sources.map { (it.location as Location.Fs).path }.toTypedArray()
            val id = NativeCore.nativeSubmitPaths(kind.id, paths, dest.path, policy.id)
            if (id == 0L) return PlanResult.Rejected("Could not queue the transfer")
            store.registerMeta(id, title, kind, verify)
            return PlanResult.Started(id)
        }

        // ---- SAF involved: enumerate here
        val c = Collector()
        val destCache = HashMap<String, MutableSet<String>>()
        try {
            for (s in sources) collect(kind, s, dest, policy, c, destCache)
        } catch (e: Exception) {
            return PlanResult.Rejected("Could not read the folder structure: ${e.message ?: e.javaClass.simpleName}")
        }
        if (c.srcs.isEmpty()) {
            return if (c.skipped > 0) PlanResult.Rejected("Everything was skipped (already exists)")
            else PlanResult.Rejected("Nothing to transfer")
        }
        val id = NativeCore.nativeSubmitTasks(
            kind.id,
            c.srcs.toTypedArray(),
            c.dsts.toTypedArray(),
            c.names.toTypedArray(),
            c.sizes.toLongArray(),
            c.cleanup.toIntArray(),
            policy.id
        )
        if (id == 0L) return PlanResult.Rejected("Could not queue the transfer")
        store.registerMeta(id, title, kind, verify)
        if (kind == TransferKind.Move) store.registerMoveCleanup(id, c.srcDirs)
        return PlanResult.Started(id)
    }

    private class Collector {
        val srcs = ArrayList<String>()
        val dsts = ArrayList<String>()
        val names = ArrayList<String>()
        val sizes = ArrayList<Long>()
        val cleanup = ArrayList<Int>()
        val srcDirs = ArrayList<Location>()
        var skipped = 0
    }

    private fun collect(
        kind: TransferKind,
        entry: FileEntry,
        destDir: Location,
        policy: ConflictPolicy,
        c: Collector,
        cache: HashMap<String, MutableSet<String>>
    ) {
        if (!entry.isDir) {
            addFile(entry, destDir, policy, c, cache)
            return
        }
        val childDest = ensureDir(destDir, entry.name, cache)
            ?: throw IllegalStateException("Cannot create folder '${entry.name}' at the destination")
        for (child in backend.children(entry.location)) {
            if (child.isSymlink) {
                c.skipped++
                continue
            }
            collect(kind, child, childDest, policy, c, cache)
        }
        // children first, parents later: the order the cleanup needs
        if (kind == TransferKind.Move) c.srcDirs.add(entry.location)
    }

    private fun sourceEndpoint(loc: Location): String = when (loc) {
        is Location.Fs -> loc.path
        is Location.Saf -> SafOps.docUri(loc.treeUri, loc.docId).toString()
    }

    private fun addFile(
        entry: FileEntry,
        destDir: Location,
        policy: ConflictPolicy,
        c: Collector,
        cache: HashMap<String, MutableSet<String>>
    ) {
        val src = sourceEndpoint(entry.location)
        when (destDir) {
            is Location.Fs -> {
                // Rust applies the conflict policy for path destinations.
                c.srcs.add(src)
                c.dsts.add(File(destDir.path, entry.name).path)
                c.names.add(entry.name)
                c.sizes.add(entry.size)
                c.cleanup.add(0)
            }

            is Location.Saf -> {
                val names = cache.getOrPut(destDir.key) {
                    SafOps.list(resolver, destDir).map { it.name }.toMutableSet()
                }
                var targetName = entry.name
                var existingUri: String? = null
                if (names.contains(entry.name)) {
                    when (policy) {
                        ConflictPolicy.Skip -> {
                            c.skipped++
                            return
                        }

                        ConflictPolicy.Replace -> {
                            val existing = SafOps.list(resolver, destDir)
                                .firstOrNull { it.name == entry.name && !it.isDir }
                            if (existing != null) {
                                existingUri = sourceEndpoint(existing.location)
                            } else {
                                targetName = uniqueName(entry.name, names)
                            }
                        }

                        ConflictPolicy.KeepBoth -> targetName = uniqueName(entry.name, names)
                    }
                }
                val dstEndpoint: String
                val created: Int
                if (existingUri != null) {
                    dstEndpoint = existingUri
                    created = 0 // existing document: must not be deleted when the transfer is cancelled
                } else {
                    val uri = SafOps.createFile(resolver, destDir, targetName)
                        ?: throw IllegalStateException("Cannot create '$targetName' at the destination")
                    names.add(targetName)
                    dstEndpoint = uri.toString()
                    created = 1
                }
                c.srcs.add(src)
                c.dsts.add(dstEndpoint)
                c.names.add(entry.name)
                c.sizes.add(entry.size)
                c.cleanup.add(created)
            }
        }
    }

    private fun ensureDir(
        parent: Location,
        name: String,
        cache: HashMap<String, MutableSet<String>>
    ): Location? = when (parent) {
        is Location.Fs -> File(parent.path, name).let { f ->
            if (f.isDirectory || f.mkdirs()) Location.Fs(f.path) else null
        }

        is Location.Saf -> {
            val existing = SafOps.list(resolver, parent).firstOrNull { it.name == name && it.isDir }
            if (existing != null) {
                existing.location
            } else {
                val made = SafOps.createFolder(resolver, parent, name)
                if (made != null) cache.remove(parent.key)
                made
            }
        }
    }

    private fun uniqueName(name: String, taken: Set<String>): String {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (true) {
            val cand = "$stem ($n)$ext"
            if (cand !in taken) return cand
            n++
        }
    }

    private fun isInside(dest: Location, src: Location): Boolean = when {
        dest is Location.Fs && src is Location.Fs -> {
            val d = canonical(dest.path)
            val s = canonical(src.path)
            d == s || d.startsWith(s.trimEnd('/') + "/")
        }

        dest is Location.Saf && src is Location.Saf -> SafOps.isInside(dest, src)
        else -> false
    }

    private fun canonical(p: String): String =
        try {
            File(p).canonicalPath
        } catch (_: Exception) {
            p
        }

    private fun verb(kind: TransferKind) = if (kind == TransferKind.Move) "move" else "copy"

    private fun buildTitle(kind: TransferKind, sources: List<FileEntry>, dest: Location): String {
        val what = if (sources.size == 1) "'${sources[0].name}'" else "${sources.size} items"
        val verb = if (kind == TransferKind.Move) "Moving" else "Copying"
        return "$verb $what to ${dest.displayName}"
    }
}
