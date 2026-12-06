package de.chaoscaot.assayer

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A test body or hook. It runs on the server main thread and may suspend (e.g. to wait for ticks). */
typealias TestBlock = suspend TestContext.() -> Unit

/** Marks DSL receivers so nested scopes cannot accidentally call outer-scope builders. */
@DslMarker
annotation class AssayerDsl

/**
 * Base class for test specs that run inside a real Paper server.
 *
 * ```kotlin
 * class ShopSpec : PaperSpec({
 *     tags(Tags.E2E)
 *
 *     describe("/shop") {
 *         test("opens the shop for players") {
 *             val alice = player("Alice")
 *             alice.command("shop")
 *             alice.openInventory.title().plainText() shouldBe "Shop"
 *         }
 *     }
 * })
 * ```
 *
 * The constructor block only *registers* tests. It also runs in the Gradle test JVM during
 * discovery, where no server exists, so do not touch Bukkit APIs outside `test {}` and hook blocks.
 */
abstract class PaperSpec(body: ContainerScope.() -> Unit = {}) :
    ContainerScope(ContainerNode("<root>", emptySet(), enabled = true)) {
    internal val root: ContainerNode get() = node

    init {
        body()
    }
}

/**
 * Common tag names; these are just conventions the docs use. Any other tag must be a valid JUnit
 * tag: after surrounding whitespace is stripped, not blank and free of whitespace, ISO control
 * characters and `, ( ) & | !`. An invalid tag fails test discovery for the whole run.
 */
object Tags {
    const val UNIT = "unit"
    const val INTEGRATION = "integration"
    const val E2E = "e2e"
    const val PERFORMANCE = "performance"
    const val SLOW = "slow"
}

@AssayerDsl
open class ContainerScope internal constructor(internal val node: ContainerNode) {

    /** Registers a test. [timeout] is wall-clock time, including any ticks the test waits for. */
    fun test(
        name: String,
        vararg tags: String,
        timeout: Duration = 30.seconds,
        enabled: Boolean = true,
        block: TestBlock,
    ) {
        node.add(TestNode(name, tags.toSet(), enabled, timeout, block))
    }

    /** Alias for [test], for "it should ..." phrasing. */
    fun it(name: String, vararg tags: String, timeout: Duration = 30.seconds, block: TestBlock) =
        test(name, *tags, timeout = timeout, block = block)

    /** Registers a disabled test that is reported as skipped. */
    fun xtest(name: String, vararg tags: String, block: TestBlock) = test(name, *tags, enabled = false, block = block)

    /** Groups tests. Hooks registered inside apply to every nested test. */
    fun context(name: String, vararg tags: String, enabled: Boolean = true, body: ContainerScope.() -> Unit) {
        val child = ContainerNode(name, tags.toSet(), enabled)
        node.add(child)
        ContainerScope(child).body()
    }

    fun describe(name: String, vararg tags: String, body: ContainerScope.() -> Unit) = context(name, *tags, body = body)
    fun xcontext(name: String, vararg tags: String, body: ContainerScope.() -> Unit) =
        context(name, *tags, enabled = false, body = body)

    /** Data-driven tests: registers one test per row, named by [name]. */
    fun <T> withData(rows: Iterable<T>, name: (T) -> String = { it.toString() }, vararg tags: String, block: suspend TestContext.(T) -> Unit) {
        for (row in rows) test(name(row), *tags) { block(row) }
    }

    fun <T> withData(vararg rows: T, name: (T) -> String = { it.toString() }, block: suspend TestContext.(T) -> Unit) =
        withData(rows.asIterable(), name, block = block)

    /** Adds tags to this container (and so to every test inside it). */
    fun tags(vararg tags: String) {
        node.tags += tags
    }

    /**
     * Stops the server between the tests registered before and after this call and starts it
     * again in the same directory: plugins go through a real `onDisable` and `onEnable`, and the
     * world and plugin data stay. Only at the top level of a spec. Each restart costs a server
     * start. Values in the spec body don't survive it; the server's files do. The spec's own
     * `beforeAll` and `afterAll` run again on each server. A restart is left out when no selected
     * test comes before it or none comes after it.
     */
    fun restartServer() {
        check(node.parent == null) { "restartServer() must be called at the top level of a spec, not inside '${node.name}'" }
        node.restartPoints += node.children.size
    }

    fun beforeAll(block: TestBlock) { node.beforeAll += block }
    fun afterAll(block: TestBlock) { node.afterAll += block }
    fun beforeEach(block: TestBlock) { node.beforeEach += block }
    fun afterEach(block: TestBlock) { node.afterEach += block }
}

internal sealed class Node(val name: String, tags: Set<String>, val enabled: Boolean) {
    val tags: MutableSet<String> = tags.toMutableSet()
    var parent: ContainerNode? = null

    /** Segments from the spec root down to this node, excluding the synthetic root. */
    val path: List<String>
        get() = generateSequence(this) { it.parent }.filter { it.parent != null }.map { it.name }.toList().reversed()

    val effectiveTags: Set<String>
        get() = generateSequence(this) { it.parent }.flatMap { it.tags }.toSet()

    val effectivelyEnabled: Boolean
        get() = generateSequence(this) { it.parent }.all { it.enabled }
}

internal class ContainerNode(name: String, tags: Set<String>, enabled: Boolean) : Node(name, tags, enabled) {
    val children = mutableListOf<Node>()
    val beforeAll = mutableListOf<TestBlock>()
    val afterAll = mutableListOf<TestBlock>()
    val beforeEach = mutableListOf<TestBlock>()
    val afterEach = mutableListOf<TestBlock>()
    /** Indexes into [children] where the server restarts, from [ContainerScope.restartServer]. */
    val restartPoints = mutableListOf<Int>()

    /** [children] split at [restartPoints]; each part runs on its own server start. */
    fun segments(): List<List<Node>> =
        (listOf(0) + restartPoints + children.size).zipWithNext { from, to -> children.subList(from, to) }

    fun add(child: Node) {
        require(children.none { it.name == child.name }) { "Duplicate name '${child.name}' in '${name}'" }
        child.parent = this
        children += child
    }

    fun find(path: List<String>): Node? {
        var current: Node = this
        for (segment in path) {
            current = (current as? ContainerNode)?.children?.firstOrNull { it.name == segment } ?: return null
        }
        return current
    }
}

internal class TestNode(
    name: String,
    tags: Set<String>,
    enabled: Boolean,
    val timeout: Duration,
    val block: TestBlock,
) : Node(name, tags, enabled)
