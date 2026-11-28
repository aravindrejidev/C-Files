package com.glassfm.files.fs

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap

/** Small wrapper around DocumentsContract for browsing and editing a SAF tree. */
object SafOps {
    private val PROJECTION = arrayOf(
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED
    )

    fun docUri(treeUri: Uri, docId: String): Uri =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

    fun rootDocId(treeUri: Uri): String = DocumentsContract.getTreeDocumentId(treeUri)

    fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /** Children of a folder (unsorted). */
    fun list(resolver: ContentResolver, loc: Location.Saf): List<FileEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(loc.treeUri, loc.docId)
        val out = ArrayList<FileEntry>()
        resolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val iName = c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val iMime = c.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val iSize = c.getColumnIndexOrThrow(Document.COLUMN_SIZE)
            val iMod = c.getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
            while (c.moveToNext()) {
                val name = c.getString(iName) ?: continue
                val isDir = c.getString(iMime) == Document.MIME_TYPE_DIR
                out.add(
                    FileEntry(
                        name = name,
                        isDir = isDir,
                        isHidden = name.startsWith("."),
                        isSymlink = false,
                        size = if (isDir || c.isNull(iSize)) 0L else c.getLong(iSize),
                        modifiedMs = if (c.isNull(iMod)) 0L else c.getLong(iMod),
                        location = Location.Saf(loc.treeUri, c.getString(iId), name)
                    )
                )
            }
        }
        return out
    }

    /** Display name of a document (used to label tree roots). */
    fun displayName(resolver: ContentResolver, treeUri: Uri, docId: String): String? =
        try {
            resolver.query(
                docUri(treeUri, docId),
                arrayOf(Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        }

    fun createFolder(resolver: ContentResolver, parent: Location.Saf, name: String): Location.Saf? {
        val uri = DocumentsContract.createDocument(
            resolver,
            docUri(parent.treeUri, parent.docId),
            Document.MIME_TYPE_DIR,
            name
        ) ?: return null
        return Location.Saf(parent.treeUri, DocumentsContract.getDocumentId(uri), name)
    }

    /** Creates an empty file document and returns its content:// URI. */
    fun createFile(resolver: ContentResolver, parent: Location.Saf, name: String): Uri? =
        DocumentsContract.createDocument(
            resolver,
            docUri(parent.treeUri, parent.docId),
            mimeFor(name),
            name
        )

    fun rename(resolver: ContentResolver, entry: Location.Saf, newName: String): Boolean =
        try {
            DocumentsContract.renameDocument(
                resolver,
                docUri(entry.treeUri, entry.docId),
                newName
            ) != null
        } catch (e: Exception) {
            false
        }

    fun delete(resolver: ContentResolver, entry: Location.Saf): Boolean =
        try {
            DocumentsContract.deleteDocument(resolver, docUri(entry.treeUri, entry.docId))
        } catch (e: Exception) {
            false
        }

    /** Is [inner] equal to or located below [outer]? (same tree, docId path prefix) */
    fun isInside(inner: Location.Saf, outer: Location.Saf): Boolean =
        inner.treeUri == outer.treeUri &&
            (inner.docId == outer.docId || inner.docId.startsWith(outer.docId.trimEnd('/') + "/"))
}
