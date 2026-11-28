package com.glassfm.files.core

enum class SortKey(val id: Int, val label: String) {
    Name(0, "Name"),
    Size(1, "Size"),
    Modified(2, "Date"),
    Type(3, "Type");

    fun next(): SortKey = entries[(ordinal + 1) % entries.size]
}

enum class ConflictPolicy(val id: Int, val label: String) {
    Skip(0, "Skip"),
    Replace(1, "Replace"),
    KeepBoth(2, "Keep both")
}

enum class TransferKind(val id: Int) {
    Copy(0),
    Move(1)
}

/** Mirrors rust-core `JobState`. */
enum class JobStatus {
    Queued, Scanning, Running, Paused, WaitingDevice,
    Completed, CompletedWithErrors, Failed, Cancelled;

    val isTerminal: Boolean
        get() = this == Completed || this == CompletedWithErrors || this == Failed || this == Cancelled

    companion object {
        fun fromId(id: Int): JobStatus = entries.getOrElse(id) { Failed }
    }
}

/** Mirrors rust-core `Phase`. */
enum class TransferPhase {
    Scanning, Copying, Verifying;

    companion object {
        fun fromId(id: Int): TransferPhase = entries.getOrElse(id) { Copying }
    }
}

object PauseReason {
    const val USER = 0
    const val DISCONNECTED = 1
    const val RECOVERED = 2
}

/** Mirrors rust-core `Code`. */
object ErrorCodes {
    fun describe(code: Int): String = when (code) {
        0 -> ""
        1 -> "I/O error"
        2 -> "Not enough free space"
        3 -> "Permission denied"
        4 -> "File not found"
        5 -> "Checksum mismatch - the copy was discarded, the original is untouched"
        6 -> "The file changed while it was being copied"
        7 -> "File too large for the destination (FAT32 limit is 4 GiB)"
        8 -> "Storage disconnected"
        9 -> "Invalid request"
        10 -> "Cancelled"
        12 -> "Destination is read-only"
        else -> "Internal error"
    }
}
