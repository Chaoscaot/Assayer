package de.chaoscaot.assayer.internal.runtime

import de.chaoscaot.assayer.ContainerNode
import de.chaoscaot.assayer.Node
import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.TestBlock
import de.chaoscaot.assayer.TestContext
import de.chaoscaot.assayer.TestNode
import de.chaoscaot.assayer.internal.RemoteFailure
import de.chaoscaot.assayer.internal.Wire
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.bukkit.Bukkit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal data class SpecSelection(
    val className: String,
    val segment: Int,
    val testIndex: Int,
    val playerCount: Int,
    val enabledPlugins: List<String>,
    val testPaths: List<List<String>>,
)

/**
 * Where the next server picks up after `restartServer()`, the counters it continues and the
 * plugins that must be enabled on it again.
 */
internal data class Resume(
    val className: String,
    val segment: Int,
    val testIndex: Int,
    val playerCount: Int,
    val enabledPlugins: List<String>,
)

/** Executes selected tests on the main thread, depth first, reporting each node over [channel]. */
internal class TestRunner(
    private val runtime: HarnessRuntime,
    private val channel: RuntimeChannel,
    private val errors: ServerErrorCapture,
) {
    private var testIndex = 0

    /** Runs specs until none are left, or until one needs a server restart; then returns where to resume. */
    suspend fun run(): Resume? {
        while (true) {
            val selection = channel.next() ?: return null
            runSpec(selection)?.let { segment ->
                val enabled = Bukkit.getPluginManager().plugins.filter { it.isEnabled }.map { it.name }
                return Resume(selection.className, segment, testIndex, TestContext.playerCounter.get(), enabled)
            }
        }
    }

    /** Runs one segment of a spec. Returns the next segment when the server must restart first. */
    private suspend fun runSpec(selection: SpecSelection): Int? {
        val specPath = listOf(selection.className)
        val resumed = selection.segment > 0
        if (resumed) {
            // The world carries over, so origins and generated player names continue instead of repeating.
            testIndex = selection.testIndex
            TestContext.playerCounter.set(selection.playerCount)
        }
        val spec = try {
            Class.forName(selection.className, true, javaClass.classLoader).getDeclaredConstructor().newInstance() as PaperSpec
        } catch (t: Throwable) {
            if (!resumed) channel.started(specPath)
            channel.finished(specPath, Wire.STATUS_FAILED, t)
            return null
        }
        val selected = selection.testPaths.toSet()
        // Restarts only between segments that have selected tests, so a filtered run doesn't restart for nothing.
        val segments = spec.root.segments().filter { part -> part.any { isSelected(listOf(it.name), selected) } }
        val index = selection.segment
        if (resumed && index > segments.lastIndex) {
            channel.finished(specPath, Wire.STATUS_FAILED, IllegalStateException(
                "The spec has fewer restartServer() calls on the restarted server; register tests and restarts the same way every time",
            ))
            return null
        }
        if (resumed) {
            // onEnable failing makes Paper disable the plugin; tests would otherwise see a half-started plugin.
            val manager = Bukkit.getPluginManager()
            val disabled = selection.enabledPlugins.filter { manager.getPlugin(it)?.isEnabled != true }
            if (disabled.isNotEmpty()) {
                channel.finished(specPath, Wire.STATUS_FAILED, AssertionError(
                    "Plugins $disabled were enabled before restartServer() but not on the restarted server; " +
                        "see the server log for the error",
                ))
                return null
            }
        }
        val last = index >= segments.lastIndex
        val finished = runContainer(
            spec.root, specPath, emptyList(), selected,
            children = segments.getOrElse(index) { emptyList() }, first = !resumed, last = last,
        )
        return if (finished) null else index + 1
    }

    private fun isSelected(relative: List<String>, selected: Set<List<String>>) =
        selected.isEmpty() || selected.any { it.size >= relative.size && it.subList(0, relative.size) == relative }

    /**
     * Runs [children] of [node] with its hooks. Unless [first], the container was started on an
     * earlier server. Unless [last], it stays open for the next server when nothing failed, and
     * this returns false; a failed hook ends the container here instead.
     */
    private suspend fun runContainer(
        node: ContainerNode,
        path: List<String>,
        outer: List<ContainerNode>,
        selected: Set<List<String>>,
        children: List<Node> = node.children,
        first: Boolean = true,
        last: Boolean = true,
    ): Boolean {
        if (!node.enabled) {
            channel.skipped(path, "disabled")
            return true
        }
        if (first) channel.started(path)
        val chain = outer + node
        val ctx = newContext(path)
        var failure: Throwable? = runHooks(ctx, node.beforeAll, 60.seconds)
        if (failure == null) {
            for (child in children) {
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
        if (!last && failure == null) return false
        channel.finished(path, if (failure == null) Wire.STATUS_SUCCESSFUL else Wire.STATUS_FAILED, failure)
        return true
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
