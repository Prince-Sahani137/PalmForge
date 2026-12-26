package dev.aienv

import java.util.Locale

/** Configurable limits for archives received by PalmForge. */
data class ZipLimits(
    val maxEntries: Int = 2000,
    val maxEntryBytes: Long = 2_000_000L,
    val maxTotalBytes: Long = 12_000_000L,
    val maxCompressionRatio: Double = 100.0,
    val maxDepth: Int = 20,
    val maxNameLength: Int = 1024,
    val maxSegmentLength: Int = 255,
)

/**
 * Pure JVM ZIP central-directory validator. It checks every entry before extraction:
 * path traversal / absolute paths / backslashes / control characters / `.git`, symlinks and
 * special files, duplicates (case-insensitively), file-vs-directory conflicts, entry count,
 * nesting depth, per-entry and total uncompressed size, compression ratio bombs, encryption and
 * unsupported compression methods. Unsupported ZIP64 is rejected conservatively.
 */
object ZipGuard {
    private const val EOCD_SIG = 0x06054b50
    private const val CD_SIG = 0x02014b50
    private const val LOCAL_SIG = 0x04034b50

    fun inspect(bytes: ByteArray, limits: ZipLimits = ZipLimits()): String? {
        if (bytes.size < 22) return "Archive is empty or truncated."
        val eocd = findEocd(bytes) ?: return "Not a valid ZIP archive."
        val totalEntries = u16(bytes, eocd + 10)
        val cdSize = u32(bytes, eocd + 12)
        val cdOffset = u32(bytes, eocd + 16)
        val commentLen = u16(bytes, eocd + 20)
        if (eocd + 22 + commentLen != bytes.size) return "Invalid ZIP end record."
        if (totalEntries == 0xFFFF || cdSize == 0xFFFF_FFFFL || cdOffset == 0xFFFF_FFFFL) return "ZIP64 archives are not supported."
        if (totalEntries == 0) return "Archive contains no entries."
        if (totalEntries > limits.maxEntries) return "Archive has too many entries."
        if (cdOffset < 0 || cdSize < 0 || cdOffset + cdSize > eocd || cdOffset + cdSize != eocd.toLong()) return "Invalid ZIP central directory."
        if (cdSize == 0L) return "Archive contains no entries."

        val files = HashSet<String>()
        val dirs = HashSet<String>()
        var pos = cdOffset.toInt()
        val end = (cdOffset + cdSize).toInt()
        var seen = 0
        var fileEntries = 0
        var totalBytes = 0L
        while (seen < totalEntries) {
            if (pos < 0 || pos + 46 > end || pos + 46 > bytes.size) return "Truncated ZIP central directory."
            if (u32(bytes, pos) != CD_SIG.toLong()) return "Invalid ZIP central directory entry."
            val madeBy = u16(bytes, pos + 4)
            val flags = u16(bytes, pos + 8)
            val method = u16(bytes, pos + 10)
            val compressed = u32(bytes, pos + 20)
            val uncompressed = u32(bytes, pos + 24)
            val nameLen = u16(bytes, pos + 28)
            val extraLen = u16(bytes, pos + 30)
            val commentLenEntry = u16(bytes, pos + 32)
            val external = u32(bytes, pos + 38)
            val localOffset = u32(bytes, pos + 42)
            val next = pos + 46 + nameLen + extraLen + commentLenEntry
            if (nameLen <= 0 || next > end || pos + 46 + nameLen > bytes.size) return "Invalid ZIP entry name."
            if ((flags and 0x0001) != 0) return "Encrypted ZIP entries are not allowed."
            if (method != 0 && method != 8) return "Unsupported ZIP compression method."
            if (localOffset < 0 || localOffset + 30 > cdOffset || localOffset + 30 > bytes.size) return "Invalid ZIP local header offset."
            if (u32(bytes, localOffset.toInt()) != LOCAL_SIG.toLong()) return "Invalid ZIP local header."

            val rawName = String(bytes, pos + 46, nameLen, Charsets.UTF_8)
            val nameError = unsafeName(rawName, limits)
            if (nameError != null) return nameError
            var isDir = rawName.endsWith("/")
            val fileType = if ((madeBy ushr 8) == 3) ((external ushr 16) and 0xF000L) else 0L
            if (fileType != 0L) {
                when (fileType) {
                    0x4000L -> if (!rawName.endsWith("/")) return "Archive entry type does not match its name."
                    0x8000L -> if (rawName.endsWith("/")) return "Archive entry type does not match its name."
                    0xA000L -> return "Archive contains a symbolic link."
                    else -> return "Archive contains a special file."
                }
            }
            if (rawName.endsWith("/")) isDir = true
            val normalized = rawName.removeSuffix("/")
            val parts = normalized.split('/')
            if (parts.size > limits.maxDepth) return "Archive path is nested too deeply."
            val key = normalized.lowercase(Locale.ROOT)
            if (key in files || key in dirs) return "Archive contains duplicate entries."
            if (isDir) {
                if (key in files) return "Archive has a file/directory conflict."
                if (files.any { it.startsWith("$key/") }) return "Archive has a file/directory conflict."
                dirs += key
            } else {
                var prefix = ""
                for (i in 0 until parts.size - 1) {
                    prefix = if (i == 0) parts[0].lowercase(Locale.ROOT) else "$prefix/${parts[i].lowercase(Locale.ROOT)}"
                    if (prefix in files) return "Archive has a file/directory conflict."
                }
                if (dirs.any { it.startsWith("$key/") } || files.any { it.startsWith("$key/") }) return "Archive has a file/directory conflict."
                files += key
                fileEntries++
            }
            if (uncompressed > limits.maxEntryBytes) return "Archive entry is too large."
            totalBytes += uncompressed
            if (totalBytes > limits.maxTotalBytes) return "Archive expands beyond the allowed total size."
            if (uncompressed > 0 && compressed == 0L) return "Archive entry has an invalid compressed size."
            if (uncompressed > 65_536L && compressed > 0 && uncompressed.toDouble() / compressed.toDouble() > limits.maxCompressionRatio) {
                return "Archive entry has a suspicious compression ratio."
            }
            pos = next
            seen++
        }
        if (pos != end) return "ZIP central directory size does not match its entries."
        if (fileEntries == 0) return "Archive contains no files."
        return null
    }

