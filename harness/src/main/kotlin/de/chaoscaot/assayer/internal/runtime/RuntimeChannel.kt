package de.chaoscaot.assayer.internal.runtime

import de.chaoscaot.assayer.internal.RemoteFailure
import de.chaoscaot.assayer.internal.Wire
import de.chaoscaot.assayer.internal.readPath
import de.chaoscaot.assayer.internal.writeFailure
import de.chaoscaot.assayer.internal.writeLongString
import de.chaoscaot.assayer.internal.writePath
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket

/** Server side of the [Wire] protocol. */
internal class RuntimeChannel(private val socket: Socket) : AutoCloseable {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

    fun hello() = send(Wire.HELLO) { writeInt(Wire.VERSION) }

    fun readRun(): List<SpecSelection> {
        val type = input.readInt()
        check(type == Wire.RUN) { "Expected RUN, got $type" }
        return List(input.readInt()) {
            SpecSelection(input.readUTF(), List(input.readInt()) { input.readPath() })
        }
    }

    fun started(path: List<String>) = send(Wire.STARTED) { writePath(path) }

    fun skipped(path: List<String>, reason: String) = send(Wire.SKIPPED) {
        writePath(path)
        writeUTF(reason)
    }

    fun finished(path: List<String>, status: Int, failure: Throwable?) = send(Wire.FINISHED) {
        writePath(path)
        writeInt(status)
        writeFailure(failure?.let { RemoteFailure.of(DuplicateClassHint.explain(it)) })
    }

    fun report(path: List<String>, key: String, value: String) = send(Wire.REPORT) {
        writePath(path)
        writeUTF(key)
        writeLongString(value)
    }

    fun done() = send(Wire.DONE) {}

    @Synchronized
    private fun send(type: Int, body: DataOutputStream.() -> Unit) {
        output.writeInt(type)
        output.body()
        output.flush()
    }

    override fun close() = socket.close()
}
