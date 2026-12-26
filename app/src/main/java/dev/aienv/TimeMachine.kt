package dev.aienv

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/** Limits shared with assets/project.sh. Keep the values in sync with the script. */
object TimeMachineLimits {
    const val MAX_FILES = 1000
    const val MAX_ENTRY_BYTES = 20_000_000L
    const val MAX_TOTAL_BYTES = 100_000_000L
    const val MAX_ARCHIVE_BYTES = 100_000_000L
    const val MAX_COMPRESSION_RATIO = 100.0
    const val MAX_DEPTH = 20
    const val MAX_NAME_LENGTH = 512
    const val MAX_SEGMENT_LENGTH = 255
    const val MAX_SNAPSHOTS = 20
    const val STORAGE_LIMIT_BYTES = 200_000_000L
    const val MAX_DESCRIPTION_LENGTH = 200
    /** Bounded per-file preview size; keep in sync with TM_PREVIEW_MAX_BYTES in project.sh. */
    const val MAX_PREVIEW_BYTES = 65_536
    const val MAX_DIFF_LINES = 400
}

/** Directory names excluded from every snapshot at any depth. Mirrored in project.sh. */
val SNAPSHOT_EXCLUDED_DIRECTORIES = listOf(
    ".git", "node_modules", ".gradle", "__pycache__", ".pytest_cache", ".mypy_cache",
    ".venv", "venv", ".tox", ".next", ".nuxt", ".cache", ".parcel-cache", ".turbo",
    "build", "dist", "target", "coverage", ".idea",
)

val SNAPSHOT_ZIP_LIMITS = ZipLimits(
    maxEntries = TimeMachineLimits.MAX_FILES,
    maxEntryBytes = TimeMachineLimits.MAX_ENTRY_BYTES,
    maxTotalBytes = TimeMachineLimits.MAX_TOTAL_BYTES,
    maxCompressionRatio = TimeMachineLimits.MAX_COMPRESSION_RATIO,
    maxDepth = TimeMachineLimits.MAX_DEPTH,
    maxNameLength = TimeMachineLimits.MAX_NAME_LENGTH,
    maxSegmentLength = TimeMachineLimits.MAX_SEGMENT_LENGTH,
)

/** Metadata for one complete local snapshot stored under ~/.palmforge/snapshots/<slug>/<id>/. */
data class ProjectSnapshot(
    val id: String,
    val name: String,
    /** Creation time in epoch milliseconds. */
    val created: Long,
    val description: String,
    val fileCount: Int,
    val totalBytes: Long,
    val archiveBytes: Long,
    val archiveSha256: String,
    val manifestSha256: String,
    /** On-disk bytes for the whole snapshot folder; 0 means only the archive size is known. */
    val storedBytes: Long = 0,
)

val SNAPSHOT_ID_PATTERN = Regex("^s-[0-9]{8}-[0-9]{6}-[0-9a-f]{8}$")
private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")

fun validSnapshotId(id: String): Boolean = SNAPSHOT_ID_PATTERN.matches(id)

/** Same description normalisation as project.sh: one line, no control characters, at most 200 chars. */
fun sanitizeSnapshotDescription(text: String): String =
    text.replace(Regex("[\\r\\n\\t]"), " ")
        .filter { it.code >= 0x20 && it.code != 0x7f }
        .take(TimeMachineLimits.MAX_DESCRIPTION_LENGTH)
        .trim()

