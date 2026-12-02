package com.cfiles.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cfiles.app.Prefs
import com.cfiles.app.core.ConflictPolicy
import com.cfiles.app.core.JobStatus
import com.cfiles.app.core.NativeCore
import com.cfiles.app.core.SortKey
import com.cfiles.app.core.TransferKind
import com.cfiles.app.fs.FileBackend
import com.cfiles.app.fs.FileEntry
import com.cfiles.app.fs.FileSearch
import com.cfiles.app.fs.ListOptions
import com.cfiles.app.fs.Location
import com.cfiles.app.fs.OpResult
import com.cfiles.app.media.GalleryStore
import com.cfiles.app.media.MediaFilter
import com.cfiles.app.media.MediaItem
import com.cfiles.app.storage.StorageRoot
import com.cfiles.app.storage.StorageRoots
import com.cfiles.app.transfer.PlanResult
import com.cfiles.app.transfer.TransferPlanner
import com.cfiles.app.transfer.TransferStore
import com.cfiles.app.transfer.TransferUi
import com.cfiles.app.ui.glass.GlassDefaults
import com.cfiles.app.ui.glass.GlassMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class Clipboard(val kind: TransferKind, val entries: List<FileEntry>)

/** The two tabs of the bottom bar. */
enum class Dest(val label: String) {
    Home("Home"),
    Gallery("Gallery")
}

/** Sections of the Settings screen (the hub lists them, each one opens its own page). */
enum class SettingsPage(val title: String) {
    Appearance("Appearance"),
    Browsing("Browsing"),
    FileOps("File operations"),
    Permissions("Permissions"),
    About("About")
}

/** Settings is open; [page] == null shows the list of sections. */
data class SettingsState(val page: SettingsPage? = null)

data class SearchState(
    val query: String = "",
    /** Shown under the search box: "Searching in Download" / "Searching in device storage". */
    val scopeName: String = "Device storage",
    /** Folder to search in, or null for every storage the app can read. */
    val scopePath: String? = null,
    val note: String? = null,
    val results: List<FileEntry> = emptyList(),
    val running: Boolean = false,
    val capped: Boolean = false
)

data class GalleryState(
    val items: List<MediaItem> = emptyList(),
    val loading: Boolean = false,
    val filter: MediaFilter = MediaFilter.All
)

sealed interface DialogState {
    data object NewFolder : DialogState
    data class Rename(val entry: FileEntry) : DialogState
    data class Delete(val entries: List<FileEntry>) : DialogState
    data class Details(
        val entry: FileEntry,
        val hash: String? = null,
        val hashing: Boolean = false,
        val hashError: String? = null
    ) : DialogState
}

data class BrowserState(
    val roots: List<StorageRoot> = emptyList(),
    val dest: Dest = Dest.Home,
    /** Empty = the storage list on Home. Otherwise [root, ..., current folder]. */
    val trail: List<Location> = emptyList(),
    val entries: List<FileEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val clipboard: Clipboard? = null,
    val dialog: DialogState? = null,
    val settings: SettingsState? = null,
    val search: SearchState? = null,
    val gallery: GalleryState = GalleryState(),
    val message: String? = null,
    val hasAccess: Boolean = true,
    val hasMediaAccess: Boolean = false,
    val hasNotifications: Boolean = true,
    val sort: SortKey = SortKey.Name,
    val ascending: Boolean = true,
    val showHidden: Boolean = false,
    val foldersFirst: Boolean = true,
    val compactRows: Boolean = false,
    val chunkMiB: Int = 4,
    val verify: Boolean = true,
    val conflict: ConflictPolicy = ConflictPolicy.KeepBoth,
    val glassMode: GlassMode = GlassMode.Lite
) {
    val current: Location? get() = trail.lastOrNull()

    /** True while the folder browser (not the storage list, not the gallery) is what the user sees. */
    val inFolder: Boolean get() = dest == Dest.Home && trail.isNotEmpty()
}

/**
 * All UI state + user intents of the file browser. State is Compose snapshot state, mutated on the
 * main thread only; every file-system call hops to Dispatchers.IO.
 */
