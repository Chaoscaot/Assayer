// Publishes a Gradle plugin to Maven Central and the Gradle Plugin Portal. The portal reads
// GRADLE_PUBLISH_KEY and GRADLE_PUBLISH_SECRET (or gradle.publish.key/secret properties).
plugins {
    `java-gradle-plugin`
    id("com.gradle.plugin-publish")
    id("assayer.publish")
}
