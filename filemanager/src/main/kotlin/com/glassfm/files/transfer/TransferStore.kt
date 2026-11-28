package com.glassfm.files.transfer

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import com.glassfm.files.core.ErrorCodes
import com.glassfm.files.core.HostCallbacks
import com.glassfm.files.core.JobStatus
import com.glassfm.files.core.NativeCore
import com.glassfm.files.core.PauseReason
import com.glassfm.files.core.TransferKind
import com.glassfm.files.core.TransferPhase
import com.glassfm.files.fs.FileBackend
import com.glassfm.files.fs.Location
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TransferUi(
    val id: Long,
    val title: String = "Transfer",
    val kind: TransferKind = TransferKind.Copy,
    val verify: Boolean = true,
    val status: JobStatus = JobStatus.Queued,
    val pauseReason: Int = PauseReason.USER,
    val phase: TransferPhase = TransferPhase.Scanning,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val verifiedBytes: Long = 0,
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val failedFiles: Int = 0,
    val speedBps: Long = 0,
    val current: String = "",
    val message: String = "",
    val retryAttempt: Int = 0,
    val retryMax: Int = 0,
    val errors: List<String> = emptyList()
) {
    /** Needs a worker, or is paused by the user (keeps the foreground service alive). */
    val isActive: Boolean
        get() = when (status) {
            JobStatus.Queued, JobStatus.Scanning, JobStatus.Running, JobStatus.WaitingDevice -> true
            JobStatus.Paused -> pauseReason == PauseReason.USER
            else -> false
        }

    val fraction: Float
        get() {
            val mult = if (verify) 2.0 else 1.0
            val denom = bytesTotal * mult
            if (denom <= 0.0) {
                return if (filesTotal > 0) (filesDone.toFloat() / filesTotal).coerceIn(0f, 1f) else 0f
            }
            return ((bytesDone + verifiedBytes) / denom).coerceIn(0.0, 1.0).toFloat()
        }

    val etaSeconds: Long
        get() {
            if (speedBps <= 0 || bytesTotal <= 0) return -1
            val mult = if (verify) 2L else 1L
            val remaining = bytesTotal * mult - (bytesDone + verifiedBytes)
            return if (remaining <= 0) 0 else remaining / speedBps
        }
}

/**
 * Receives every callback from the Rust engine (on Rust worker threads) and exposes the
 * state as a StateFlow for the UI, the notification and the foreground service.
 */
