plugins {
    kotlin("jvm") version "2.4.20"
    id("de.chaoscaot.assayer")
}

group = "de.chaoscaot.demo"
version = "1.0.0"

// `./gradlew test -PpaperVersion=1.21` runs the suite on another supported Paper version.
val testedVersion = providers.gradleProperty("paperVersion")
// Paper 1.21.x runs on Java 21 and reads worlds in the pre-26.1 layout.
val before26 = testedVersion.map { it.startsWith("1.") }.getOrElse(false)

dependencies {
    // The plugin compiles against the paper-api of the version it is tested on.
    compileOnly(assayer.paperApi)
    implementation(kotlin("stdlib"))

    // Plain JVM unit tests (no server) run on JUnit Jupiter next to the in-server specs.
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
}

kotlin { jvmToolchain(if (before26) 21 else 25) }

// The plugin declares the API version it is tested on.
tasks.processResources {
    val apiVersion = testedVersion.getOrElse("26.3")
    inputs.property("apiVersion", apiVersion)
    filesMatching("paper-plugin.yml") { expand("apiVersion" to apiVersion) }
}

// Bundle the Kotlin runtime into the plugin jar.
tasks.jar {
    from(configurations.runtimeClasspath.map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class", "module-info.class")
}

assayer {
    acceptEula = true // https://aka.ms/MinecraftEULA
    testedVersion.orNull?.let { paperVersion = it }
    // src/test/world was saved by 26.1.1, so every 26.x server can read it. The same map saved by
    // 1.21 is for servers that can't read the 26.1 world layout. Paper 1.21.x
    // keeps an existing world's difficulty, so its level.dat stores the `hard` set below.
    if (before26) worldTemplate = layout.projectDirectory.dir("src/test/world-1.21")
    showServerOutput = providers.gradleProperty("serverOutput").map { it.toBoolean() }.orElse(false)
    // Server files come from src/test/server and the main world from src/test/world (the defaults).
    serverArgs = listOf("--max-players=150")
    serverProperties.put("difficulty", "hard") // wins over src/test/server/server.properties
    // Some plugins read meaning from the world's name, e.g. the owner's id on a per-player server.
    worldName = "42"
    parallelServers = 2 // the specs run on two servers at once
    fastForwardTicks = true // awaitTicks and eventually don't wait 50 ms per tick
}

// -PexcludeTags=performance skips tagged specs, e.g. timing budgets on shared CI machines.
// Real clients (RealClientSpec) only run on Linux and the Paper version the harness was built for.
val realClients = System.getProperty("os.name") == "Linux" && (!testedVersion.isPresent || testedVersion.get() == "26.3")
val excluded = providers.gradleProperty("excludeTags").orNull?.split(',').orEmpty() +
    listOfNotNull("real-client".takeUnless { realClients })
if (excluded.isNotEmpty()) tasks.withType<Test>().configureEach { useJUnitPlatform { excludeTags(*excluded.toTypedArray()) } }

// Run subsets by tag: ./gradlew unitTest / e2eTest
val testSourceSet = sourceSets.test.get()
fun registerTagged(name: String, vararg tags: String) = tasks.register<Test>(name) {
    group = "verification"
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform { includeTags(*tags) }
}
registerTagged("unitTest", "unit")
registerTagged("e2eTest", "e2e")
