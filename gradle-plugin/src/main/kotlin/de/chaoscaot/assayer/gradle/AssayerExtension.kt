package de.chaoscaot.assayer.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.jvm.toolchain.JavaLauncher

/**
 * ```kotlin
 * assayer {
 *     acceptEula = true
 *     serverProperties.put("difficulty", "hard")
 *     extraPlugins.from(file("libs/LuckPerms.jar"))
 * }
 * ```
 */
abstract class AssayerExtension {
    /**
     * Minecraft/Paper version, from 1.21 up to the newest version this Assayer release supports
     * (the default). Picks the matching harness and paper-api for the tests; other versions fail
     * with the list of supported ones.
     */
    abstract val paperVersion: Property<String>

    /** Paper build number. Defaults to the build of [paperVersion] this Assayer release was tested with. */
    abstract val paperBuild: Property<Int>

    /**
     * Read-only: the paper-api dependency for [paperVersion], e.g.
     * `io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT`. Before 26.1 Paper published one API
     * snapshot per version; from 26.1 on it names [paperBuild] and the release channel of the default
     * build. Tests get it automatically; to compile the plugin against the same version, use
     * `compileOnly(assayer.paperApi)`.
     */
    abstract val paperApi: Property<String>

    /**
     * You must accept the Minecraft EULA (https://aka.ms/MinecraftEULA) to run a server.
     * Tests fail with an explanation until this is set to true.
     */
    abstract val acceptEula: Property<Boolean>

    /** The plugin under test. Defaults to the `jar` task output, or `shadowJar` if the Shadow plugin is applied. */
    abstract val pluginJar: RegularFileProperty

    /**
     * Other plugin jars to install, e.g. dependencies like Vault or LuckPerms. For a plugin built by
     * another project of the same build, use `dependencies { assayerPlugin(project(":shared")) }` instead.
     */
    abstract val extraPlugins: ConfigurableFileCollection

    /** Entries merged into server.properties (on top of fast, test-friendly defaults). */
    abstract val serverProperties: MapProperty<String, String>

    /**
     * Directories whose contents are copied into the server directory before every start, over the
     * harness defaults: `bukkit.yml`, `spigot.yml`, `config/paper-global.yml`, plugin configs
     * (`plugins/MyPlugin/config.yml`), `ops.json` and so on. Later directories win. A
     * `server.properties` in here is merged into the generated one instead of replacing it. Files
     * removed from here are removed from the server on the next run. Contains `src/test/server`;
     * `from(...)` adds directories, `setFrom(...)` replaces it.
     */
    abstract val serverFiles: ConfigurableFileCollection

    /**
     * A world folder copied as the main world before each run (with `freshWorld`, otherwise only when
     * the world does not exist yet). Use it for a prepared map that tests depend on. Defaults to
     * `src/test/world` when that directory exists; `worldTemplate.unsetConvention()` turns it off.
     */
    abstract val worldTemplate: DirectoryProperty

    /**
     * Name of the main world (`level-name`, default `world`), which is also what
     * `Bukkit.getWorlds()[0].name` returns. For plugins that read meaning from the world's name.
     */
    abstract val worldName: Property<String>

    /** JVM arguments for the server process. */
    abstract val jvmArgs: ListProperty<String>

    /** Arguments passed to Paper after `--nogui`, e.g. `listOf("--max-players=150")`. */
    abstract val serverArgs: ListProperty<String>

    /**
     * Java used for the server and the test JVM. Defaults to a toolchain of the oldest Java that
     * [paperVersion] runs on: Java 21 for 1.21.x, Java 25 from 26.1 on.
     */
    abstract val javaLauncher: Property<JavaLauncher>

    abstract val startupTimeoutSeconds: Property<Long>
    abstract val shutdownTimeoutSeconds: Property<Long>

    /** Delete the world before every run (default true) so runs are reproducible. */
    abstract val freshWorld: Property<Boolean>

    /**
     * How many servers run specs at the same time. Each spec runs on one server, its tests in
     * order; specs on different servers share nothing. Each server is a separate JVM with
     * [jvmArgs]. Defaults to 1: one server runs every spec in discovery order.
     */
    abstract val parallelServers: Property<Int>

    /**
     * While a test waits for ticks (`awaitTicks`, `nextTick`, `awaitCondition`, `eventually`), run
     * them back to back instead of 20 a second. Tick-based code sees the same ticks, but they pass
     * in less wall-clock time: async work gets less time per tick, and code that compares ticks
     * with the clock can tell. Defaults to false.
     */
    abstract val fastForwardTicks: Property<Boolean>

    /** Echo the server console into the Gradle output. The log is always written to the server directory. */
    abstract val showServerOutput: Property<Boolean>

    /**
     * Libraries your plugin provides at runtime that are neither on its `runtimeClasspath` nor in its
     * `plugin.yml` `libraries:` list, e.g. Kotlin loaded through a PluginLoader. Tests then use the
     * plugin's copy instead of loading a second one, which would break passing such types between
     * tests and the plugin.
     */
    abstract val providedByPlugin: ConfigurableFileCollection

    /** Add the PaperMC repository and test dependencies automatically (default true). */
    abstract val configureDependencies: Property<Boolean>
}
