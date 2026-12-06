package de.chaoscaot.assayer.internal.engine

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

/**
 * A server directory one server holds while it runs. Each server takes the first free one of
 * `server`, `server-2`, `server-3`, ... next to the configured directory, so the servers of
 * parallel Gradle forks and of test runs started at the same time never share a directory.
 *
 * Another process's server is kept out by a lock on `<dir>.lock`, which the operating system drops
 * when the test JVM exits. This JVM's own servers are kept apart by [held] instead: opening and
 * closing a second channel on a file this JVM has locked would release that lock on some systems.
 */
internal class ServerSlot private constructor(val dir: File, private val lock: FileLock?) : AutoCloseable {
    override fun close() {
        try {
            lock?.channel()?.close()
        } finally {
            synchronized(held) { held -= dir }
        }
    }

    companion object {
        private const val MAX_SLOTS = 64
        private val held = HashSet<File>()

        fun acquire(base: File): ServerSlot {
            val parent = base.absoluteFile.parentFile.apply { mkdirs() }
            synchronized(held) {
                for (n in 1..MAX_SLOTS) {
                    val dir = if (n == 1) base.absoluteFile else File(parent, "${base.name}-$n")
                    if (dir in held) continue
                    val channel = FileChannel.open(File(parent, "${dir.name}.lock").toPath(), CREATE, WRITE)
                    val lock = try {
                        channel.tryLock() ?: null.also { channel.close() }
                    } catch (_: OverlappingFileLockException) {
                        channel.close()
                        null
                    } catch (_: IOException) {
                        // A file system without locks (some network mounts): only this JVM's servers are kept apart.
                        channel.close()
                        held += dir
                        return ServerSlot(dir, null)
                    } ?: continue
                    held += dir
                    return ServerSlot(dir, lock)
                }
            }
            error("All $MAX_SLOTS Assayer server directories in $parent are in use by other test runs")
        }
    }
}