/** Parses the tab-separated SNAP lines printed by project.sh tm-list. Malformed lines are ignored. */
fun parseSnapshotList(text: String): List<ProjectSnapshot> {
    val out = mutableListOf<ProjectSnapshot>()
    for (line in text.lineSequence()) {
        val p = line.split('\t')
        if ((p.size != 10 && p.size != 11) || p[0] != "SNAP") continue
        val id = p[1]
        val createdSec = p[2].toLongOrNull() ?: continue
        val fileCount = p[3].toIntOrNull() ?: continue
        val totalBytes = p[4].toLongOrNull() ?: continue
        val archiveBytes = p[5].toLongOrNull() ?: continue
        val name = p[6].trim()
        val description = p[7].trim()
        val archiveSha = p[8]
        val manifestSha = p[9]
        val storedBytes = if (p.size == 11) (p[10].toLongOrNull() ?: continue) else archiveBytes
        if (!validSnapshotId(id)) continue
        if (name.isEmpty()) continue
        if (createdSec < 0 || fileCount < 0 || totalBytes < 0 || archiveBytes < 0 || storedBytes < 0) continue
        if (!SHA256_PATTERN.matches(archiveSha) || !SHA256_PATTERN.matches(manifestSha)) continue
        out += ProjectSnapshot(
            id = id,
            name = name.take(120),
            created = createdSec * 1000L,
            description = description.take(TimeMachineLimits.MAX_DESCRIPTION_LENGTH),
            fileCount = fileCount,
            totalBytes = totalBytes,
            archiveBytes = archiveBytes,
            archiveSha256 = archiveSha,
            manifestSha256 = manifestSha,
            storedBytes = storedBytes,
        )
    }
    return out.distinctBy { it.id }
        .sortedWith(compareByDescending<ProjectSnapshot> { it.created }.thenByDescending { it.id })
}

fun parseSnapshotCreateOutput(text: String): String? {
    for (line in text.lineSequence()) {
        val p = line.split('\t')
        if (p.size == 2 && p[0] == "CREATED" && validSnapshotId(p[1])) return p[1]
    }
    return null
}

fun parseSnapshotDeleteOutput(text: String): String? {
    for (line in text.lineSequence()) {
        val p = line.split('\t')
        if (p.size == 2 && p[0] == "DELETED" && validSnapshotId(p[1])) return p[1]
    }
    return null
}

/** Returns restoredSnapshotId to safetyCheckpointId. */
fun parseSnapshotRestoreOutput(text: String): Pair<String, String>? {
    for (line in text.lineSequence()) {
        val p = line.split('\t')
        if (p.size == 3 && p[0] == "RESTORED" && validSnapshotId(p[1]) && validSnapshotId(p[2])) {
            return p[1] to p[2]
        }
    }
    return null
}

data class SnapshotDiff(
    val added: List<String>,
    val modified: List<String>,
    val removed: List<String>,
) {
    val totalChanges: Int get() = added.size + modified.size + removed.size
}

data class SnapshotComparison(
    val first: ProjectSnapshot,
    val second: ProjectSnapshot,
    val diff: SnapshotDiff,
)

private fun safeSnapshotPath(path: String): Boolean =
    !path.endsWith("/") && ZipGuard.unsafeName(path, SNAPSHOT_ZIP_LIMITS) == null

/** Parses ADD/MOD/REM lines from project.sh tm-compare. Unsafe paths are ignored. */
fun parseSnapshotDiff(text: String): SnapshotDiff {
    val added = mutableListOf<String>()
    val modified = mutableListOf<String>()
    val removed = mutableListOf<String>()
    for (line in text.lineSequence()) {
        val p = line.split('\t')
        if (p.size != 2 || !safeSnapshotPath(p[1])) continue
        when (p[0]) {
            "ADD" -> added += p[1]
            "MOD" -> modified += p[1]
            "REM" -> removed += p[1]
        }
    }
    return SnapshotDiff(added.sorted(), modified.sorted(), removed.sorted())
}

/** Pure content comparison helper: matching paths with different SHA-256 are modified. */
fun compareSnapshotHashes(before: Map<String, String>, after: Map<String, String>): SnapshotDiff = SnapshotDiff(
    added = (after.keys - before.keys).sorted(),
    modified = before.keys.intersect(after.keys).filter { before[it] != after[it] }.sorted(),
    removed = (before.keys - after.keys).sorted(),
)

enum class SnapshotPreviewSideState { TEXT, MISSING, LARGE, BINARY }

data class SnapshotPreviewSide(
    val state: SnapshotPreviewSideState,
    val text: String = "",
)

data class SnapshotFilePreview(
    val path: String,
    val old: SnapshotPreviewSide,
    val new: SnapshotPreviewSide,
)

data class SnapshotFilePreviewState(
    val first: ProjectSnapshot,
    val second: ProjectSnapshot,
    val path: String,
    val loading: Boolean = true,
    val preview: SnapshotFilePreview? = null,
    val error: String = "",
)

