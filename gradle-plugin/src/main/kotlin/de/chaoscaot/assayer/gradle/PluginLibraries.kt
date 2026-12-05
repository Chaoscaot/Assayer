package de.chaoscaot.assayer.gradle

import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import java.io.File
import java.util.jar.JarFile

/**
 * The files on the test runtime classpath that the plugin's `plugin.yml` `libraries:` list makes
 * the server load: the listed modules (matched by group and name, any version) and everything
 * they depend on, as Paper's library loader resolves them transitively.
 */
internal fun pluginLibraryFiles(pluginJar: File, root: ResolvedComponentResult, artifacts: Collection<ResolvedArtifactResult>): List<File> {
    val wanted = descriptorLibraries(pluginJar).mapNotNull { coordinates ->
        coordinates.split(':').takeIf { it.size >= 2 }?.let { it[0] to it[1] }
    }.toSet()
    if (wanted.isEmpty()) return emptyList()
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
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue.add(it.selected to included) }
    }
    return artifacts.filter { it.id.componentIdentifier in selected }.map { it.file }
}

/** Coordinates in the `libraries:` list of a Bukkit `plugin.yml`. Paper plugins (`paper-plugin.yml`) have none. */
internal fun descriptorLibraries(jar: File): List<String> {
    if (!jar.isFile) return emptyList()
    val text = JarFile(jar).use { jf ->
        if (jf.getEntry("paper-plugin.yml") != null) return emptyList()
        val entry = jf.getEntry("plugin.yml") ?: return emptyList()
        jf.getInputStream(entry).bufferedReader().readText()
    }
    return parseLibraries(text)
}

/** Reads the top-level `libraries:` list, in block (`- a`) or flow (`[a, b]`) style, without a YAML parser. */
internal fun parseLibraries(yaml: String): List<String> {
    val lines = yaml.lines()
    val start = lines.indexOfFirst { Regex("^libraries\\s*:").containsMatchIn(it) }
    if (start < 0) return emptyList()
    fun clean(value: String) = value.trim().trim('"', '\'').trim()
    val inline = stripComment(lines[start].substringAfter(':')).trim()
    if (inline.startsWith("[")) {
        val flow = StringBuilder(inline)
        var i = start + 1
        while (!flow.contains(']') && i < lines.size) flow.append(' ').append(stripComment(lines[i++]))
        return flow.toString().substringAfter('[').substringBefore(']').split(',').map(::clean).filter { it.isNotEmpty() }
    }
    if (inline.isNotEmpty()) return emptyList()
    val result = ArrayList<String>()
    for (line in lines.drop(start + 1)) {
        val content = stripComment(line)
        if (content.isBlank()) continue
        val item = Regex("^\\s*-\\s+(.*)$").find(content) ?: break
        clean(item.groupValues[1]).takeIf { it.isNotEmpty() }?.let(result::add)
    }
    return result
}

/** Drops a ` # comment`; Maven coordinates never contain `#`. */
private fun stripComment(line: String): String = line.replace(Regex("(^|\\s)#.*$"), "")