class TransferStore(
    private val app: Application,
    private val scope: CoroutineScope,
    private val backend: () -> FileBackend
) : HostCallbacks {

    private val state = MutableStateFlow<List<TransferUi>>(emptyList())
    val jobs: StateFlow<List<TransferUi>> = state.asStateFlow()

    private val lock = Any()
    private val moveCleanup = HashMap<Long, List<Location>>()

    private fun update(id: Long, block: (TransferUi) -> TransferUi) {
        state.update { list ->
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) {
                (list + block(TransferUi(id))).sortedBy { it.id }
            } else {
                list.toMutableList().also { it[idx] = block(it[idx]) }
            }
        }
    }

    fun find(id: Long): TransferUi? = state.value.firstOrNull { it.id == id }

    // ------------------------------------------------------------- called by the UI / planner

    fun registerMeta(id: Long, title: String, kind: TransferKind, verify: Boolean) {
        update(id) { it.copy(title = title, kind = kind, verify = verify) }
    }

    fun registerMoveCleanup(id: Long, dirs: List<Location>) {
        if (dirs.isEmpty()) return
        val runNow = synchronized(lock) {
            if (find(id)?.status == JobStatus.Completed) {
                true
            } else {
                moveCleanup[id] = dirs
                false
            }
        }
        if (runNow) runCleanup(dirs)
    }

    fun pause(id: Long) = NativeCore.nativePause(id)
    fun resume(id: Long) = NativeCore.nativeResume(id)
    fun cancel(id: Long) = NativeCore.nativeCancel(id)

    fun pauseAll() = state.value.filter { it.isActive && it.status != JobStatus.Paused }.forEach { pause(it.id) }
    fun resumeAll() = state.value.filter { it.status == JobStatus.Paused }.forEach { resume(it.id) }
    fun cancelAll() = state.value.filter { !it.status.isTerminal }.forEach { cancel(it.id) }

    fun dismiss(id: Long) {
        synchronized(lock) { moveCleanup.remove(id) }
        state.update { l -> l.filter { it.id != id } }
    }

    // ------------------------------------------------------------- HostCallbacks

    override fun onProgress(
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
    ) {
        update(jobId) {
            if (it.status.isTerminal) it else it.copy(
                phase = TransferPhase.fromId(phase),
                bytesDone = bytesDone,
                bytesTotal = bytesTotal,
                verifiedBytes = verifiedBytes,
                filesDone = filesDone,
                filesTotal = filesTotal,
                failedFiles = failedFiles,
                speedBps = speedBps,
                current = currentName
            )
        }
    }

    override fun onState(jobId: Long, state: Int, code: Int, a: Int, b: Int, message: String) {
        val status = JobStatus.fromId(state)
        val text = when {
            message.isNotEmpty() -> message
            code != 0 -> ErrorCodes.describe(code)
            else -> ""
        }
        update(jobId) {
            var next = it.copy(
                status = status,
                message = text,
                speedBps = if (status == JobStatus.Running) it.speedBps else 0
            )
            if (status == JobStatus.Paused) {
                next = next.copy(pauseReason = a)
                if (a == PauseReason.RECOVERED && it.title == "Transfer") {
                    next = next.copy(title = "Interrupted transfer")
                }
            }
            if (status == JobStatus.WaitingDevice) next = next.copy(retryAttempt = a, retryMax = b)
            if (status == JobStatus.CompletedWithErrors) next = next.copy(failedFiles = maxOf(it.failedFiles, b))
            next
        }

        if (!status.isTerminal) {
            if (status != JobStatus.Paused || a == PauseReason.USER) TransferService.ensureRunning(app)
        }
        val job = find(jobId) ?: return
        if (status.isTerminal || (status == JobStatus.Paused && a != PauseReason.USER)) {
            Notifications.postResult(app, job)
        }
        if (status == JobStatus.Completed) {
            val dirs = synchronized(lock) { moveCleanup.remove(jobId) }
            if (dirs != null) runCleanup(dirs)
            scope.launch {
                delay(6000)
                find(jobId)?.let { if (it.status == JobStatus.Completed) dismiss(jobId) }
            }
        } else if (status.isTerminal) {
            synchronized(lock) { moveCleanup.remove(jobId) }
        }
    }

    override fun onTaskFailed(jobId: Long, name: String, code: Int, message: String) {
        val line = buildString {
            append(name).append(": ").append(ErrorCodes.describe(code))
            if (message.isNotEmpty() && message != ErrorCodes.describe(code)) append(" (").append(message).append(")")
        }
        update(jobId) { it.copy(errors = (it.errors + line).takeLast(30)) }
    }

    override fun openFd(uri: String, mode: Int): Int =
        try {
            val m = when (mode) {
                0 -> "r"
                1 -> "rw"
                else -> "rwt"
            }
            // detachFd(): ownership of the descriptor moves to Rust, which closes it.
            app.contentResolver.openFileDescriptor(Uri.parse(uri), m)?.detachFd() ?: -1
        } catch (e: Exception) {
            -1
        }

    override fun deleteUri(uri: String): Boolean =
        try {
            DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(uri))
        } catch (e: Exception) {
            false
        }

    private fun runCleanup(dirs: List<Location>) {
        scope.launch(Dispatchers.IO) { backend().removeEmptyDirs(dirs) }
    }
}
