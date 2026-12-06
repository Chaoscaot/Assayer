package de.chaoscaot.assayer.gradle

import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.AbstractConstruct
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.Node
import java.io.File
import java.util.jar.JarFile

/**
 * The components of the test runtime classpath that the plugin's `plugin.yml` `libraries:` list makes
 * the server load: the listed modules (matched by group and name, any version) and everything they
 * depend on, as Paper's library loader resolves them transitively.
 */
internal fun pluginLibraryComponents(pluginJar: File, root: ResolvedComponentResult): Set<ComponentIdentifier> {
    val wanted = descriptorLibraries(pluginJar).mapNotNull { coordinates ->
        coordinates.split(':').takeIf { it.size >= 2 }?.let { it[0] to it[1] }
    }.toSet()
    if (wanted.isEmpty()) return emptySet()
    val selected = HashSet<ComponentIdentifier>()
    val visited = HashSet<ComponentIdentifier>()
    // Breadth first from the root; once a component matches, everything below it is included.
    val queue = ArrayDeque(listOf(root to false))
    while (queue.isNotEmpty()) {
        val (component, below) = queue.removeFirst()
        val module = component.moduleVersion
        val included = below || (module != null && (module.group to module.name) in wanted)
        if (included) {
            if (!selected.add(component.id)) continue
        } else if (!visited.add(component.id)) {
            continue
        }
        // Constraints (from a BOM, for example) only pick versions; Paper loads nothing for them.
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().filter { !it.isConstraint }
            .forEach { queue.add(it.selected to included) }
    }
    return selected
}

/**
 * Coordinates in the `libraries:` list of a Bukkit `plugin.yml`, read as Paper reads them. Paper
 * plugins (`paper-plugin.yml`) have none, and `paper-skip-libraries: true` turns the list off.
 */
internal fun descriptorLibraries(jar: File): List<String> {
    if (!jar.isFile) return emptyList()
    val map = JarFile(jar).use { jf ->
        if (jf.getEntry("paper-plugin.yml") != null) return emptyList()
        val entry = jf.getEntry("plugin.yml") ?: return emptyList()
        // From the stream, so SnakeYAML detects the encoding like it does for Paper.
        runCatching { jf.getInputStream(entry).use { Yaml(DescriptorConstructor()).load<Any?>(it) } as? Map<*, *> }.getOrNull()
    } ?: return emptyList()
    // Paper compares the string form, so a quoted "true" counts too.
    if (map["paper-skip-libraries"]?.toString().equals("true", ignoreCase = true)) return emptyList()
    return (map["libraries"] as? List<*>).orEmpty().map { it.toString() }
}

/** Safe construction that, like Paper, accepts the legacy `!@UTF8` style awareness tags. */
internal class DescriptorConstructor : SafeConstructor(LoaderOptions()) {
    init {
        yamlMultiConstructors["!@"] = object : AbstractConstruct() {
            override fun construct(node: Node): Any? = null
        }
    }
}
