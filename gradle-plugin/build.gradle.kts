plugins {
    id("assayer.build-plugin")
    id("assayer.publish-gradle-plugin")
}

gradlePlugin {
    website = "https://github.com/Chaoscaot/Assayer"
    vcsUrl = "https://github.com/Chaoscaot/Assayer.git"
    plugins {
        create("assayer") {
            id = "de.chaoscaot.assayer"
            implementationClass = "de.chaoscaot.assayer.gradle.AssayerPlugin"
            displayName = "Assayer"
            description = "Runs Kotlin DSL tests for Paper plugins inside a real Paper server"
            tags = listOf("minecraft", "paper", "testing", "junit", "kotlin")
        }
    }
}
