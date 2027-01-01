package com.lotus.homedrop

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as DC
import android.provider.DocumentsContract.Document as Doc
import java.io.OutputStream
import java.text.Normalizer
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A browser transfer is deliberately not included in "select all devices". */
internal const val WEB_PICKUP = "@web"

internal data class SendTarget(val id: String, val label: String)

internal fun outgoing(devices: List<RegisteredDevice>, self: String): List<RegisteredDevice> =
    devices
        .filter {
            !it.isSelf &&
                it.linked &&
                it.deviceId.isNotBlank() &&
                it.deviceId != self &&
                it.deviceId != WEB_PICKUP
        }
        .distinctBy { it.deviceId }

internal fun destinations(ids: Set<String>, peers: List<RegisteredDevice>): List<SendTarget> {
    if (ids == setOf(WEB_PICKUP)) return listOf(SendTarget("", "网页取件"))
    if (ids.isEmpty() || WEB_PICKUP in ids) return emptyList()
    val targets =
        peers
            .filter { it.deviceId in ids && it.linked && !it.isSelf && it.deviceId.isNotBlank() }
            .distinctBy { it.deviceId }
            .map { SendTarget(it.deviceId, it.name) }
    return if (targets.size == ids.size) targets else emptyList()
}

internal data class Selection(val files: List<Uri>, val tree: Uri? = null) {
    val archive
        get() = tree != null || files.size > 1

    val hasInput
        get() = if (tree == null) files.isNotEmpty() else files.isEmpty()
}

private val datePattern = DateTimeFormatter.ofPattern("yy.MM.dd", Locale.ROOT)
private val encodedPath = Regex("(?i)%2e|%2f|%5c")
private val windowsReserved = Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?")

private fun truncateUtf8(value: String, limit: Int): String {
    var bytes = 0
    var i = 0
    while (i < value.length) {
        val n = value.codePointAt(i)
        bytes +=
            when {
                n <= 127 -> 1
                n <= 2047 -> 2
                n <= 65535 -> 3
                else -> 4
            }
        if (bytes > limit) break
        i += Character.charCount(n)
    }
    return value.substring(0, i)
}

private fun leaf(value: String, limit: Int = 200): String {
    val name =
        Normalizer.normalize(value, Normalizer.Form.NFC)
            .replace(encodedPath, "_")
            .map {
                if (
                    it.isISOControl() ||
                        it in "/\\:*?\"<>|" ||
                        it in '\u202A'..'\u202E' ||
                        it in '\u2066'..'\u2069'
                )
                    '_'
                else it
            }
            .joinToString("")
            .trim()
            .trimEnd('.', ' ')
            .trim()
            .ifBlank { "file" }
    val dot = name.lastIndexOf('.')
    val ext = if (dot > 0 && name.length - dot <= 15) name.substring(dot) else ""
    val stem = truncateUtf8(name.dropLast(ext.length), limit - ext.toByteArray().size)
    val part = (stem + ext).trimEnd('.', ' ').ifBlank { "file" }
    return segment(if (windowsReserved.matches(part)) "_$part" else part)
}

internal fun archiveName(sender: String, target: SendTarget, date: LocalDate): String {
    val suffix = if (target.id.isEmpty()) "_网页取件" else "->" + leaf(target.label, 98)
    return leaf(sender, 98) + suffix + "_" + date.format(datePattern) + ".zip"
}

private class EntryNames {
    private val used = hashSetOf<String>()
    private val next = hashMapOf<String, Int>()

    fun unique(raw: String): String {
        val original = leaf(raw)
        val key = original.lowercase(Locale.ROOT)
        if (used.add(key)) return original
        val dot = original.lastIndexOf('.').takeIf { it > 0 } ?: original.length
        var n = next[key] ?: 2
        var result: String
        do {
            result = original.take(dot) + " (" + (n++) + ")" + original.drop(dot)
        } while (!used.add(result.lowercase(Locale.ROOT)))
        next[key] = n
        return result
    }
}

/** Write straight into the one private resumable payload. No ZIP in shared storage or cache. */
internal fun Selection.writeTo(c: Context, output: OutputStream, checkActive: () -> Unit): String? {
    require(
        hasInput &&
            files.all { it.scheme == "content" } &&
            (tree == null || tree.scheme == "content")
    )
    val cr = c.contentResolver
    val buffer = ByteArray(128 * 1024)
    fun copy(uri: Uri, size: Long, dest: OutputStream) {
        checkActive()
        checkNotNull(cr.openInputStream(uri)).use { input ->
            var total = 0L
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                check(count > 0)
                dest.write(buffer, 0, count)
                total += count
            }
            check(size < 0 || total == size) { "文件已变化，请重新选择" }
        }
    }
    if (!archive) {
        val uri = files.single()
        val (name, size) = queryNameAndSize(c, uri)
        copy(uri, size, output)
        return name.ifBlank { "file" }
    }
    // The owner must fsync its file descriptor after the ZIP central directory is complete.
    val sink =
        object : java.io.FilterOutputStream(output) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

            override fun close() = flush()
        }
    ZipOutputStream(sink.buffered(128 * 1024)).use { zip ->
        zip.setLevel(1)
        fun add(uri: Uri, path: String, size: Long) {
            zip.putNextEntry(ZipEntry(path))
            copy(uri, size, zip)
            zip.closeEntry()
        }
        if (tree == null) {
            val names = EntryNames()
            for (uri in files) {
                checkActive()
                val (name, size) = queryNameAndSize(c, uri)
                add(uri, names.unique(name), size)
            }
        } else {
            val seen = hashSetOf<String>()
            fun directory(id: String, prefix: String, depth: Int) {
                check(depth <= 64 && seen.add(id))
                checkActive()
                zip.putNextEntry(ZipEntry("$prefix/"))
                zip.closeEntry()
                val fields =
                    arrayOf(
                        Doc.COLUMN_DOCUMENT_ID,
                        Doc.COLUMN_DISPLAY_NAME,
                        Doc.COLUMN_MIME_TYPE,
                        Doc.COLUMN_SIZE,
                    )
                val children = DC.buildChildDocumentsUriUsingTree(tree, id)
                val names = EntryNames()
                checkNotNull(cr.query(children, fields, null, null)).use { rows ->
                    while (rows.moveToNext()) {
                        checkActive()
                        val child = checkNotNull(rows.getString(0))
                        val path = prefix + "/" + names.unique(rows.getString(1) ?: "file")
                        if (rows.getString(2) == Doc.MIME_TYPE_DIR)
                            directory(child, path, depth + 1)
                        else
                            add(
                                DC.buildDocumentUriUsingTree(tree, child),
                                path,
                                if (rows.isNull(3)) -1 else rows.getLong(3),
                            )
                    }
                    check(
                        !rows.extras.getBoolean(DC.EXTRA_LOADING) &&
                            !rows.extras.containsKey(DC.EXTRA_ERROR)
                    )
                }
            }
            val rootId = DC.getTreeDocumentId(tree)
            val rootUri = DC.buildDocumentUriUsingTree(tree, rootId)
            directory(rootId, leaf(queryNameAndSize(c, rootUri).first), 0)
        }
    }
    return null
}
