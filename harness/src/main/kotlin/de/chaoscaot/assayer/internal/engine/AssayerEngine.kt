package de.chaoscaot.assayer.internal.engine

import de.chaoscaot.assayer.ContainerNode
import de.chaoscaot.assayer.Node
import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.TestNode
import org.junit.platform.commons.support.ReflectionSupport
import org.junit.platform.engine.EngineDiscoveryRequest
import org.junit.platform.engine.EngineExecutionListener
import org.junit.platform.engine.ExecutionRequest
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestEngine
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.TestSource
import org.junit.platform.engine.TestTag
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.discovery.ClassNameFilter
import org.junit.platform.engine.discovery.ClassSelector
import org.junit.platform.engine.discovery.ClasspathRootSelector
import org.junit.platform.engine.discovery.PackageSelector
import org.junit.platform.engine.discovery.UniqueIdSelector
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.platform.engine.support.descriptor.ClassSource
import org.junit.platform.engine.support.descriptor.EngineDescriptor
import java.io.File
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/**
 * JUnit Platform engine that discovers [PaperSpec]s in the Gradle test JVM, starts a Paper server
 * with the plugin under test, runs the specs inside it and reports results back to JUnit.
 */
class AssayerEngine : TestEngine {
    override fun getId() = ENGINE_ID

    override fun discover(request: EngineDiscoveryRequest, uniqueId: UniqueId): TestDescriptor {
        val engine = EngineDescriptor(uniqueId, "Assayer")
        val classNameFilters = request.getFiltersByType(ClassNameFilter::class.java)
        val specClasses = linkedSetOf<Class<*>>()
        val idSelections = mutableMapOf<String, MutableList<List<String>>>()

        request.getSelectorsByType(ClassSelector::class.java).forEach { specClasses += it.javaClass }
        request.getSelectorsByType(PackageSelector::class.java).forEach {
            specClasses += ReflectionSupport.findAllClassesInPackage(it.packageName, ::isSpec) { true }
        }
        request.getSelectorsByType(ClasspathRootSelector::class.java).forEach {
            specClasses += ReflectionSupport.findAllClassesInClasspathRoot(it.classpathRoot, ::isSpec) { true }
        }
        request.getSelectorsByType(UniqueIdSelector::class.java).forEach { selector ->
            val segments = selector.uniqueId.segments
            if (segments.firstOrNull()?.value != ENGINE_ID) return@forEach
            val spec = segments.getOrNull(1)?.takeIf { it.type == SEGMENT_SPEC }?.value ?: return@forEach
            runCatching { Class.forName(spec) }.getOrNull()?.let { specClasses += it }
            idSelections.getOrPut(spec) { mutableListOf() } += segments.drop(2).map { it.value }
        }

        for (cls in specClasses) {
            if (!isSpec(cls)) continue
            if (classNameFilters.any { it.apply(cls.name).excluded() }) continue
            engine.addChild(describeSpec(engine.uniqueId, cls, idSelections[cls.name]))
        }
        return engine
    }

    private fun isSpec(cls: Class<*>) =
        PaperSpec::class.java.isAssignableFrom(cls) && !Modifier.isAbstract(cls.modifiers) && cls != PaperSpec::class.java

    private fun describeSpec(parent: UniqueId, cls: Class<*>, idPaths: List<List<String>>?): TestDescriptor {
        val id = parent.append(SEGMENT_SPEC, cls.name)
        val source = ClassSource.from(cls)
        val spec = try {
            cls.getDeclaredConstructor().newInstance() as PaperSpec
        } catch (t: Throwable) {
            return SpecDescriptor(id, cls.simpleName, source, emptySet(), discoveryError = t.cause ?: t)
        }
        val descriptor = SpecDescriptor(id, cls.simpleName, source, spec.root.tags.map(TestTag::create).toSet())
        spec.root.children.forEach { addNode(descriptor, it, source, idPaths) }
        return descriptor
    }

    private fun addNode(parent: TestDescriptor, node: Node, source: TestSource, idPaths: List<List<String>>?) {
        val relative = node.path
        // When specific unique ids were selected, keep only those subtrees (and their ancestors).
        if (idPaths != null && idPaths.none { it.isEmpty() || it.startsWith(relative) || relative.startsWith(it) }) return
        val tags = node.effectiveTags.map(TestTag::create).toSet()
        when (node) {
            is ContainerNode -> {
                val d = NodeDescriptor(parent.uniqueId.append(SEGMENT_CONTEXT, node.name), node.name, source, tags, TestDescriptor.Type.CONTAINER)
                parent.addChild(d)
                node.children.forEach { addNode(d, it, source, idPaths) }
            }
            is TestNode -> parent.addChild(
                NodeDescriptor(parent.uniqueId.append(SEGMENT_TEST, node.name), node.name, source, tags, TestDescriptor.Type.TEST),
            )
        }
    }

