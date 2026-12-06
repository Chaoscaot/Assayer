plugins {
    id("assayer.kotlin")
    `java-library`
    id("assayer.publish")
}

val preparePaperServer by tasks.registering(PreparePaperServer::class) {
    paperVersion = PaperTarget.VERSION
    paperBuild = PaperTarget.BUILD
    paperclipSha256 = PaperTarget.PAPERCLIP_SHA256
    outputDir = layout.buildDirectory.dir("paper-server")
}

dependencies {
    // Server internals (Mojang names) for the fake-player bridge. Never shipped.
    compileOnly(files(preparePaperServer.flatMap { it.outputDir.file("paper-${PaperTarget.VERSION}.jar") }))
    compileOnly(fileTree(preparePaperServer.flatMap { it.outputDir.dir("libraries") }))
    compileOnly("io.papermc.paper:paper-api:${PaperTarget.API}")

    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    // The oldest supported Platform: the engine only uses API every supported version has, and a
    // project on JUnit 5 keeps its own version (see JUnitTarget).
    implementation("org.junit.platform:junit-platform-engine:${JUnitTarget.MIN}")
}
