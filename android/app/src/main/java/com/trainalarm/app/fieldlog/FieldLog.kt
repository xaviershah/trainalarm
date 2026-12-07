package com.trainalarm.app.fieldlog

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant

/** Where field-test lines go. */
interface FieldLogSink {
    fun log(line: String)
}

/**
 * Append-through, rotating text log for the field test (spec §4.5). Debug builds only create one.
 * A debug log must never break the poll or alarm path: every file operation swallows its failure and the
 * in-memory lines stay valid, so [contents] still shows a line whose disk write failed.
 */
class FieldLog(
    val file: File,
    private val maxLines: Int = 500,
    private val now: () -> Instant = { Instant.now() }
) : FieldLogSink {
    private val lines = ArrayDeque<String>()

    init {
        try {
            if (file.exists()) file.readLines().filter { it.isNotEmpty() }.takeLast(maxLines).forEach { lines.addLast(it) }
        } catch (_: Exception) {
            lines.clear()
        }
    }

    @Synchronized
    override fun log(line: String) {
        val stamped = "${FieldLogFormat.iso(now())} ${FieldLogFormat.sanitize(line)}"
        lines.addLast(stamped)
        if (lines.size > maxLines) {
            while (lines.size > maxLines) lines.removeFirst()
            rewrite(lines.joinToString("\n", postfix = "\n"))
        } else {
            try {
                file.appendText(stamped + "\n")
            } catch (_: Exception) {
            }
        }
    }

    @Synchronized fun contents(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        try {
            file.writeText("")
        } catch (_: Exception) {
        }
    }

    /** Writes a temp file next to the log, then moves it over the log, so a crash never leaves a half-written file. */
    private fun rewrite(text: String) {
        val tmp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        try {
            tmp.writeText(text)
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (_: Exception) {
            try {
                tmp.delete()
            } catch (_: Exception) {
            }
        }
    }
}
