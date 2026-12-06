package de.chaoscaot.assayer.internal.runtime

import de.chaoscaot.assayer.ContainerNode
import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.TestBlock
import de.chaoscaot.assayer.TestContext
import de.chaoscaot.assayer.TestNode
import de.chaoscaot.assayer.internal.RemoteFailure
import de.chaoscaot.assayer.internal.Wire
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal data class SpecSelection(val className: String, val testPaths: List<List<String>>)

/** Executes selected tests on the main thread, depth first, reporting each node over [channel]. */
internal class TestRunner(
    private val runtime: HarnessRuntime,
    private val channel: RuntimeChannel,
    private val errors: ServerErrorCapture,
) {
    private var testIndex = 0

    suspend fun run() {
        while (true) runSpec(channel.next() ?: return)
    }

    private suspend fun runSpec(selection: SpecSelection) {
        val specPath = listOf(selection.className)
        val spec = try {
            Class.forName(selection.className, true, javaClass.classLoader).getDeclaredConstructor().newInstance() as PaperSpec
        } catch (t: Throwable) {
            channel.started(specPath)
            channel.finished(specPath, Wire.STATUS_FAILED, t)
            return
        }
        val selected = selection.testPaths.toSet()
        runContainer(spec.root, specPath, emptyList(), selected)
    }

    private fun isSelected(relative: List<String>, selected: Set<List<String>>) =
        selected.isEmpty() || selected.any { it.size >= relative.size && it.subList(0, relative.size) == relative }

    private suspend fun runContainer(node: ContainerNode, path: List<String>, outer: List<ContainerNode>, selected: Set<List<String>>) {
        if (!node.enabled) {
            channel.skipped(path, "disabled")
            return
        }
        channel.started(path)
        val chain = outer + node
        val ctx = newContext(path)
        var failure: Throwable? = runHooks(ctx, node.beforeAll, 60.seconds)
        if (failure == null) {
            for (child in node.children) {
                val relative = path.drop(1) + child.name
                if (!isSelected(relative, selected)) continue
                when (child) {
                    is ContainerNode -> runContainer(child, path + child.name, chain, selected)
                    is TestNode -> runTest(child, path + child.name, chain)
                }
            }
        }
        failure = failure.merge(runHooks(ctx, node.afterAll, 60.seconds)).merge(ctx.runCleanups())
        FastTicks.reset()
        channel.finished(path, if (failure == null) Wire.STATUS_SUCCESSFUL else Wire.STATUS_FAILED, failure)
    }

    private suspend fun runTest(test: TestNode, path: List<String>, chain: List<ContainerNode>) {
        if (!test.enabled) {
            channel.skipped(path, "disabled")
            return
        }
        channel.started(path)
        val ctx = newContext(path)
        errors.drain()
        errors.active = true
        var failure: Throwable? = null
        try {
            withTimeout(test.timeout) {
                for (c in chain) for (hook in c.beforeEach) hook(ctx)
                test.block(ctx)
            }
        } catch (e: TimeoutCancellationException) {
            failure = AssertionError("Test timed out after ${test.timeout}")
        } catch (t: Throwable) {
            failure = t
        }
        for (c in chain.reversed()) failure = failure.merge(runHooks(ctx, c.afterEach, 30.seconds))
        failure = failure.merge(ctx.runCleanups())
        FastTicks.reset()
        errors.active = false
        val serverErrors = errors.drain()
        if (failure == null && serverErrors.isNotEmpty() && !ctx.serverErrorsAllowed) {
            val (message, cause) = serverErrors.first()
            failure = ServerErrorException("The server logged an uncaught exception during the test: $message", cause)
            serverErrors.drop(1).forEach { failure.addSuppressed(it.second) }
        }
        channel.finished(path, if (failure == null) Wire.STATUS_SUCCESSFUL else Wire.STATUS_FAILED, failure)
    }

    private suspend fun runHooks(ctx: TestContext, hooks: List<TestBlock>, timeout: Duration): Throwable? {
        if (hooks.isEmpty()) return null
        return try {
            withTimeout(timeout) { hooks.forEach { it(ctx) } }
            null
        } catch (e: TimeoutCancellationException) {
            AssertionError("Hook timed out after $timeout")
        } catch (t: Throwable) {
            t
        }
    }

    private fun newContext(path: List<String>) = TestContext(
        testPath = (listOf(path.first().substringAfterLast('.')) + path.drop(1)).joinToString(" > "),
        runtime = runtime,
        reporter = { key, value -> channel.report(path, key, value) },
        testIndex = testIndex++,
    )

    private fun Throwable?.merge(other: Throwable?): Throwable? = when {
        this == null -> other
        other == null -> this
        else -> also { addSuppressed(other) }
    }
}