    override fun execute(request: ExecutionRequest) {
        val root = request.rootTestDescriptor
        val listener = request.engineExecutionListener
        listener.executionStarted(root)
        val specs = root.children.filterIsInstance<SpecDescriptor>()
        val broken = specs.filter { it.discoveryError != null }
        broken.forEach {
            listener.executionStarted(it)
            listener.executionFinished(it, TestExecutionResult.failed(it.discoveryError))
        }
        val runnable = specs.filter { it.discoveryError == null && it.descendants.any { d -> d.isTest } }
        val serverFailure = if (runnable.isNotEmpty()) runOnServers(runnable, SynchronizedListener(listener)) else null
        listener.executionFinished(root, serverFailure?.let { TestExecutionResult.failed(it) } ?: TestExecutionResult.successful())
    }

    /**
     * Starts up to `parallelServers` servers that take specs from one queue. A spec runs on one
     * server from start to end, so its tests still run in order and share that server. Returns
     * the first server failure when other servers ran all specs anyway, so the run still fails.
     */
    private fun runOnServers(specs: List<SpecDescriptor>, listener: EngineExecutionListener): Throwable? {
        val failures = ConcurrentLinkedQueue<Throwable>()
        var queue: SpecQueue? = null
        var runtimeJarFile: File? = null
        try {
            val config = HarnessConfig.load(specs.map { (it.source.get() as ClassSource).javaClass })
            check(config.eulaAccepted) { EULA_MESSAGE }
            HarnessLine.checkSupports(config.paperVersion)
            require(config.parallelServers >= 1) { "assayer.parallelServers must be at least 1, was ${config.parallelServers}" }
            val launch = ServerLaunch.prepare(config)
            val serverCount = if (launch.parallelSafe) config.parallelServers.coerceAtMost(specs.size) else 1
            queue = SpecQueue(specs, File(config.serverDir.parentFile, "spec-durations.properties"), slowestFirst = serverCount > 1)
            // Built by the first server, after it checked the setup, and copied by the others. Named
            // per JVM, because parallel forks and concurrent runs build their own. Killed runs leave theirs.
            config.serverDir.parentFile.listFiles { f -> f.name.startsWith("assayer-runtime-") && f.name.endsWith(".jar") }?.forEach { jar ->
                val pid = jar.name.removePrefix("assayer-runtime-").removeSuffix(".jar").toLongOrNull()
                if (pid != null && ProcessHandle.of(pid).map { it.isAlive }.orElse(false) == false) jar.delete()
            }
            File(config.serverDir.parentFile, "assayer-runtime.jar").delete() // shared by every run before
            val runtimeJar = File(config.serverDir.parentFile, "assayer-runtime-${ProcessHandle.current().pid()}.jar").also { runtimeJarFile = it }
                .let { lazy { it.also { HarnessJar.write(config, it) } } }
            val servers = List(serverCount) { index ->
                thread(name = "assayer-server-${index + 1}") {
                    try {
                        ServerSlot.acquire(config.serverDir).use { slot ->
                            ServerSession(config, index, slot.dir, launch, runtimeJar).use { it.run(queue, listener) }
                        }
                    } catch (t: Throwable) {
                        failures += t
                    }
                }
            }
            joinAll(servers)
            queue.saveTimings()
        } catch (t: Throwable) {
            failures += t
        } finally {
            runtimeJarFile?.delete()
        }
        // Specs no server took: every server failed to start, or the configuration is broken.
        val leftover = queue?.drain() ?: specs
        val cause = failures.firstOrNull() ?: IllegalStateException("No test server was available to run this spec")
        leftover.forEach {
            listener.executionStarted(it)
            listener.executionFinished(it, TestExecutionResult.failed(cause))
        }
        return failures.firstOrNull()?.takeIf { leftover.isEmpty() }
    }

    /** Waits for every server, even when interrupted: each one still has to stop its process and report its specs. */
    private fun joinAll(threads: List<Thread>) {
        var interrupted = false
        for (t in threads) {
            while (t.isAlive) {
                try {
                    t.join()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    companion object {
        const val ENGINE_ID = "assayer"
        const val SEGMENT_SPEC = "spec"
        const val SEGMENT_CONTEXT = "context"
        const val SEGMENT_TEST = "test"
    }
}

private fun List<String>.startsWith(prefix: List<String>) = size >= prefix.size && subList(0, prefix.size) == prefix

internal class SpecDescriptor(
    id: UniqueId,
    name: String,
    source: TestSource,
    private val tags: Set<TestTag>,
    val discoveryError: Throwable? = null,
) : AbstractTestDescriptor(id, name, source) {
    override fun getType() = if (discoveryError != null) TestDescriptor.Type.TEST else TestDescriptor.Type.CONTAINER
    override fun getTags() = tags
    override fun getLegacyReportingName(): String = (source.get() as ClassSource).className
}

internal class NodeDescriptor(
    id: UniqueId,
    name: String,
    source: TestSource,
    private val tags: Set<TestTag>,
    private val type: TestDescriptor.Type,
) : AbstractTestDescriptor(id, name, source) {
    override fun getType() = type
    override fun getTags() = tags
}

/** Path used on the wire: `[specClassName, container..., test]`. */
internal val TestDescriptor.wirePath: List<String>
    get() = uniqueId.segments.drop(1).map { it.value }
