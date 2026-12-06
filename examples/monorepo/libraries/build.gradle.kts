plugins {
    kotlin("jvm") version "2.4.20"
    id("de.chaoscaot.assayer")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    implementation(kotlin("stdlib"))
    // Loaded by the server from the `libraries:` list in plugin.yml, not bundled. Assayer reads that
    // list, so tests share the plugin's copy without providedByPlugin.
    compileOnly("org.apache.commons:commons-collections4:4.4")
    testImplementation("org.apache.commons:commons-collections4:4.4")
    // This project stays on JUnit 5; Assayer runs on the Platform version the build already has.
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.1")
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
