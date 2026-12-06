plugins {
    kotlin("jvm") version "2.4.20"
    id("de.chaoscaot.assayer")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    // Provided by the SharedLib plugin on the server, not bundled.
    compileOnly(project(":shared"))
    implementation(kotlin("stdlib"))

    // No JUnit dependency on purpose: these specs run on JUnit Platform 1.8.2, the oldest Assayer supports.
    testImplementation(project(":shared"))
    // Builds the shared plugin's jar and installs it on the test server.
    assayerPlugin(project(":shared"))
}

kotlin { jvmToolchain(25) }

tasks.jar {
    from(configurations.runtimeClasspath.map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class", "module-info.class")
}

assayer {
    acceptEula = true // https://aka.ms/MinecraftEULA
}
