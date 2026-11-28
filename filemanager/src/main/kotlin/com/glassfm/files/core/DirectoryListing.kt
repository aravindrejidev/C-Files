package com.glassfm.files.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

class RawEntry(
    val name: String,
    val isDir: Boolean,
    val isSymlink: Boolean,
    val isHidden: Boolean,
    val size: Long,
    val modifiedMs: Long
)

/** Decoder for the packed listing produced by `scan::encode_entries` in Rust. */
object DirectoryListing {
    fun decode(bytes: ByteArray): List<RawEntry> {
        if (bytes.size < 4) return emptyList()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt()
        val out = ArrayList<RawEntry>(count.coerceAtLeast(0))
        for (i in 0 until count) {
            if (bb.remaining() < 19) break
            val flags = bb.get().toInt()
            val size = bb.getLong()
            val modified = bb.getLong()
            val len = bb.getShort().toInt() and 0xFFFF
            if (bb.remaining() < len) break
            val name = String(bytes, bb.position(), len, Charsets.UTF_8)
            bb.position(bb.position() + len)
            out.add(
                RawEntry(
                    name = name,
                    isDir = flags and 1 != 0,
                    isSymlink = flags and 2 != 0,
                    isHidden = flags and 4 != 0,
                    size = size,
                    modifiedMs = modified
                )
            )
        }
        return out
    }
}