fun validSnapshotPreviewPath(path: String): Boolean =
    !path.endsWith("/") && ZipGuard.unsafeName(path, SNAPSHOT_ZIP_LIMITS) == null

private fun previewSide(state: String?, data: String?): SnapshotPreviewSide? {
    val b64 = data.orEmpty()
    return when (state) {
        "missing" -> if (b64.isEmpty()) SnapshotPreviewSide(SnapshotPreviewSideState.MISSING) else null
        "large" -> if (b64.isEmpty()) SnapshotPreviewSide(SnapshotPreviewSideState.LARGE) else null
        "ok" -> {
            val bytes = try { Base64.getDecoder().decode(b64) } catch (_: IllegalArgumentException) { return null }
            if (bytes.size > TimeMachineLimits.MAX_PREVIEW_BYTES) return null
            if (bytes.any { it == 0.toByte() }) return SnapshotPreviewSide(SnapshotPreviewSideState.BINARY)
            var control = 0
            for (b in bytes) {
                val v = b.toInt() and 0xff
                if (v < 0x09 || (v in 0x0e..0x1f)) control++
            }
            if (control * 100 > bytes.size * 2) return SnapshotPreviewSide(SnapshotPreviewSideState.BINARY)
            val decoded = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                return SnapshotPreviewSide(SnapshotPreviewSideState.BINARY)
            }
            SnapshotPreviewSide(SnapshotPreviewSideState.TEXT, decoded)
        }
        else -> null
    }
}

/** Parses the bounded OLD/NEW preview returned by project.sh tm-preview. Content is never logged. */
fun parseSnapshotFilePreview(text: String, path: String): SnapshotFilePreview? {
    if (!validSnapshotPreviewPath(path)) return null
    var started = false
    var ended = false
    var oldState: String? = null
    var oldData: String? = null
    var newState: String? = null
    var newData: String? = null
    for (line in text.lineSequence()) {
        if (line == "TM_PREVIEW") { started = true; continue }
        if (line == "TM_PREVIEW_END") { ended = true; continue }
        if (!started || ended) continue
        val p = line.split('\t')
        if (p.size != 3) continue
        when (p[0]) {
            "OLD" -> { oldState = p[1]; oldData = p[2] }
            "NEW" -> { newState = p[1]; newData = p[2] }
        }
    }
    if (!ended || oldState == null || newState == null) return null
    val old = previewSide(oldState, oldData) ?: return null
    val new = previewSide(newState, newData) ?: return null
    return SnapshotFilePreview(path, old, new)
}

enum class DiffSideKind { SAME, REMOVED, ADDED, EMPTY }

data class DiffLine(val number: Int, val text: String)

data class SideBySideRow(
    val left: DiffLine? = null,
    val right: DiffLine? = null,
    val leftKind: DiffSideKind = DiffSideKind.EMPTY,
    val rightKind: DiffSideKind = DiffSideKind.EMPTY,
    val collapsedCount: Int = 0,
)

data class SnapshotFileDiff(
    val rows: List<SideBySideRow>,
    val addedLines: Int,
    val removedLines: Int,
    val truncatedOld: Boolean,
    val truncatedNew: Boolean,
)

private sealed interface LineOp {
    data class Equal(val oldIndex: Int, val newIndex: Int) : LineOp
    data class Delete(val oldIndex: Int) : LineOp
    data class Insert(val newIndex: Int) : LineOp
}

private fun previewFileLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val parts = normalized.split('\n')
    return if (normalized.endsWith('\n')) parts.dropLast(1) else parts
}

/**
 * Pure side-by-side line diff for the file preview dialog. Removed lines stay on the left,
 * added lines on the right; unchanged runs longer than three lines around a change are collapsed.
 */