    /** Validates one entry name and returns an error message, or null if safe. */
    fun unsafeName(name: String, limits: ZipLimits = ZipLimits()): String? {
        if (name.isEmpty()) return "Archive contains an empty entry name."
        if (name.length > limits.maxNameLength) return "Archive entry name is too long."
        if (name.any { it.code < 0x20 || it.code == 0x7f }) return "Archive entry name contains control characters."
        if (name.startsWith("/") || name.contains('\\')) return "Archive entry has an absolute or invalid path."
        if (name.contains(':')) return "Archive entry has an invalid path."
        val check = if (name.endsWith("/")) name.dropLast(1) else name
        if (check.isEmpty()) return "Archive contains an invalid entry name."
        val parts = check.split('/')
        if (parts.size > limits.maxDepth) return "Archive path is nested too deeply."
        for (part in parts) {
            if (part.isEmpty() || part == "." || part == "..") return "Archive entry attempts path traversal."
            if (part.length > limits.maxSegmentLength) return "Archive entry path segment is too long."
            if (part.equals(".git", ignoreCase = true)) return "Archive entries may not write into .git."
        }
        return null
    }

    private fun findEocd(bytes: ByteArray): Int? {
        val min = maxOf(0, bytes.size - 22 - 65535)
        for (i in bytes.size - 22 downTo min) {
            if (u32(bytes, i) == EOCD_SIG.toLong() && i + 22 + u16(bytes, i + 20) == bytes.size) return i
        }
        return null
    }

    private fun u16(bytes: ByteArray, off: Int): Int =
        (bytes[off].toInt() and 0xff) or ((bytes[off + 1].toInt() and 0xff) shl 8)

    private fun u32(bytes: ByteArray, off: Int): Long =
        (bytes[off].toLong() and 0xff) or
            ((bytes[off + 1].toLong() and 0xff) shl 8) or
            ((bytes[off + 2].toLong() and 0xff) shl 16) or
            ((bytes[off + 3].toLong() and 0xff) shl 24)
}
