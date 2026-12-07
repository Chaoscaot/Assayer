package de.chaoscaot.assayer.gradle

import de.chaoscaot.assayer.common.descriptorLibraryModules
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import java.io.File

/**
 * The components of the test runtime classpath that the plugin's `plugin.yml` `libraries:` list makes
 * the server load: the listed modules (matched by group and name, any version) and everything they
 * depend on, as Paper's library loader resolves them transitively.
 */
internal fun pluginLibraryComponents(pluginJar: File, root: ResolvedComponentResult): Set<ComponentIdentifier> {
    val wanted = descriptorLibraryModules(pluginJar)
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