fun sideBySideDiff(
    oldText: String,
    newText: String,
    maxLines: Int = TimeMachineLimits.MAX_DIFF_LINES,
): SnapshotFileDiff {
    val oldAll = previewFileLines(oldText)
    val newAll = previewFileLines(newText)
    val truncatedOld = oldAll.size > maxLines
    val truncatedNew = newAll.size > maxLines
    val oldLines = if (truncatedOld) oldAll.take(maxLines) else oldAll
    val newLines = if (truncatedNew) newAll.take(maxLines) else newAll
    val n = oldLines.size
    val m = newLines.size
    val lcs = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            lcs[i][j] = if (oldLines[i] == newLines[j]) lcs[i + 1][j + 1] + 1
            else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
    }
    val ops = ArrayList<LineOp>(n + m)
    var i = 0
    var j = 0
    var added = 0
    var removed = 0
    while (i < n && j < m) {
        if (oldLines[i] == newLines[j]) {
            ops += LineOp.Equal(i, j); i++; j++
        } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
            ops += LineOp.Delete(i); removed++; i++
        } else {
            ops += LineOp.Insert(j); added++; j++
        }
    }
    while (i < n) { ops += LineOp.Delete(i); removed++; i++ }
    while (j < m) { ops += LineOp.Insert(j); added++; j++ }

    val raw = ArrayList<SideBySideRow>()
    var k = 0
    while (k < ops.size) {
        when (val op = ops[k]) {
            is LineOp.Equal -> {
                raw += SideBySideRow(
                    left = DiffLine(op.oldIndex + 1, oldLines[op.oldIndex]),
                    right = DiffLine(op.newIndex + 1, newLines[op.newIndex]),
                    leftKind = DiffSideKind.SAME,
                    rightKind = DiffSideKind.SAME,
                )
                k++
            }
            is LineOp.Delete, is LineOp.Insert -> {
                val dels = ArrayList<Int>()
                val ins = ArrayList<Int>()
                while (k < ops.size && ops[k] !is LineOp.Equal) {
                    when (val item = ops[k]) {
                        is LineOp.Delete -> dels += item.oldIndex
                        is LineOp.Insert -> ins += item.newIndex
                        is LineOp.Equal -> {}
                    }
                    k++
                }
                val count = maxOf(dels.size, ins.size)
                for (r in 0 until count) {
                    val d = dels.getOrNull(r)
                    val a = ins.getOrNull(r)
                    raw += SideBySideRow(
                        left = d?.let { DiffLine(it + 1, oldLines[it]) },
                        right = a?.let { DiffLine(it + 1, newLines[it]) },
                        leftKind = if (d != null) DiffSideKind.REMOVED else DiffSideKind.EMPTY,
                        rightKind = if (a != null) DiffSideKind.ADDED else DiffSideKind.EMPTY,
                    )
                }
            }
        }
    }

    val context = 3
    val keep = BooleanArray(raw.size)
    for (idx in raw.indices) {
        if (raw[idx].leftKind == DiffSideKind.REMOVED || raw[idx].rightKind == DiffSideKind.ADDED) {
            for (p in maxOf(0, idx - context)..minOf(raw.size - 1, idx + context)) keep[p] = true
        }
    }
    val rows = ArrayList<SideBySideRow>()
    var skipped = 0
    for (idx in raw.indices) {
        if (keep[idx]) {
            if (skipped > 0) { rows += SideBySideRow(collapsedCount = skipped); skipped = 0 }
            rows += raw[idx]
        } else {
            skipped++
        }
    }
    if (skipped > 0) rows += SideBySideRow(collapsedCount = skipped)
    return SnapshotFileDiff(rows, added, removed, truncatedOld, truncatedNew)
}

sealed interface TimeMachineSupport {
    data object Supported : TimeMachineSupport
    data class SafOnly(val sourceUri: String) : TimeMachineSupport
    data object MissingWorkspace : TimeMachineSupport
}

/**
 * Time Machine Phase 1 works on Termux-backed project folders and managed copies.
 * SAF-only folders need the existing Copy to Termux workflow first.
 */
fun timeMachineSupport(project: Project, workspace: ProjectWorkspace?): TimeMachineSupport {
    if (project.workspaceKind == "managed" || workspace?.kind == "managed") return TimeMachineSupport.Supported
    if (project.workspaceKind == "saf" || workspace?.kind == "saf") {
        val uri = workspace?.sourceUri.orEmpty()
        return if (uri.isNotEmpty()) TimeMachineSupport.SafOnly(uri) else TimeMachineSupport.MissingWorkspace
    }
    return TimeMachineSupport.Supported
}

