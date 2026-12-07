// The control agent of real clients (see RealClients in the harness). It runs inside the vanilla
// client of the newest Paper line's version and compiles against that client, which is
// unobfuscated from 26.1 on. The harness of the newest line embeds the jar; it is not published
// on its own.
plugins { java }

val prepareMinecraftClient = tasks.register<PrepareMinecraftClient>("prepareMinecraftClient") {
    minecraftVersion = PaperTarget.VERSION
    outputDir = layout.buildDirectory.dir("minecraft-client")
}

java.toolchain.languageVersion = JavaLanguageVersion.of(PaperTarget.CURRENT.java)
tasks.withType<JavaCompile>().configureEach { options.release = PaperTarget.CURRENT.java }

dependencies {
    compileOnly(fileTree(prepareMinecraftClient.flatMap { it.outputDir }) { include("**/*.jar") }.builtBy(prepareMinecraftClient))
}
