package de.chaoscaot.assayer.internal

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Binary protocol between the JUnit engine (Gradle test JVM) and the harness plugin (server JVM).
 * Paths are `[specClassName, container..., testName]`.
 */
internal object Wire {
    const val VERSION = 3

    // runtime -> engine
    const val HELLO = 1
    const val STARTED = 2
    const val FINISHED = 3
    const val SKIPPED = 4
    const val DONE = 5
    const val REPORT = 6
    /** Asks for the next spec to run; the engine answers [SPEC] or [END]. */
    const val NEXT = 7
    /**
     * The server stops for `restartServer()`; the next server resumes the spec (class name) at
     * the segment (int) that follows, with the test index and player count (ints) it reached so
     * origins and generated names don't repeat, and the plugins enabled before (string list).
     * Sent instead of [DONE].
     */
    const val RESTART = 8

    // engine -> runtime
    /**
     * A spec to run: class name, segment to start at (0 unless resumed after a restart), test
     * index and player count to continue from and plugins that must be enabled (used when
     * resumed), test paths.
     */
    const val SPEC = 100
    const val END = 101

    const val STATUS_SUCCESSFUL = 0
    const val STATUS_FAILED = 1
    const val STATUS_ABORTED = 2
}

/** A throwable flattened for transport, since exception classes may not exist on the other side. */
internal data class RemoteFailure(
    val className: String,
    val message: String?,
    val expected: String?,
    val actual: String?,
    val stack: List<StackTraceElement>,
    val cause: RemoteFailure?,
) {
    companion object {
        fun of(t: Throwable, depth: Int = 0): RemoteFailure {
            val (expected, actual) = expectedActual(t)
            return RemoteFailure(
                className = t.javaClass.name,
                message = t.message,
                expected = expected,
                actual = actual,
                stack = t.stackTrace.toList(),
                cause = t.cause?.takeIf { depth < 8 && it !== t }?.let { of(it, depth + 1) },
            )
        }

        /** Reads expected/actual from our own assertion error or from opentest4j's, without linking to it. */
        private fun expectedActual(t: Throwable): Pair<String?, String?> {
            if (t is de.chaoscaot.assayer.HarnessAssertionError) return t.expected to t.actual
            return runCatching {
                val m = t.javaClass.getMethod("isExpectedDefined")
                if (m.invoke(t) != true) return null to null
                fun value(name: String): String? {
                    val vw = t.javaClass.getMethod(name).invoke(t) ?: return null
                    return vw.javaClass.getMethod("getStringRepresentation").invoke(vw) as String?
                }
                value("getExpected") to value("getActual")
            }.getOrDefault(null to null)
        }
    }
}

internal fun DataOutputStream.writePath(path: List<String>) {
    writeInt(path.size)
    path.forEach { writeUTF(it) }
}

internal fun DataInputStream.readPath(): List<String> = List(readInt()) { readUTF() }

internal fun DataOutputStream.writeNullableString(s: String?) {
    writeBoolean(s != null)
    if (s != null) writeLongString(s)
}

internal fun DataInputStream.readNullableString(): String? = if (readBoolean()) readLongString() else null

/** writeUTF is limited to 64 KiB; assertion messages can be longer. */
internal fun DataOutputStream.writeLongString(s: String) {
    val bytes = s.toByteArray(Charsets.UTF_8)
    writeInt(bytes.size)
    write(bytes)
}

internal fun DataInputStream.readLongString(): String = String(ByteArray(readInt()).also { readFully(it) }, Charsets.UTF_8)

internal fun DataOutputStream.writeFailure(f: RemoteFailure?) {
    writeBoolean(f != null)
    if (f == null) return
    writeUTF(f.className)
    writeNullableString(f.message)
    writeNullableString(f.expected)
    writeNullableString(f.actual)
    writeInt(f.stack.size)
    f.stack.forEach {
        writeUTF(it.className)
        writeUTF(it.methodName)
        writeNullableString(it.fileName)
        writeInt(it.lineNumber)
    }
    writeFailure(f.cause)
}

internal fun DataInputStream.readFailure(): RemoteFailure? {
    if (!readBoolean()) return null
    val className = readUTF()
    val message = readNullableString()
    val expected = readNullableString()
    val actual = readNullableString()
    val stack = List(readInt()) { StackTraceElement(readUTF(), readUTF(), readNullableString(), readInt()) }
    return RemoteFailure(className, message, expected, actual, stack, readFailure())
}