class BrowserController(
    private val app: Application,
    private val prefs: Prefs,
    private val backend: FileBackend,
    private val planner: TransferPlanner,
    private val store: TransferStore,
    storageTick: StateFlow<Int>,
    private val scope: CoroutineScope
) {
    var state by mutableStateOf(
        BrowserState(
            sort = prefs.sort,
            ascending = prefs.ascending,
            showHidden = prefs.showHidden,
            foldersFirst = prefs.foldersFirst,
            compactRows = prefs.compactRows,
            chunkMiB = prefs.chunkMiB,
            verify = prefs.verify,
            conflict = prefs.conflict,
            glassMode = GlassMode.fromId(prefs.glassModeId) ?: GlassDefaults.pick(app)
        )
    )
        private set

    /** Remembered scroll position per folder (index, offset) so "back" returns to the same spot. */
    val scrollMemory = HashMap<String, IntArray>()

    private var loadJob: Job? = null
    private var toastJob: Job? = null
    private var searchJob: Job? = null
    private var galleryJob: Job? = null

    val canGoBack: Boolean
        get() = state.dialog != null || state.search != null || state.settings != null ||
            state.selecting || state.dest != Dest.Home || state.trail.isNotEmpty()

    /** Live list of running copies / moves (the inline progress strip reads this). */
    val jobs: StateFlow<List<TransferUi>> get() = store.jobs

    init {
        // Storage mounted / unmounted
        scope.launch { storageTick.collect { refreshRoots() } }

        // A copy / move reached a final state: refresh the folder and the free-space figures, tell the user.
        scope.launch {
            var last = emptyMap<Long, JobStatus>()
            store.jobs.collect { list ->
                val finished = list.filter { it.status.isTerminal && last[it.id]?.isTerminal != true }
                last = list.associate { it.id to it.status }
                if (finished.isNotEmpty()) {
                    refreshRoots()
                    if (state.trail.isNotEmpty()) load()
                    toast(finishedMessage(finished.last()))
                    for (j in finished) {
                        // "Completed" removes itself after a few seconds (TransferStore); the others are
                        // dropped here, a moment later so the engine can finish its own bookkeeping.
                        if (j.status != JobStatus.Completed) {
                            scope.launch {
                                delay(2500)
                                store.dismiss(j.id)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun finishedMessage(j: TransferUi): String = when (j.status) {
        JobStatus.Completed -> if (j.kind == TransferKind.Move) "Move complete" else "Copy complete"
        JobStatus.CompletedWithErrors -> "Finished with ${j.failedFiles} error(s)"
        JobStatus.Failed -> if (j.message.isNotEmpty()) "Failed: ${j.message}" else "Failed"
        else -> "Cancelled"
    }

    // ------------------------------------------------------------------ permissions

    fun setPermissions(files: Boolean, media: Boolean, notifications: Boolean) {
        val filesChanged = state.hasAccess != files
        if (filesChanged || state.hasMediaAccess != media || state.hasNotifications != notifications) {
            state = state.copy(hasAccess = files, hasMediaAccess = media, hasNotifications = notifications)
        }
        if (filesChanged && files) refreshRoots()
    }

    // ------------------------------------------------------------------ roots / navigation

    fun refreshRoots() {
        scope.launch {
            val roots = withContext(Dispatchers.IO) {
                try {
                    StorageRoots.detect(app)
                } catch (e: Exception) {
                    emptyList()
                }
            }
            state = state.copy(roots = roots)
            val top = state.trail.firstOrNull()
            if (top != null && roots.none { it.location.key == top.key }) {
                goHome() // the volume the user was browsing disappeared
            } else if (top != null) {
                load()
            }
        }
    }

    fun openRoot(root: StorageRoot) = navigate(listOf(root.location))

    fun open(entry: FileEntry) {
        if (entry.isDir) navigate(state.trail + entry.location)
        else state = state.copy(dialog = DialogState.Details(entry))
    }

    /** Back to the storage list. */
    fun goHome() {
        loadJob?.cancel()
        state = state.copy(
            dest = Dest.Home,
            trail = emptyList(), entries = emptyList(), loading = false, error = null,
            selecting = false, selected = emptySet()
        )
    }

    /** Switches tab. Idempotent and never changes the folder: the tab bar may call it repeatedly. */
    fun setDest(d: Dest) {
        if (state.dest == d) return
        state = state.copy(dest = d, selecting = false, selected = emptySet())
    }

    /** A tap on a tab. Tapping Home while already inside a folder goes up to the storage list. */
    fun tapDest(d: Dest) {
        if (d == Dest.Home && state.dest == Dest.Home && state.trail.isNotEmpty()) goHome() else setDest(d)
    }

    /**
     * Back button / key. Order: dialog, search, settings (page, then list), selection, gallery tab,
     * folder, storage list. Returns false when nothing is left to go back to (let the app close).
     */
    fun onBack(): Boolean {
        if (state.dialog != null) {
            dismissDialog()
            return true
        }
        if (state.search != null) {
            closeSearch()
            return true
        }
        val s = state.settings
        if (s != null) {
            if (s.page != null) openSettingsPage(null) else closeSettings()
            return true
        }
        if (state.selecting) {
            clearSelection()
            return true
        }
        if (state.dest != Dest.Home) {
            setDest(Dest.Home)
            return true
        }
        if (state.trail.isNotEmpty()) {
            val up = state.trail.dropLast(1)
            if (up.isEmpty()) goHome() else navigate(up)
            return true
        }
        return false
    }

    private fun navigate(trail: List<Location>) {
        state = state.copy(
            dest = Dest.Home,
            trail = trail, entries = emptyList(), loading = true, error = null,
            selecting = false, selected = emptySet()
        )
        load()
    }

    fun reload() = load()

    private fun load() {
        val loc = state.trail.lastOrNull() ?: return
        val opts = ListOptions(
            sort = state.sort,
            ascending = state.ascending,
            foldersFirst = state.foldersFirst,
            showHidden = state.showHidden
        )
        loadJob?.cancel()
        loadJob = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { backend.list(loc, opts) } }
            if (state.trail.lastOrNull()?.key != loc.key) return@launch // user already moved on
            result.onSuccess { list ->
                val keys = list.mapTo(HashSet()) { it.key }
                state = state.copy(
                    entries = list,
                    loading = false,
                    error = null,
                    selected = state.selected.filterTo(HashSet()) { it in keys }
                )
            }.onFailure { e ->
                state = state.copy(
                    entries = emptyList(),
                    loading = false,
                    error = e.message ?: "Cannot read this folder"
                )
            }
        }
    }

    /** [root, ..., path] for a normal path that lies inside one of the known storages. */
    private fun trailFor(path: String): List<Location>? {
        for (r in state.roots) {
            val rootLoc = r.location as? Location.Fs ?: continue
            val base = rootLoc.path.trimEnd('/')
            if (path == base) return listOf(rootLoc)
            if (path.startsWith("$base/")) {
                val out = ArrayList<Location>()
                out.add(rootLoc)
                var cur = base
                for (seg in path.substring(base.length + 1).split('/')) {
                    if (seg.isEmpty()) continue
                    cur = "$cur/$seg"
                    out.add(Location.Fs(cur))
                }
                return out
            }
        }
        return null
    }

    // ------------------------------------------------------------------ gallery

    /** (Re)reads photos and videos. The old list stays on screen while the new one loads. */
    fun loadGallery() {
        if (!state.hasMediaAccess) return
        galleryJob?.cancel()
        state = state.copy(gallery = state.gallery.copy(loading = state.gallery.items.isEmpty()))
        galleryJob = scope.launch {
            val items = try {
                GalleryStore.query(app)
            } catch (e: Exception) {
                emptyList()
            }
            state = state.copy(gallery = state.gallery.copy(items = items, loading = false))
        }
    }

    fun setMediaFilter(f: MediaFilter) {
        state = state.copy(gallery = state.gallery.copy(filter = f))
    }

    // ------------------------------------------------------------------ search

    fun openSearch() {
        val cur = state.current
        val base = SearchState()
        val s = when {
            state.inFolder && cur is Location.Fs ->
                base.copy(scopeName = cur.displayName, scopePath = cur.path)

            state.inFolder && cur is Location.Saf ->
                base.copy(note = "Folders added through the Android picker cannot be searched yet. Searching device storage instead.")

            else -> base
        }
        state = state.copy(search = s, settings = null, selecting = false, selected = emptySet())
    }

    fun closeSearch() {
        searchJob?.cancel()
        state = state.copy(search = null)
    }

    fun setSearchQuery(q: String) {
        val s = state.search ?: return
        searchJob?.cancel()
        if (q.isBlank()) {
            state = state.copy(search = s.copy(query = q, results = emptyList(), running = false, capped = false))
            return
        }
        state = state.copy(search = s.copy(query = q, running = true))
        searchJob = scope.launch {
            delay(250) // typing pause
            val cur = state.search ?: return@launch
            val roots = searchRoots(cur)
            state = state.copy(search = cur.copy(results = emptyList(), running = roots.isNotEmpty(), capped = false))
            if (roots.isEmpty()) return@launch
            val capped = FileSearch.run(roots, q, state.showHidden) { found, done ->
                val now = state.search
                if (now != null && now.query == q) {
                    state = state.copy(search = now.copy(results = found, running = !done))
                }
            }
            val end = state.search
            if (end != null && end.query == q) state = state.copy(search = end.copy(capped = capped, running = false))
        }
    }

    private fun searchRoots(s: SearchState): List<File> {
        val path = s.scopePath
        if (path != null) return listOf(File(path))
        return state.roots.mapNotNull { r -> (r.location as? Location.Fs)?.let { File(it.path) } }
    }

    /** Tap on a result: folders open, files show their details. */
    fun openSearchResult(e: FileEntry) {
        if (!e.isDir) {
            state = state.copy(dialog = DialogState.Details(e))
            return
        }
        val path = (e.location as? Location.Fs)?.path
        val trail = if (path != null) trailFor(path) else null
        if (trail == null) {
            toast("Cannot open this folder")
            return
        }
        closeSearch()
        navigate(trail)
    }

    /** Long press on a result: jump to the folder that contains it. */
    fun revealSearchResult(e: FileEntry) {
        val path = (e.location as? Location.Fs)?.path ?: return
        val parent = File(path).parent
        val trail = if (parent != null) trailFor(parent) else null
        if (trail == null) {
            toast("Cannot open the containing folder")
            return
        }
        closeSearch()
        navigate(trail)
    }

    // ------------------------------------------------------------------ settings navigation

    fun openSettings() {
        closeSearch()
        state = state.copy(settings = SettingsState(), selecting = false, selected = emptySet())
    }

    fun openSettingsPage(page: SettingsPage?) {
        if (state.settings == null) return
        state = state.copy(settings = SettingsState(page))
    }

    fun closeSettings() {
        state = state.copy(settings = null)
    }

    // ------------------------------------------------------------------ selection / clipboard

    fun beginSelect() {
        state = state.copy(selecting = true)
    }

    fun clearSelection() {
        state = state.copy(selecting = false, selected = emptySet())
    }

    fun toggle(entry: FileEntry) {
        val s = HashSet(state.selected)
        if (!s.add(entry.key)) s.remove(entry.key)
        state = state.copy(selected = s, selecting = true)
    }

    fun selectAll() {
        state = state.copy(selecting = true, selected = state.entries.mapTo(HashSet()) { it.key })
    }

    fun selectedEntries(): List<FileEntry> = state.entries.filter { it.key in state.selected }

    fun copySelected() = stash(TransferKind.Copy)
    fun moveSelected() = stash(TransferKind.Move)

    private fun stash(kind: TransferKind) {
        val e = selectedEntries()
        if (e.isEmpty()) {
            toast("Select something first")
            return
        }
        state = state.copy(clipboard = Clipboard(kind, e), selecting = false, selected = emptySet())
        toast(
            (if (kind == TransferKind.Move) "Move" else "Copy") +
                ": ${e.size} item(s) ready. Open the destination folder and press Paste."
        )
    }

    fun clearClipboard() {
        state = state.copy(clipboard = null)
    }

    fun paste() {
        val cb = state.clipboard ?: return
        val dest = state.current
        if (dest == null) {
            toast("Open a destination folder first")
            return
        }
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    planner.start(cb.kind, cb.entries, dest, prefs.conflict, prefs.verify)
                } catch (e: Exception) {
                    PlanResult.Rejected(e.message ?: "Could not start")
                }
            }
            when (r) {
                is PlanResult.Started -> {
                    if (cb.kind == TransferKind.Move) state = state.copy(clipboard = null)
                    toast(if (cb.kind == TransferKind.Move) "Moving started" else "Copying started")
                }

                is PlanResult.Rejected -> toast(r.message)
            }
        }
    }

    // ------------------------------------------------------------------ edit operations

    fun showNewFolder() {
        state = state.copy(dialog = DialogState.NewFolder)
    }

    fun showRename() {
        val e = selectedEntries().singleOrNull() ?: return
        state = state.copy(dialog = DialogState.Rename(e))
    }

    fun showDelete() {
        val e = selectedEntries()
        if (e.isNotEmpty()) state = state.copy(dialog = DialogState.Delete(e))
    }

    fun showDetails() {
        val e = selectedEntries().singleOrNull() ?: return
        state = state.copy(dialog = DialogState.Details(e))
    }

    fun dismissDialog() {
        state = state.copy(dialog = null)
    }

    fun createFolder(name: String) {
        val parent = state.current ?: return
        state = state.copy(dialog = null)
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    backend.createFolder(parent, name)
                } catch (e: Exception) {
                    e.message ?: "Could not create the folder"
                }
            }
            if (err != null) toast(err) else load()
        }
    }

    fun rename(entry: FileEntry, newName: String) {
        state = state.copy(dialog = null)
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    backend.rename(entry, newName)
                } catch (e: Exception) {
                    e.message ?: "Rename failed"
                }
            }
            if (err != null) {
                toast(err)
            } else {
                clearSelection()
                load()
            }
        }
    }

    fun delete(entries: List<FileEntry>) {
        state = state.copy(dialog = null)
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    backend.delete(entries)
                } catch (e: Exception) {
                    OpResult(0, entries.size, e.message ?: "Delete failed")
                }
            }
            clearSelection()
            toast(r.error ?: "Deleted ${r.ok} item(s)")
            load()
        }
    }

    fun computeHash(entry: FileEntry) {
        val loc = entry.location
        if (loc !is Location.Fs) {
            updateDetails(entry) { it.copy(hashError = "Checksums for SAF documents arrive in a later phase") }
            return
        }
        if (!NativeCore.isAvailable) {
            updateDetails(entry) { it.copy(hashError = "Native engine not loaded") }
            return
        }
        updateDetails(entry) { it.copy(hashing = true, hash = null, hashError = null) }
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { NativeCore.nativeHashFile(loc.path) } }
            updateDetails(entry) {
                res.fold(
                    onSuccess = { h -> it.copy(hashing = false, hash = h ?: "", hashError = if (h == null) "Could not read the file" else null) },
                    onFailure = { e -> it.copy(hashing = false, hashError = e.message ?: "Could not read the file") }
                )
            }
        }
    }

    private fun updateDetails(entry: FileEntry, f: (DialogState.Details) -> DialogState.Details) {
        val d = state.dialog
        if (d is DialogState.Details && d.entry.key == entry.key) state = state.copy(dialog = f(d))
    }

    // ------------------------------------------------------------------ settings values

    fun setSort(key: SortKey) {
        prefs.sort = key
        state = state.copy(sort = key)
        load()
    }

    fun setAscending(v: Boolean) {
        prefs.ascending = v
        state = state.copy(ascending = v)
        load()
    }

    fun setShowHidden(v: Boolean) {
        prefs.showHidden = v
        state = state.copy(showHidden = v)
        load()
    }

    fun setFoldersFirst(v: Boolean) {
        prefs.foldersFirst = v
        state = state.copy(foldersFirst = v)
        load()
    }

    fun setCompactRows(v: Boolean) {
        prefs.compactRows = v
        state = state.copy(compactRows = v)
    }

    fun setChunkMiB(v: Int) {
        prefs.chunkMiB = v
        prefs.applyToEngine()
        state = state.copy(chunkMiB = v)
    }

    fun setVerify(v: Boolean) {
        prefs.verify = v
        prefs.applyToEngine()
        state = state.copy(verify = v)
    }

    fun setConflict(p: ConflictPolicy) {
        prefs.conflict = p
        state = state.copy(conflict = p)
    }

    fun setGlassMode(m: GlassMode) {
        prefs.glassModeId = m.id
        state = state.copy(glassMode = m)
    }

    // ------------------------------------------------------------------ running copies / moves

    fun pauseAll() = store.pauseAll()
    fun resumeAll() = store.resumeAll()
    fun cancelAll() = store.cancelAll()

    // ------------------------------------------------------------------ toast

    fun toast(msg: String) {
        state = state.copy(message = msg)
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(3500)
            state = state.copy(message = null)
        }
    }
}
