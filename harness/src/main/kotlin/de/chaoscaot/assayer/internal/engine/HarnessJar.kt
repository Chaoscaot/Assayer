package de.chaoscaot.assayer.internal.engine

import java.io.File
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry

/** The harness plugin jar. The engine builds it once per run and every server gets a copy. */
internal object HarnessJar {
    private fun pluginName(jar: File): String = JarFile(jar).use { jf ->
        val entry = jf.getEntry("paper-plugin.yml") ?: jf.getEntry("plugin.yml")
            ?: error("$jar contains neither paper-plugin.yml nor plugin.yml")
        jf.getInputStream(entry).bufferedReader().lineSequence()
            .firstOrNull { it.startsWith("name:") }
            ?.substringAfter(':')?.trim()?.trim('"', '\'')
            ?: error("No name in ${entry.name} of $jar")
    }

    /**
     * Builds the harness plugin: a descriptor plus every class on the server classpath (test
     * classes, the harness, their libraries). They must live in the plugin jar itself: only the
     * plugin's own classloader can see the plugin under test through `join-classpath`.
     */
    fun write(config: HarnessConfig, target: File) {
        val dependsOn = config.pluginJars.map(::pluginName)
        val yml = buildString {
            appendLine("name: Assayer")
            appendLine("version: '1'")
            appendLine("main: de.chaoscaot.assayer.internal.runtime.HarnessPlugin")
            appendLine("api-version: '${apiVersion()}'")
            if (dependsOn.isNotEmpty()) {
                appendLine("dependencies:")
                appendLine("  server:")
                dependsOn.forEach {
                    appendLine("    '$it':")
                    appendLine("      load: BEFORE")
                    appendLine("      required: true")
                    appendLine("      join-classpath: true")
                }
            }
        }
        val manifest = Manifest().apply { mainAttributes.putValue("Manifest-Version", "1.0") }
        val seen = HashSet<String>()
        val services = LinkedHashMap<String, StringBuilder>()
        JarOutputStream(target.outputStream().buffered(), manifest).use { out ->
            fun add(name: String, bytes: () -> ByteArray) {
                when {
                    name.startsWith("META-INF/services/") && !name.endsWith("/") ->
                        services.getOrPut(name) { StringBuilder() }.append(String(bytes())).append('\n')
                    skipEntry(name) -> {}
                    seen.add(name) -> {
                        out.putNextEntry(ZipEntry(name))
                        out.write(bytes())
                        out.closeEntry()
                    }
                }
            }
            out.putNextEntry(ZipEntry("paper-plugin.yml"))
            out.write(yml.toByteArray())
            out.closeEntry()
            for (entry in config.serverClasspath) {
                when {
                    entry.isDirectory -> entry.walkTopDown().filter { it.isFile }.forEach { f ->
                        add(f.relativeTo(entry).invariantSeparatorsPath) { f.readBytes() }
                    }
                    entry.isFile && entry.extension == "jar" -> JarFile(entry).use { jar ->
                        jar.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                            add(e.name) { jar.getInputStream(e).use { it.readBytes() } }
                        }
                    }
                }
            }
            services.forEach { (name, content) ->
                out.putNextEntry(ZipEntry(name))
                out.write(content.toString().toByteArray())
                out.closeEntry()
            }
        }
    }

    private fun skipEntry(name: String): Boolean {
        val upper = name.uppercase()
        return name == "module-info.class" || name.endsWith("/module-info.class") || upper == "META-INF/MANIFEST.MF" ||
            (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".DSA") || upper.endsWith(".RSA") || upper.endsWith(".EC"))) ||
            name == "plugin.yml" || name == "paper-plugin.yml"
    }

    /** `26.3` from the paper-api on the classpath (apiVersioning.json), else a safe default. */
    private fun apiVersion(): String {
        val json = javaClass.classLoader.getResourceAsStream("apiVersioning.json")?.use { String(it.readBytes()) }
        return json?.let { Regex("\"currentApiVersion\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) } ?: "1.21"
    }
}