fun snapshotTimeLabel(created: Long): String =
    if (created <= 0L) "" else SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(created))

/** "Today, 09:37" / "Yesterday, 18:20" for recent snapshots, otherwise the full date. */
fun snapshotDayLabel(created: Long, now: Long = System.currentTimeMillis()): String {
    if (created <= 0L) return ""
    val c = java.util.Calendar.getInstance().apply { timeInMillis = created }
    val n = java.util.Calendar.getInstance().apply { timeInMillis = now }
    val sameYear = c.get(java.util.Calendar.YEAR) == n.get(java.util.Calendar.YEAR)
    val sameDay = sameYear && c.get(java.util.Calendar.DAY_OF_YEAR) == n.get(java.util.Calendar.DAY_OF_YEAR)
    val yesterday = n.clone() as java.util.Calendar
    yesterday.add(java.util.Calendar.DAY_OF_YEAR, -1)
    val isYesterday = sameYear && c.get(java.util.Calendar.DAY_OF_YEAR) == yesterday.get(java.util.Calendar.DAY_OF_YEAR)
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(created))
    return when {
        sameDay -> "Today, $time"
        isYesterday -> "Yesterday, $time"
        else -> snapshotTimeLabel(created)
    }
}

/** Human-friendly title: the user's description when present, otherwise a dated snapshot label. */
fun snapshotTitle(snapshot: ProjectSnapshot): String {
    val description = snapshot.description.trim()
    if (description.startsWith(SAFETY_CHECKPOINT_PREFIX)) return "Safety checkpoint"
    if (description.isNotEmpty()) return description
    val whenText = snapshotDayLabel(snapshot.created)
    return if (whenText.isEmpty()) "Snapshot" else "Snapshot from $whenText"
}

const val SAFETY_CHECKPOINT_PREFIX = "Safety checkpoint before restoring "

fun snapshotDetail(snapshot: ProjectSnapshot): String {
    val description = snapshot.description.trim()
    return if (description.startsWith(SAFETY_CHECKPOINT_PREFIX)) {
        "Before restoring ${description.removePrefix(SAFETY_CHECKPOINT_PREFIX)}"
    } else ""
}

/** Real on-disk bytes for a snapshot folder, falling back to the archive size for older metadata. */
fun snapshotStoredBytes(snapshot: ProjectSnapshot): Long =
    if (snapshot.storedBytes > 0) snapshot.storedBytes else snapshot.archiveBytes

fun snapshotStorageUsed(snapshots: List<ProjectSnapshot>): Long = snapshots.sumOf { snapshotStoredBytes(it) }

/** Result of the last successful restore, used to offer an explicit Undo via its safety checkpoint. */
data class SnapshotUndo(
    val projectId: String,
    val restoredId: String,
    val safetyId: String,
    val restoredTitle: String,
)

fun snapshotStorageNearLimit(snapshots: List<ProjectSnapshot>): Boolean =
    snapshots.size >= TimeMachineLimits.MAX_SNAPSHOTS ||
        snapshotStorageUsed(snapshots) >= TimeMachineLimits.STORAGE_LIMIT_BYTES * 80 / 100

/** Approval requests for Time Machine mutations. Restore and delete are always HIGH risk. */
fun snapshotCreateRequest(app: String, project: Project): PermissionRequest =
    PermissionRequest(app = app, projectId = project.id, category = "project.snapshot", tool = "tm-create",
        target = project.termuxPath, risk = RiskLevel.MEDIUM, cwd = project.termuxPath)

fun snapshotDeleteRequest(app: String, project: Project, snapshotId: String): PermissionRequest =
    PermissionRequest(app = app, projectId = project.id, category = "project.snapshot.delete", tool = "tm-delete",
        target = "${project.termuxPath}\n$snapshotId", risk = RiskLevel.HIGH, cwd = project.termuxPath)

fun snapshotRestoreRequest(app: String, project: Project, snapshotId: String): PermissionRequest =
    PermissionRequest(app = app, projectId = project.id, category = "project.restore", tool = "tm-restore",
        target = "${project.termuxPath}\n$snapshotId", risk = RiskLevel.HIGH, cwd = project.termuxPath)
