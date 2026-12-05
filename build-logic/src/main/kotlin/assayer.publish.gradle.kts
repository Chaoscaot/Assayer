// Publishes to Maven Central. Credentials and the signing key come from Gradle properties
// (mavenCentralUsername, mavenCentralPassword, signingInMemoryKey, signingInMemoryKeyPassword).
plugins { id("com.vanniktech.maven.publish") }

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    pom {
        name = "Assayer ${project.name}"
        description = "Runs Kotlin DSL tests for Paper plugins inside a real Paper server"
        url = "https://github.com/Chaoscaot/Assayer"
        inceptionYear = "2026"
        licenses {
            license {
                name = "GNU General Public License v3.0 only"
                url = "https://www.gnu.org/licenses/gpl-3.0.txt"
                distribution = "repo"
            }
        }
        developers {
            developer {
                id = "chaoscaot"
                name = "Max Späth"
                url = "https://github.com/Chaoscaot"
            }
        }
        scm {
            url = "https://github.com/Chaoscaot/Assayer"
            connection = "scm:git:https://github.com/Chaoscaot/Assayer.git"
            developerConnection = "scm:git:ssh://git@github.com/Chaoscaot/Assayer.git"
        }
    }
}
