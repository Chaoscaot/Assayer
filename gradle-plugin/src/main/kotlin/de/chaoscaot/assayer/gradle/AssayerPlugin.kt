package de.chaoscaot.assayer.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.attributes.AttributeCompatibilityRule
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.CompatibilityCheckDetails
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.file.FileCollection
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.process.CommandLineArgumentProvider
import org.yaml.snakeyaml.Yaml
import java.io.DataInputStream
import java.io.File
import java.util.Properties
import java.util.zip.ZipFile

class AssayerPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply(JavaPlugin::class.java)
        val build = BuildInfo.load()
        val ext = project.extensions.create("assayer", AssayerExtension::class.java)
        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)

        ext.paperVersion.convention(build.paperVersion)
        // An unsupported paperVersion fails with the supported list wherever it is first read.
        val release = ext.paperVersion.map { build.releases[it] ?: throw unsupportedVersion(it, build) }
        val version = release.map { it.version }
        ext.paperBuild.convention(release.map { it.build })
        ext.acceptEula.convention(false)
        ext.jvmArgs.convention(listOf("-Xms1G", "-Xmx2G"))
        ext.serverArgs.convention(emptyList())
        ext.worldName.convention("world")
        val defaultServerFiles = project.layout.projectDirectory.dir("src/test/server")
        ext.serverFiles.from(defaultServerFiles)
        ext.worldTemplate.convention(
            project.layout.projectDirectory.dir("src/test/world").let { dir ->
                project.provider { dir.takeIf { it.asFile.isDirectory } }
            },
        )
        ext.javaLauncher.convention(
            release.flatMap { r -> toolchains.launcherFor { it.languageVersion.set(JavaLanguageVersion.of(r.java)) } },
        )
        ext.startupTimeoutSeconds.convention(300L)
        ext.shutdownTimeoutSeconds.convention(60L)
        ext.freshWorld.convention(true)
        ext.showServerOutput.convention(false)
        ext.parallelServers.convention(1)
        ext.fastForwardTicks.convention(false)
        ext.configureDependencies.convention(true)
        ext.pluginJar.convention(project.tasks.named("jar", AbstractArchiveTask::class.java).flatMap { it.archiveFile })
        project.pluginManager.withPlugin("com.gradleup.shadow") {
            ext.pluginJar.convention(project.tasks.named("shadowJar", AbstractArchiveTask::class.java).flatMap { it.archiveFile })
        }

        ext.paperApi.set(release.zip(ext.paperBuild) { r, b -> "io.papermc.paper:paper-api:${r.api(b)}" })
        ext.paperApi.disallowChanges()

        // paper-api and everything it pulls in already exists inside the server.
        val serverProvided: Configuration = project.configurations.create("assayerServerProvided") { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = true
            c.defaultDependencies { deps -> deps.add(project.dependencies.create(ext.paperApi.get())) }
        }

        // Plugins built by other projects of the same build: dependencies { assayerPlugin(project(":shared")) }
        val extraPluginDeps = project.configurations.create("assayerPlugin") { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = false
            c.description = "Plugins from other projects or modules to install on the test server"
        }
        fun resolvable(name: String, transitive: Boolean, bundling: String?) = project.configurations.create(name) { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = true
            c.isTransitive = transitive
            c.extendsFrom(extraPluginDeps)
            c.attributes { a ->
                a.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                a.attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category::class.java, Category.LIBRARY))
                a.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements::class.java, LibraryElements.JAR))
                if (bundling != null) a.attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling::class.java, bundling))
            }
        }
        // The jars to install: a project's shadowJar if it applies Shadow, else its plain jar.
        project.dependencies.attributesSchema.attribute(Bundling.BUNDLING_ATTRIBUTE).compatibilityRules.add(ShadowedAcceptsExternal::class.java)
        val extraPluginJars = resolvable("assayerPluginJars", transitive = false, bundling = Bundling.SHADOWED)
        // What the test classpath gets from those projects. The server loads it from the plugins, so it stays out of the harness jar.
        val extraPluginRuntime = resolvable("assayerPluginRuntimeClasspath", transitive = true, bundling = null)

        project.afterEvaluate {
            if (ext.configureDependencies.get()) {
                project.repositories.maven { it.setUrl("https://repo.papermc.io/repository/maven-public/") }
                // Resolved lazily, so an unsupported paperVersion fails the first task that needs the
                // test classpath with that message, not the configuration of every task.
                project.dependencies.addProvider("testImplementation", release.map { "${build.group}:${it.artifact}:${build.version}" })
                project.dependencies.addProvider("testImplementation", ext.paperApi)
                // The oldest supported launcher. JUnit's BOM, from its Gradle module metadata, aligns it up to
                // the Platform the build already has.
                project.dependencies.add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher:${build.junitPlatformMin}")
            }
        }

        val download = project.tasks.register("assayerDownloadPaper", DownloadPaper::class.java) { t ->
            t.group = "verification"
            t.description = "Downloads the Paper server used for tests"
            t.paperVersion.set(version)
            t.paperBuild.set(ext.paperBuild)
            val gradleUserHome = project.gradle.gradleUserHomeDir
            t.cacheFile.set(
                project.layout.file(version.zip(ext.paperBuild) { v, b -> gradleUserHome.resolve("caches/assayer/paper/paper-$v-$b.jar") }),
            )
            t.outputFile.set(project.layout.buildDirectory.file(version.zip(ext.paperBuild) { v, b -> "assayer/paper-$v-$b.jar" }))
        }

        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        val mainRuntime = project.configurations.getByName("runtimeClasspath")
        // Test classes, resources and test-only libraries; everything the plugin or server provides is removed.
        val serverClasspath: FileCollection = sourceSets.getByName("test").runtimeClasspath
            .minus(mainRuntime)
            .minus(serverProvided)
            .minus(sourceSets.getByName("main").output)
            .minus(ext.providedByPlugin)
            .minus(extraPluginJars)
            // Lenient: only used for subtraction, and anything it can't resolve can't be on the test classpath either.
            .minus(extraPluginRuntime.incoming.artifactView { it.lenient(true) }.files)
            .filter { f -> TEST_JVM_ONLY.none { f.name.startsWith(it) } }

        val serverDir = project.layout.buildDirectory.dir("assayer/server")
        val config = project.tasks.register("assayerConfig", WriteHarnessConfig::class.java) { t ->
            t.group = "verification"
            t.description = "Writes the settings the Assayer engine uses to start the test server"
            t.java.set(ext.javaLauncher.map { it.executablePath.asFile.absolutePath })
            t.paperJar.set(download.flatMap { it.outputFile })
            t.paperVersion.set(ext.paperVersion)
            t.serverDir.set(serverDir.map { it.asFile.absolutePath })
            t.bundlerRepoDir.set(
                ext.paperVersion.map { project.gradle.gradleUserHomeDir.resolve("caches/assayer/bundler/$it").absolutePath },
            )
            t.pluginJars.from(ext.pluginJar, ext.extraPlugins, extraPluginJars)
            t.serverClasspath.from(serverClasspath)
            // The plugin.yml `libraries:` are read from the built jar when the task runs.
            val testRuntime = project.configurations.getByName("testRuntimeClasspath").incoming
            t.descriptorJar.set(ext.pluginJar)
            t.testRuntimeGraph.set(testRuntime.resolutionResult.rootComponent)
            t.testRuntimeArtifacts.set(testRuntime.artifacts.resolvedArtifacts.map { a -> a.map { it.id.componentIdentifier to it.file } })
            t.jvmArgs.set(ext.jvmArgs)
            t.serverArgs.set(ext.serverArgs)
            t.serverFiles.set(project.provider { ext.serverFiles.files.map { it.absolutePath } })
            t.optionalServerFiles.set(listOf(defaultServerFiles.asFile.absolutePath))
            t.worldTemplate.set(ext.worldTemplate.map { it.asFile.absolutePath })
            t.worldName.set(ext.worldName)
            t.serverProperties.set(ext.serverProperties)
            t.startupTimeoutSeconds.set(ext.startupTimeoutSeconds)
            t.shutdownTimeoutSeconds.set(ext.shutdownTimeoutSeconds)
            t.freshWorld.set(ext.freshWorld)
            t.showServerOutput.set(ext.showServerOutput)
            t.parallelServers.set(ext.parallelServers)
            t.fastForwardTicks.set(ext.fastForwardTicks)
            t.eula.set(ext.acceptEula)
            t.outputFile.set(project.layout.buildDirectory.file("assayer/config.properties"))
        }

        val pluginJar = ext.pluginJar
        val testedVersion = ext.paperVersion
        val serverJava = ext.javaLauncher.map { it.metadata.languageVersion.asInt() }
        project.tasks.withType(Test::class.java).configureEach { test ->
            test.useJUnitPlatform()
            test.javaLauncher.convention(ext.javaLauncher)
            // A plugin whose main class is built for a newer Java than the server runs on fails to load
            // with an UnsupportedClassVersionError deep in the server log; say what to change instead.
            test.doFirst {
                val compiled = classFileJava(pluginJar.get().asFile) ?: return@doFirst
                val runtime = minOf(test.javaLauncher.get().metadata.languageVersion.asInt(), serverJava.get())
                if (compiled > runtime) {
                    throw GradleException(
                        "The plugin's main class is built for Java $compiled, but the tests and Paper ${testedVersion.get()} run on Java $runtime. " +
                            "Compile for Java $runtime, e.g. `kotlin { jvmToolchain($runtime) }`, or set `assayer { javaLauncher = ... }`.",
                    )
                }
            }
            test.inputs.files(config.flatMap { it.outputFile }).withPropertyName("assayerConfig")
            test.inputs.files(serverClasspath).withPropertyName("assayerServerClasspath")
            test.inputs.files(ext.pluginJar, ext.extraPlugins, extraPluginJars).withPropertyName("assayerPlugins")
            test.inputs.files(ext.serverFiles).withPropertyName("assayerServerFiles")
            test.inputs.files(ext.worldTemplate).withPropertyName("assayerWorldTemplate").optional()
            val configFile = config.flatMap { it.outputFile }
            test.jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dassayer.config=${configFile.get().asFile.absolutePath}") })
        }
    }

    companion object {
        /** Jars needed only by the JUnit launcher in the Gradle test JVM. */
        private val TEST_JVM_ONLY = listOf("junit-platform-", "junit-jupiter-", "apiguardian-api-")
    }
}

