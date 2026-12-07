import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// One harness artifact (see PaperTarget). `harness` builds the newest line from harness/src/main;
// harness/lines/<id> builds an older line from the same sources. Code that differs between
// Minecraft versions lives in harness/src/versions/<range>, and a line compiles every
// range that contains all of its versions.
plugins {
    id("assayer.kotlin")
    `java-library`
    id("assayer.publish")
}

val line = if (project.name == "harness") PaperTarget.CURRENT else PaperTarget.line(project.name.removePrefix("harness-"))
val harnessDir = rootProject.layout.projectDirectory.dir("harness")
val target = line.target

if (line === PaperTarget.CURRENT) {
    val missing = PaperTarget.LINES.filter { it !== line && rootProject.findProject(":harness-${it.id}") == null }
    check(missing.isEmpty()) { "Harness lines without a project: add harness/lines/<id>/build.gradle.kts for ${missing.map { it.id }}" }
}

val rangeDirs = harnessDir.dir("src/versions").asFile.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.filter { dir ->
    val matching = line.releases.count { PaperVersions.inRange(dir.name, it.version) }
    check(matching == 0 || matching == line.releases.size) {
        "harness/src/versions/${dir.name} covers only part of harness line ${line.id} (${line.releases.map { it.version }})"
    }
    matching > 0
}

sourceSets.main {
    if (project.projectDir != harnessDir.asFile) {
        kotlin.srcDir(harnessDir.dir("src/main/kotlin"))
        resources.srcDir(harnessDir.dir("src/main/resources"))
    }
    rangeDirs.forEach { kotlin.srcDir(it) }
}

// Bytecode the oldest Java of the line's Paper versions can load.
java.targetCompatibility = JavaVersion.toVersion(line.java)
tasks.withType<JavaCompile>().configureEach { options.release = line.java }
kotlin.compilerOptions {
    jvmTarget = JvmTarget.fromTarget(line.java.toString())
    freeCompilerArgs.add("-Xjdk-release=${line.java}")
}

val preparePaperServer by tasks.registering(PreparePaperServer::class) {
    paperVersion = target.version
    paperBuild = target.build
    paperclipSha256 = target.paperclipSha256!!
    outputDir = layout.buildDirectory.dir("paper-server")
}

// Which Paper versions this artifact supports; the engine checks the server against it.
val writeLineInfo by tasks.registering {
    val versions = line.releases.joinToString(",") { it.version }
    val out = layout.buildDirectory.dir("generated/assayer-line")
    inputs.property("line", line.id)
    inputs.property("versions", versions)
    outputs.dir(out)
    doLast {
        out.get().file("assayer-line.properties").asFile.apply { parentFile.mkdirs() }
            .writeText("line=${line.id}\nversions=$versions\n")
    }
}
sourceSets.main { resources.srcDir(writeLineInfo) }

// Real clients (RealClients) run the agent, which compiles against the client of the newest
// line's version only. Older lines leave it out, and real clients fail there with an explanation.
if (line === PaperTarget.CURRENT) {
    val clientAgent = configurations.create("clientAgent") {
        isCanBeConsumed = false
        isTransitive = false
    }
    dependencies { clientAgent(project(":client-agent")) }
    val bundleClientAgent = tasks.register<Sync>("bundleClientAgent") {
        val version = PaperTarget.VERSION
        inputs.property("minecraftVersion", version)
        from(clientAgent) { rename { "client-agent.jar" } }
        into(layout.buildDirectory.dir("generated/assayer-client-agent/de/chaoscaot/assayer/internal/client"))
        doLast { destinationDir.resolve("client-agent.properties").writeText("minecraftVersion=$version\n") }
    }
    sourceSets.main { resources.srcDir(bundleClientAgent.map { layout.buildDirectory.dir("generated/assayer-client-agent").get() }) }
}

dependencies {
    // Server internals (Mojang names) for the fake-player bridge. Never shipped.
    compileOnly(files(preparePaperServer.flatMap { it.outputDir.file("paper-${target.version}.jar") }))
    compileOnly(fileTree(preparePaperServer.flatMap { it.outputDir.dir("libraries") }))
    compileOnly("io.papermc.paper:paper-api:${target.api}")

    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    // The oldest supported Platform: the engine only uses API every supported version has, and a
    // project on JUnit 5 keeps its own version (see JUnitTarget).
    implementation("org.junit.platform:junit-platform-engine:${JUnitTarget.MIN}")
}
