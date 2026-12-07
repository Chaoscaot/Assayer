// The Maven plugin: `mvn test` with Assayer, as de.chaoscaot.assayer:assayer-maven-plugin.
plugins {
    id("assayer.build-plugin")
    id("org.gradlex.maven-plugin-development") version "1.0.3"
    id("assayer.publish")
}

// The oldest Maven this plugin supports; Maven provides these classes at runtime.
val maven = "3.9.0"
dependencies {
    compileOnly("org.apache.maven:maven-plugin-api:$maven")
    compileOnly("org.apache.maven:maven-core:$maven")
    compileOnly("org.apache.maven.plugin-tools:maven-plugin-annotations:3.15.1")
}

mavenPlugin {
    artifactId = "assayer-maven-plugin"
    goalPrefix = "assayer"
    name = "Assayer Maven Plugin"
    description = "Runs Kotlin DSL tests for Paper plugins inside a real Paper server"
}

mavenPublishing {
    coordinates(artifactId = "assayer-maven-plugin")
    pom { packaging = "maven-plugin" }
}

// The descriptor generator only scans Java classes by default; the mojo is Kotlin.
tasks.generateMavenPluginDescriptor {
    classesDirs.from(tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlin").flatMap { it.destinationDirectory })
}
