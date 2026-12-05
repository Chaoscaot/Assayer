package de.maxsp.mctest.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.FileCollection
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.process.CommandLineArgumentProvider
import java.util.Properties

class McTestHarnessPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply(JavaPlugin::class.java)
        val build = BuildInfo.load()
        val ext = project.extensions.create("mcTest", McTestExtension::class.java)
        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)

        ext.paperVersion.convention(build.paperVersion)
        ext.paperBuild.convention(build.paperBuild)
        ext.acceptEula.convention(false)
        ext.jvmArgs.convention(listOf("-Xms1G", "-Xmx2G"))
        ext.javaLauncher.convention(toolchains.launcherFor { it.languageVersion.set(JavaLanguageVersion.of(25)) })
        ext.startupTimeoutSeconds.convention(300L)
        ext.shutdownTimeoutSeconds.convention(60L)
        ext.freshWorld.convention(true)
        ext.showServerOutput.convention(false)
        ext.configureDependencies.convention(true)
        ext.pluginJar.convention(project.tasks.named("jar", AbstractArchiveTask::class.java).flatMap { it.archiveFile })
        project.pluginManager.withPlugin("com.gradleup.shadow") {
            ext.pluginJar.convention(project.tasks.named("shadowJar", AbstractArchiveTask::class.java).flatMap { it.archiveFile })
        }

        val apiVersion = ext.paperVersion.zip(ext.paperBuild) { v, b -> "$v.build.$b-stable" }

        // paper-api and everything it pulls in already exists inside the server.
        val serverProvided: Configuration = project.configurations.create("mcTestServerProvided") { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = true
            c.defaultDependencies { deps -> deps.add(project.dependencies.create("io.papermc.paper:paper-api:${apiVersion.get()}")) }
        }

        project.afterEvaluate {
            if (ext.configureDependencies.get()) {
                project.repositories.maven { it.setUrl("https://repo.papermc.io/repository/maven-public/") }
                project.dependencies.add("testImplementation", "${build.group}:harness:${build.version}")
                project.dependencies.add("testImplementation", "io.papermc.paper:paper-api:${apiVersion.get()}")
                project.dependencies.add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher:${BuildInfo.JUNIT_PLATFORM}")
            }
        }

        val download = project.tasks.register("mcTestDownloadPaper", DownloadPaper::class.java) { t ->
            t.group = "verification"
            t.description = "Downloads the Paper server used for tests"
            t.paperVersion.set(ext.paperVersion)
            t.paperBuild.set(ext.paperBuild)
            t.outputFile.set(
                project.layout.file(
                    ext.paperVersion.zip(ext.paperBuild) { v, b ->
                        project.gradle.gradleUserHomeDir.resolve("caches/mctestharness/paper/paper-$v-$b.jar")
                    },
                ),
            )
        }

        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        val mainRuntime = project.configurations.getByName("runtimeClasspath")
        // Test classes, resources and test-only libraries; everything the plugin or server provides is removed.
        val serverClasspath: FileCollection = sourceSets.getByName("test").runtimeClasspath
            .minus(mainRuntime)
            .minus(serverProvided)
            .minus(sourceSets.getByName("main").output)
            .minus(ext.providedByPlugin)
            .filter { f -> TEST_JVM_ONLY.none { f.name.startsWith(it) } }

        val serverDir = project.layout.buildDirectory.dir("mctest/server")
        val config = project.tasks.register("mcTestConfig", WriteHarnessConfig::class.java) { t ->
            t.group = "verification"
            t.description = "Writes the settings the McTestHarness engine uses to start the test server"
            t.java.set(ext.javaLauncher.map { it.executablePath.asFile.absolutePath })
            t.paperJar.set(download.flatMap { it.outputFile })
            t.serverDir.set(serverDir.map { it.asFile.absolutePath })
            t.bundlerRepoDir.set(
                ext.paperVersion.map { project.gradle.gradleUserHomeDir.resolve("caches/mctestharness/bundler/$it").absolutePath },
            )
            t.pluginJars.from(ext.pluginJar, ext.extraPlugins)
            t.serverClasspath.from(serverClasspath)
            t.jvmArgs.set(ext.jvmArgs)
            t.serverProperties.set(ext.serverProperties)
            t.startupTimeoutSeconds.set(ext.startupTimeoutSeconds)
            t.shutdownTimeoutSeconds.set(ext.shutdownTimeoutSeconds)
            t.freshWorld.set(ext.freshWorld)
            t.showServerOutput.set(ext.showServerOutput)
            t.eula.set(ext.acceptEula)
            t.outputFile.set(project.layout.buildDirectory.file("mctest/config.properties"))
        }

        project.tasks.withType(Test::class.java).configureEach { test ->
            test.useJUnitPlatform()
            test.javaLauncher.convention(ext.javaLauncher)
            test.inputs.files(config.flatMap { it.outputFile }).withPropertyName("mcTestConfig")
            test.inputs.files(serverClasspath).withPropertyName("mcTestServerClasspath")
            test.inputs.files(ext.pluginJar, ext.extraPlugins).withPropertyName("mcTestPlugins")
            val configFile = config.flatMap { it.outputFile }
            test.jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dmctest.config=${configFile.get().asFile.absolutePath}") })
        }
    }

    companion object {
        /** Jars needed only by the JUnit launcher in the Gradle test JVM. */
        private val TEST_JVM_ONLY = listOf("junit-platform-", "junit-jupiter-", "apiguardian-api-")
    }
}

internal data class BuildInfo(
    val version: String,
    val group: String,
    val paperVersion: String,
    val paperBuild: Int,
) {
    companion object {
        const val JUNIT_PLATFORM = "6.1.3"

        fun load(): BuildInfo {
            val p = Properties()
            McTestHarnessPlugin::class.java.getResourceAsStream("/mctestharness-build.properties")!!.use { p.load(it) }
            return BuildInfo(p.getProperty("version"), p.getProperty("group"), p.getProperty("paperVersion"), p.getProperty("paperBuild").toInt())
        }
    }
}