/** Lets a request for a shaded jar fall back to the plain jar of projects without Shadow. */
abstract class ShadowedAcceptsExternal : AttributeCompatibilityRule<Bundling> {
    override fun execute(details: CompatibilityCheckDetails<Bundling>) {
        if (details.consumerValue?.name == Bundling.SHADOWED && details.producerValue?.name == Bundling.EXTERNAL) details.compatible()
    }
}

internal data class BuildInfo(
    val version: String,
    val group: String,
    /** The default `paperVersion`: the newest supported one. */
    val paperVersion: String,
    val junitPlatformMin: String,
    /** Supported Paper versions, oldest first. */
    val releases: Map<String, PaperRelease>,
) {
    companion object {
        fun load(): BuildInfo {
            val p = properties("/assayer-build.properties")
            val v = properties("/assayer-paper-versions.properties")
            val releases = v.getProperty("versions").split(',').associateWith { version ->
                PaperRelease(
                    version, v.getProperty("$version.artifact"), v.getProperty("$version.build").toInt(),
                    v.getProperty("$version.channel"), v.getProperty("$version.java").toInt(),
                )
            }
            return BuildInfo(p.getProperty("version"), p.getProperty("group"), p.getProperty("paperVersion"), p.getProperty("junitPlatformMin"), releases)
        }

        private fun properties(name: String) = Properties().apply { AssayerPlugin::class.java.getResourceAsStream(name)!!.use { load(it) } }
    }
}

/**
 * A supported Paper version: the harness [artifact] built for it, the [build] used by default, and
 * the oldest [java] it runs on.
 */
internal data class PaperRelease(val version: String, val artifact: String, val build: Int, val channel: String, val java: Int) {
    /** The paper-api version for [build]. Before 26.1 Paper published one snapshot per Minecraft version. */
    fun api(build: Int): String = if (version.startsWith("1.")) "$version-R0.1-SNAPSHOT" else "$version.build.$build-$channel"
}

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

internal fun unsupportedVersion(version: String, build: BuildInfo) = GradleException(
    "Assayer ${build.version} does not support Paper $version. Supported versions: ${build.releases.keys.joinToString()}. " +
        "Set `assayer { paperVersion = \"...\" }` to one of them.",
)
