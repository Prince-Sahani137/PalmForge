package dev.aienv

/** A file in a workspace snapshot: relative path, size and modified time. Plain Kotlin so it is unit-testable. */
data class WorkspaceFile(val path: String, val size: Long, val modified: Long)

/** Result of comparing the linked SAF folder and the Termux copy with their last synced snapshots. */
data class SyncReport(val sourceChanged: List<String>, val copyChanged: List<String>, val conflicts: List<String>) {
    val clean: Boolean get() = sourceChanged.isEmpty() && copyChanged.isEmpty()
}

const val COPY_MARK = "\n--COPY--\n"

fun snapshotText(files: List<WorkspaceFile>): String =
    files.joinToString("\n") { "${it.path}\t${it.size}\t${it.modified}" }

fun parseSnapshot(text: String): List<WorkspaceFile> = text.lines().filter { it.isNotEmpty() }.mapNotNull { line ->
    val p = line.split('\t')
    if (p.size < 3) null else WorkspaceFile(p[0], p[1].toLongOrNull() ?: 0, p[2].toLongOrNull() ?: 0)
}

/** Relative paths that were added, removed or changed (size or modified time). */
fun changedFiles(before: List<WorkspaceFile>, after: List<WorkspaceFile>): List<String> {
    val b = before.associateBy { it.path }
    val a = after.associateBy { it.path }
    return (b.keys + a.keys).filter { key ->
        val x = b[key]
        val y = a[key]
        x?.let { it.size to it.modified } != y?.let { it.size to it.modified }
    }.sorted()
}

/** Files changed on both sides are conflicts; they are never overwritten implicitly. */
fun syncReport(prevSource: List<WorkspaceFile>, currSource: List<WorkspaceFile>,
               prevCopy: List<WorkspaceFile>, currCopy: List<WorkspaceFile>): SyncReport {
    val source = changedFiles(prevSource, currSource)
    val copy = changedFiles(prevCopy, currCopy)
    val both = source.toSet().intersect(copy.toSet()).sorted()
    return SyncReport(source, copy, both)
}

fun encodeSnapshots(source: String, copy: String): String = source + COPY_MARK + copy

fun decodeSnapshots(stored: String): Pair<List<WorkspaceFile>, List<WorkspaceFile>> {
    val i = stored.indexOf(COPY_MARK)
    val src = if (i < 0) stored else stored.substring(0, i)
    val copy = if (i < 0) "" else stored.substring(i + COPY_MARK.length)
    return parseSnapshot(src) to parseSnapshot(copy)
}

/** Parses project.sh's manifest output (path, size, mtime per line). */
fun parseCopySnapshot(manifest: String): List<WorkspaceFile> = parseSnapshot(manifest)
