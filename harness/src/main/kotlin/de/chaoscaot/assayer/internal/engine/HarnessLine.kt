package de.chaoscaot.assayer.internal.engine

import java.util.Properties

/**
 * The Paper versions this harness artifact was compiled for (`assayer-line.properties`, written by
 * the build). The Gradle plugin picks the matching artifact; this check catches a harness added by
 * hand (`configureDependencies = false`) that does not match `paperVersion`.
 */
internal object HarnessLine {
    private val properties by lazy {
        Properties().apply { HarnessLine::class.java.getResourceAsStream("/assayer-line.properties")?.use { load(it) } }
    }
    val id: String? get() = properties.getProperty("line")
    val versions: List<String> get() = properties.getProperty("versions", "").split(',').filter { it.isNotBlank() }

    /** Compares Minecraft versions such as `1.21.4` and `26.3` part by part. */
    fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun checkSupports(paperVersion: String?) {
        if (paperVersion == null || versions.isEmpty() || paperVersion in versions) return
        throw IllegalStateException(
            "This Assayer harness (line $id) runs on Paper ${versions.joinToString()}, but paperVersion is $paperVersion. " +
                "With Gradle, let the plugin add the harness (configureDependencies = true); otherwise depend on the harness artifact for $paperVersion.",
        )
    }
}
