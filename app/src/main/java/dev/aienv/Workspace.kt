package dev.aienv

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Safe bridge to folders the user picked with Android's Storage Access Framework.
 * A tree URI is never converted into a raw path and every operation stays inside the granted tree.
 */
object Workspace {
    data class Entry(val name: String, val isDir: Boolean, val uri: Uri, val size: Long, val modified: Long)

    /** Splits a relative path into safe segments; null when it tries to leave the folder. */
    fun segments(relative: String): List<String>? {
        if (relative.isEmpty()) return emptyList()
        if (relative.startsWith("/") || relative.contains('\u0000') || relative.contains('\\')) return null
        val parts = relative.split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) return null
        return parts
    }

    private fun childrenUri(tree: Uri, parentDocId: String): Uri =
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)

    private fun docUri(tree: Uri, docId: String): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    private val COLS = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    /** The document for [relative] inside [tree], or null when missing/unreadable. */
    fun resolve(context: Context, tree: Uri, relative: String): Pair<String, Uri>? {
        val parts = segments(relative) ?: return null
        var id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        for (part in parts) {
            var found: String? = null
            runCatching {
                context.contentResolver.query(childrenUri(tree, id), arrayOf(COLS[0], COLS[1]), null, null, null)?.use { c ->
                    while (c.moveToNext()) if (c.getString(1) == part) { found = c.getString(0); break }
                }
            }
            id = found ?: return null
        }
        return id to docUri(tree, id)
    }

    fun list(context: Context, tree: Uri, relative: String = ""): List<Entry> {
        val parent = resolve(context, tree, relative)?.first ?: return emptyList()
        val out = mutableListOf<Entry>()
        runCatching {
            context.contentResolver.query(childrenUri(tree, parent), COLS, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2).orEmpty()
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    out += Entry(name, isDir, docUri(tree, id), if (isDir) 0 else c.getLong(3), c.getLong(4))
                }
            }
        }
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: uri.toString()

    /** Text of a document, or null when it is binary or larger than [limit]. */
    fun read(context: Context, uri: Uri, limit: Int = 200_000): String? = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                if (buf.size() + n > limit) return null
                buf.write(chunk, 0, n)
            }
            buf.toByteArray()
        } ?: return null
        val head = bytes.take(8000)
        if (head.any { it == 0.toByte() }) return null
        String(bytes)
    }.getOrNull()

    fun write(context: Context, uri: Uri, text: String): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: return false
        true
    }.getOrDefault(false)

    fun createFile(context: Context, tree: Uri, parentRelative: String, name: String, content: String = ""): Uri? = runCatching {
        val clean = name.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || '/' in clean || '\\' in clean) return null
        val parent = resolve(context, tree, parentRelative)?.second ?: return null
        val created = DocumentsContract.createDocument(context.contentResolver, parent, "text/plain", clean) ?: return null
        if (content.isNotEmpty()) write(context, created, content)
        created
    }.getOrNull()

    fun createDir(context: Context, tree: Uri, parentRelative: String, name: String): Uri? = runCatching {
        val clean = name.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || '/' in clean || '\\' in clean) return null
        val parent = resolve(context, tree, parentRelative)?.second ?: return null
        DocumentsContract.createDocument(context.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, clean)
    }.getOrNull()

    fun delete(context: Context, uri: Uri): Boolean = runCatching {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    }.getOrDefault(false)

    fun rename(context: Context, uri: Uri, newName: String): Boolean = runCatching {
        val clean = newName.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || '/' in clean || '\\' in clean) return false
        DocumentsContract.renameDocument(context.contentResolver, uri, clean) != null
    }.getOrDefault(false)

    /** All files under the tree with their sizes and modification times. Bounded for large folders. */
    fun snapshot(context: Context, tree: Uri, maxFiles: Int = 3000): List<WorkspaceFile> {
        val out = mutableListOf<WorkspaceFile>()
        fun walk(parentDocId: String, prefix: String, depth: Int) {
            if (depth > 20 || out.size >= maxFiles) return
            runCatching {
                context.contentResolver.query(childrenUri(tree, parentDocId), COLS, null, null, null)?.use { c ->
                    while (c.moveToNext() && out.size < maxFiles) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        if (name == ".git") continue
                        val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                        val path = if (prefix.isEmpty()) name else "$prefix/$name"
                        if (isDir) walk(id, path, depth + 1) else out += WorkspaceFile(path, c.getLong(3), c.getLong(4))
                    }
                }
            }
        }
        walk(runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return emptyList(), "", 0)
        return out.sortedBy { it.path }
    }

    /** Packs the granted tree as a ZIP with relative paths. Null when unreadable or over [limit] bytes. */
    fun zipTree(context: Context, tree: Uri, limit: Int = 12_000_000): ByteArray? = runCatching {
        val files = snapshot(context, tree, 1500).filter { it.size <= 2_000_000 }
        val bos = ByteArrayOutputStream()
        var total = 0
        ZipOutputStream(bos).use { zip ->
            for (f in files) {
                val segs = segments(f.path) ?: continue
                val docId = runCatching { resolve(context, tree, segs.joinToString("/"))?.first }.getOrNull() ?: continue
                val uri = docUri(tree, docId)
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
                total += bytes.size
                if (total > limit) return null
                zip.putNextEntry(ZipEntry(segs.joinToString("/")))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        bos.toByteArray()
    }.getOrNull()
}
