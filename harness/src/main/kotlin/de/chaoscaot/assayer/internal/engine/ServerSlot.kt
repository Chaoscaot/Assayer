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
 * when the test JVM exits. A killed test JVM's server can outlive it for a moment, so a directory
 * also stays taken while the server recorded in `<dir>.pid` runs. This JVM's own servers are kept
 * apart by [held] instead: opening and closing a second channel on a file this JVM has locked would
 * release that lock on some systems. On a file system without locks (some network mounts), only
 * the servers of one test JVM are kept apart.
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
        const val DIR_PROPERTY = "assayer.serverDir"
        private val held = HashSet<File>()

        fun acquire(base: File): ServerSlot {
            // Canonical, so a build directory reached through a symlink names the same directories.
            val parent = base.absoluteFile.parentFile.apply { mkdirs() }.canonicalFile
            synchronized(held) {
                for (n in 1..MAX_SLOTS) {
                    val dir = File(parent, if (n == 1) base.name else "${base.name}-$n")
                    if (dir in held) continue
                    val channel = FileChannel.open(File(parent, "${dir.name}.lock").toPath(), CREATE, WRITE)
                    val lock = try {
                        channel.tryLock() ?: null.also { channel.close() }
                    } catch (_: OverlappingFileLockException) {
                        // Only when another class loader of this JVM holds it; [held] covers this one.
                        channel.close()
                        null
                    } catch (_: IOException) {
                        channel.close()
                        if (serverRunning(dir)) continue
                        held += dir
                        return ServerSlot(dir, null)
                    } ?: continue
                    if (serverRunning(dir)) {
                        lock.channel().close()
                        continue
                    }
                    held += dir
                    return ServerSlot(dir, lock)
                }
            }
            error("All $MAX_SLOTS Assayer server directories in $parent are in use by other test runs")
        }

        /** Records the server process running in [dir], for [serverRunning]. */
        fun recordServer(dir: File, process: Process) {
            File(dir.parentFile, "${dir.name}.pid").writeText(process.pid().toString())
        }

        /** Forgets the server of [dir] once it has exited, so a process that gets its id later can't hold the directory. */
        fun forgetServer(dir: File) {
            File(dir.parentFile, "${dir.name}.pid").delete()
        }

        /**
         * Whether the server last started in [dir] may still run, for example after its test JVM was
         * killed. When unsure it says yes, which only costs skipping one directory.
         */
        private fun serverRunning(dir: File): Boolean = runCatching {
            val pid = File(dir.parentFile, "${dir.name}.pid").takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: return false
            val process = ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive } ?: return false
            // An unrelated process may have got the same id later; the server's command line names
            // its directory. Start times would not do: clock changes shift them. The JDK reports only
            // the first 4 KB of a command line on Linux, so the directory is the first JVM option.
            val commandLine = process.info().commandLine().orElse(null) ?: return true
            "-D$DIR_PROPERTY=${dir.absolutePath} " in "$commandLine "
        }.getOrDefault(true)
    }
}
