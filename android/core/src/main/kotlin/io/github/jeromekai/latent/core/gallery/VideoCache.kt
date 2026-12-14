package io.github.jeromekai.latent.core.gallery

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Only scratch files belonging to an abandoned AI edit are disposable. */
object VideoCache {
    private const val DAY_MS = 86_400_000L
    private val jobId = Regex("[0-9]{8}-[0-9]{6}-[0-9]{6}")
    private val frame = Regex("""frame-[0-9]+\.jpg(\.tmp)?""")

    data class Result(val files: Int, val bytes: Long, val errors: Int)

    /** In clear mode report only files successfully deleted. */
    @Synchronized
    fun scan(root: File, clear: Boolean = false, automatic: Boolean = false): Result {
        val edits = File(root, "video-edits")
        val queue = File(root, "queue")
        val cutoff = System.currentTimeMillis() - if (automatic) 7 * DAY_MS else DAY_MS
        var files = 0
        var bytes = 0L
        var errors = 0
        if (Files.isSymbolicLink(edits.toPath()) || Files.isSymbolicLink(queue.toPath())) {
            return Result(0, 0, 1)
        }
        if (Files.notExists(edits.toPath())) return Result(0, 0, 0)
        val folders = edits.listFiles() ?: return Result(0, 0, 1)
        for (folder in folders) {
            if (!jobId.matches(folder.name) || !Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            // A failed, damaged or unreadable record may still be retried.
            val pending = File(queue, "${folder.name}.json")
            val records = listOf(pending, File("${pending.path}.corrupt"), File("${pending.path}.tmp"))
            if (records.any { !Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }) continue
            val entries = folder.listFiles()
            if (entries == null) {
                errors++
                continue
            }
            for (file in entries) {
                if (file.name != "editing.mp4" && !frame.matches(file.name)) continue
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
                val modified = file.lastModified()
                if (modified <= 0 || modified >= cutoff) continue
                val size = file.length()
                if (clear && !file.delete()) {
                    errors++
                    continue
                }
                files++
                bytes += size
            }
            if (clear && folder.list()?.isEmpty() == true) folder.delete()
        }
        return Result(files, bytes, errors)
    }
}
