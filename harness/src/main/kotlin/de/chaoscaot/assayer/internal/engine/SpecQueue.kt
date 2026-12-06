package de.chaoscaot.assayer.internal.engine

import org.junit.platform.engine.EngineExecutionListener
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.reporting.FileEntry
import org.junit.platform.engine.reporting.ReportEntry
import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * Specs waiting for a server. Each server takes the next one when it is free. With several
 * servers ([slowestFirst]), specs run longest first by the previous run's timings, so a slow spec
 * does not start last and keep one server busy after the others are done; specs without a timing
 * go first. A single server runs them in discovery order.
 */
internal class SpecQueue(specs: List<SpecDescriptor>, private val timingsFile: File, slowestFirst: Boolean) {
    private val previous: Map<String, Double> = loadTimings()
    private val pending = ArrayDeque(if (slowestFirst) specs.sortedByDescending { previous[it.className] ?: Double.MAX_VALUE } else specs)
    private val measured = ConcurrentHashMap<String, Double>()

    @Synchronized fun next(): SpecDescriptor? = pending.removeFirstOrNull()

    /** Removes and returns the specs no server took. */
    @Synchronized fun drain(): List<SpecDescriptor> = pending.toList().also { pending.clear() }

    fun recordDuration(spec: SpecDescriptor, seconds: Double) {
        measured[spec.className] = seconds
    }

    fun saveTimings() {
        if (measured.isEmpty()) return
        runCatching {
            val p = Properties()
            // Read again: a parallel fork may have saved its timings since this run started.
            (loadTimings() + measured).forEach { (k, v) -> p[k] = "%.3f".format(java.util.Locale.ROOT, v) }
            timingsFile.parentFile.mkdirs()
            // Parallel forks write this file too; replace it whole so nobody reads half of it.
            val tmp = File(timingsFile.parentFile, "${timingsFile.name}.${ProcessHandle.current().pid()}.tmp")
            try {
                tmp.writer().use { p.store(it, "Spec durations of the last Assayer run, used to start slow specs first") }
                replaceFile(tmp, timingsFile)
            } finally {
                tmp.delete()
            }
        }
    }

    private fun loadTimings(): Map<String, Double> = runCatching {
        val p = Properties().apply { java.nio.file.Files.newBufferedReader(timingsFile.toPath()).use { load(it) } }
        p.stringPropertyNames().mapNotNull { k -> p.getProperty(k).toDoubleOrNull()?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    private val SpecDescriptor.className: String get() = uniqueId.lastSegment.value
}

/** Serializes listener calls; each server reports from its own thread. */
internal class SynchronizedListener(private val delegate: EngineExecutionListener) : EngineExecutionListener {
    @Synchronized override fun dynamicTestRegistered(d: TestDescriptor) = delegate.dynamicTestRegistered(d)
    @Synchronized override fun executionSkipped(d: TestDescriptor, reason: String) = delegate.executionSkipped(d, reason)
    @Synchronized override fun executionStarted(d: TestDescriptor) = delegate.executionStarted(d)
    @Synchronized override fun executionFinished(d: TestDescriptor, result: TestExecutionResult) = delegate.executionFinished(d, result)
    @Synchronized override fun reportingEntryPublished(d: TestDescriptor, entry: ReportEntry) = delegate.reportingEntryPublished(d, entry)
    @Synchronized override fun fileEntryPublished(d: TestDescriptor, entry: FileEntry) = delegate.fileEntryPublished(d, entry)
}

/**
 * Moves [tmp] over [target] in one step where the file system allows it, so a reader in another
 * JVM sees the old or the new file, never none.
 */
internal fun replaceFile(tmp: File, target: File) {
    try {
        java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
        java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}
