plugins {
    kotlin("jvm") version "2.4.20"
    id("de.chaoscaot.assayer")
}

group = "de.chaoscaot.demo"
version = "1.0.0"

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    implementation(kotlin("stdlib"))

    // Plain JVM unit tests (no server) run on JUnit Jupiter next to the in-server specs.
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
}

kotlin { jvmToolchain(25) }

// Bundle the Kotlin runtime into the plugin jar.
tasks.jar {
    from(configurations.runtimeClasspath.map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class", "module-info.class")
}

assayer {
    acceptEula = true // https://aka.ms/MinecraftEULA
    showServerOutput = providers.gradleProperty("serverOutput").map { it.toBoolean() }.orElse(false)
    // Server files come from src/test/server and the main world from src/test/world (the defaults).
    serverArgs = listOf("--max-players=150")
    serverProperties.put("difficulty", "hard") // wins over src/test/server/server.properties
    // Some plugins read meaning from the world's name, e.g. the owner's id on a per-player server.
    worldName = "42"
    parallelServers = 2 // the specs run on two servers at once
    fastForwardTicks = true // awaitTicks and eventually don't wait 50 ms per tick
}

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
