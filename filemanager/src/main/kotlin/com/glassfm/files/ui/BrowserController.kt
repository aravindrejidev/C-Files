package com.glassfm.files.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.glassfm.files.Prefs
import com.glassfm.files.core.ConflictPolicy
import com.glassfm.files.core.JobStatus
import com.glassfm.files.core.NativeCore
import com.glassfm.files.core.SortKey
import com.glassfm.files.core.TransferKind
import com.glassfm.files.fs.FileBackend
import com.glassfm.files.fs.FileEntry
import com.glassfm.files.fs.ListOptions
import com.glassfm.files.fs.OpResult
import com.glassfm.files.fs.Location
import com.glassfm.files.storage.StorageRoot
import com.glassfm.files.storage.StorageRoots
import com.glassfm.files.transfer.PlanResult
import com.glassfm.files.transfer.TransferPlanner
import com.glassfm.files.transfer.TransferStore
import com.glassfm.files.transfer.TransferUi
import com.glassfm.files.ui.glass.GlassDefaults
import com.glassfm.files.ui.glass.GlassMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Clipboard(val kind: TransferKind, val entries: List<FileEntry>)

sealed interface DialogState {
    data object NewFolder : DialogState
    data class Rename(val entry: FileEntry) : DialogState
    data class Delete(val entries: List<FileEntry>) : DialogState
    data object Settings : DialogState
    data object Transfers : DialogState
    data class Details(
        val entry: FileEntry,
        val hash: String? = null,
        val hashing: Boolean = false,
        val hashError: String? = null
    ) : DialogState
}

data class BrowserState(
    val roots: List<StorageRoot> = emptyList(),
    /** Empty = Home (storage picker). Otherwise [root, ..., current folder]. */
    val trail: List<Location> = emptyList(),
    val entries: List<FileEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val clipboard: Clipboard? = null,
    val dialog: DialogState? = null,
    val message: String? = null,
    val hasAccess: Boolean = true,
    val sort: SortKey = SortKey.Name,
    val ascending: Boolean = true,
    val showHidden: Boolean = false,
    val chunkMiB: Int = 4,
    val verify: Boolean = true,
    val conflict: ConflictPolicy = ConflictPolicy.KeepBoth,
    val glassMode: GlassMode = GlassMode.Lite
) {
    val current: Location? get() = trail.lastOrNull()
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

    val canGoBack: Boolean get() = state.dialog != null || state.selecting || state.trail.isNotEmpty()

    /** Live list of transfers for the overlay. */
    val jobs: StateFlow<List<TransferUi>> get() = store.jobs

    init {
        // Storage mounted / unmounted
        scope.launch { storageTick.collect { refreshRoots() } }

        // A transfer reached a final state: refresh the folder and the free-space figures.
        scope.launch {
            var last = emptyMap<Long, JobStatus>()
            store.jobs.collect { jobs ->
                val now = jobs.associate { it.id to it.status }
                val finished = now.any { (id, st) -> st.isTerminal && last[id]?.isTerminal != true }
                last = now
                if (finished) {
                    refreshRoots()
                    if (state.trail.isNotEmpty()) load()
                }
            }
        }
    }

    // ------------------------------------------------------------------ roots / navigation

    fun setHasAccess(ok: Boolean) {
        if (state.hasAccess != ok) {
            state = state.copy(hasAccess = ok)
            if (ok) refreshRoots()
        }
    }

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

    fun goHome() {
        loadJob?.cancel()
        state = state.copy(
            trail = emptyList(), entries = emptyList(), loading = false, error = null,
            selecting = false, selected = emptySet()
        )
    }

    /** Back button / key. Returns false when nothing is left to go back to (let the app close). */
    fun onBack(): Boolean {
        if (state.dialog != null) {
            dismissDialog()
            return true
        }
        if (state.selecting) {
            clearSelection()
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
            foldersFirst = true,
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
                    PlanResult.Rejected(e.message ?: "Could not start the transfer")
                }
            }
            when (r) {
                is PlanResult.Started -> {
                    if (cb.kind == TransferKind.Move) state = state.copy(clipboard = null)
                    toast("Transfer started")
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

    fun showSettings() {
        state = state.copy(dialog = DialogState.Settings)
    }

    fun showTransfers() {
        state = state.copy(dialog = DialogState.Transfers)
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

    // ------------------------------------------------------------------ settings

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

    // ------------------------------------------------------------------ transfers (thin wrappers)

    fun pauseJob(id: Long) = store.pause(id)
    fun resumeJob(id: Long) = store.resume(id)
    fun cancelJob(id: Long) = store.cancel(id)
    fun dismissJob(id: Long) = store.dismiss(id)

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
