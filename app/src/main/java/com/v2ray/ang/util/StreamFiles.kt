package com.v2ray.ang.util

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * ME-009: bounded/atomic file helpers used by the UI entry points.
 *
 * The old code called `readText()` and `copyTo()` on the main thread. Besides blocking the UI, a
 * failed copy could leave a half-written file at the destination. Both helpers are plain JVM code
 * so they can be exercised with fake streams in a unit test.
 */
object StreamFiles {

    /** 10 MiB is far above any real config/subscription text and still bounds memory use. */
    const val DEFAULT_MAX_TEXT_BYTES = 10L * 1024L * 1024L

    class TooLargeException(val limit: Long) : IllegalStateException("input exceeds $limit bytes")

    /**
     * Reads UTF-8 text but refuses anything larger than [maxBytes].
     *
     * The limit is checked before allocating the full payload, so a huge/hostile file produces a
     * clear error instead of an OOM on the UI process.
     */
    fun readTextLimited(input: InputStream, maxBytes: Long = DEFAULT_MAX_TEXT_BYTES): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw TooLargeException(maxBytes)
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * Copies [input] to [target] through a sibling `.part-*` file and publishes it with an atomic
     * move. On any failure (or cancellation) the previous [target] is left untouched and the partial
     * file is removed.
     *
     * @param isActive consulted between chunks; a cancelled caller stops before publishing.
     */
    fun copyToAtomically(
        input: InputStream,
        target: File,
        maxBytes: Long? = null,
        isActive: () -> Boolean = { true },
    ): Long {
        val parent = target.absoluteFile.parentFile ?: throw IllegalArgumentException("target has no parent")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IllegalStateException("cannot create ${parent.absolutePath}")
        }
        val temp = File(parent, target.name + ".part-" + UUID.randomUUID())
        var published = false
        try {
            var total = 0L
            temp.outputStream().use { output: OutputStream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (!isActive()) throw java.util.concurrent.CancellationException("copy cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (maxBytes != null && total > maxBytes) throw TooLargeException(maxBytes)
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
            if (!isActive()) throw java.util.concurrent.CancellationException("copy cancelled")
            moveReplacing(temp, target)
            published = true
            return total
        } finally {
            if (!published) temp.delete()
        }
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            // Some file systems (or a target that already exists) reject ATOMIC_MOVE; a plain
            // replace still only publishes the fully-written temp file.
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
