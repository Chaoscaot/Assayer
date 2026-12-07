package de.chaoscaot.assayer.common

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.AbstractConstruct
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.Node
import java.io.DataInputStream
import java.io.File
import java.util.jar.JarFile
import java.util.zip.ZipFile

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

/** The group and name of each `libraries:` entry of [jar]'s `plugin.yml`. */
internal fun descriptorLibraryModules(jar: File): Set<Pair<String, String>> =
    descriptorLibraries(jar).mapNotNull { coordinates -> coordinates.split(':').takeIf { it.size >= 2 }?.let { it[0] to it[1] } }.toSet()

/**
 * The Java version of the plugin's main class in [jar] (class file major version minus 44): the
 * class `paper-plugin.yml` or `plugin.yml` names, which Paper loads first. Null if there is none.
 */
internal fun classFileJava(jar: File): Int? {
    if (!jar.isFile) return null
    ZipFile(jar).use { zip ->
        val descriptor = listOf("paper-plugin.yml", "plugin.yml").firstNotNullOfOrNull { zip.getEntry(it) } ?: return null
        val yaml = runCatching { zip.getInputStream(descriptor).use { Yaml(DescriptorConstructor()).load<Any?>(it) } as? Map<*, *> }.getOrNull()
        val main = yaml?.get("main")?.toString() ?: return null
        val entry = zip.getEntry(main.replace('.', '/') + ".class") ?: return null
        DataInputStream(zip.getInputStream(entry)).use { input ->
            if (input.readInt() != 0xCAFEBABE.toInt()) return null
            input.readUnsignedShort()
            return input.readUnsignedShort() - 44
        }
    }
}

/** Safe construction that, like Paper, accepts the legacy `!@UTF8` style awareness tags. */
internal class DescriptorConstructor : SafeConstructor(LoaderOptions()) {
    init {
        yamlMultiConstructors["!@"] = object : AbstractConstruct() {
            override fun construct(node: Node): Any? = null
        }
    }
}

/** Jars needed only by the JUnit launcher in the test JVM, which the server never needs. */
internal val TEST_JVM_ONLY = listOf("junit-platform-", "junit-jupiter-", "apiguardian-api-")
