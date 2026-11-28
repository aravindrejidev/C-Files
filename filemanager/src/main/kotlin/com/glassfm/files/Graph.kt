package com.glassfm.files

import android.app.Application
import com.glassfm.files.core.NativeCore
import com.glassfm.files.fs.FileBackend
import com.glassfm.files.storage.StorageWatcher
import com.glassfm.files.transfer.TransferPlanner
import com.glassfm.files.transfer.TransferStore
import com.glassfm.files.ui.BrowserController
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Process-wide singletons (no DI framework needed for Phase 1). */
object Graph {
    lateinit var app: Application
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var backend: FileBackend
        private set
    lateinit var store: TransferStore
        private set
    lateinit var planner: TransferPlanner
        private set

    /** A bug in a background job must never take the whole app (and a running transfer UI) down. */
    private val onUncaught = CoroutineExceptionHandler { _, e -> Log.e("GlassFiles", "Uncaught coroutine error", e) }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + onUncaught)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + onUncaught)

    /** Incremented whenever storage was mounted / unmounted: the UI re-detects volumes. */
    val storageTick = MutableStateFlow(0)

    /** UI state holder. Lives as long as the process, so rotation / activity recreation keep the folder. */
    val browser: BrowserController by lazy {
        BrowserController(app, prefs, backend, planner, store, storageTick.asStateFlow(), mainScope)
    }

    @Volatile
    var engineReady = false
        private set

    private var watcher: StorageWatcher? = null

    fun init(application: Application) {
        app = application
        prefs = Prefs(application)
        backend = FileBackend(application)
        store = TransferStore(application, scope) { backend }
        planner = TransferPlanner(application, backend, store)

        engineReady = NativeCore.ensureInit(application, store)
        if (engineReady) {
            prefs.applyToEngine()
            // Interrupted transfers (process killed / USB pulled) come back as "Paused".
            scope.launch(Dispatchers.IO) {
                try {
                    NativeCore.nativeRecover()
                } catch (_: Throwable) {
                }
            }
        }

        watcher = StorageWatcher(application) { mounted ->
            storageTick.value = storageTick.value + 1
            if (mounted && engineReady) {
                try {
                    NativeCore.nativeResumeDisconnected()
                } catch (_: Throwable) {
                }
            }
        }.also { it.start() }
    }
}
