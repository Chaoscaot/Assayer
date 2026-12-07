# Assayer

Assayer tests Paper plugins inside a real Paper server. Its main users are coding agents that need
proof their plugin code works.

- **Testing a plugin with Assayer:** read [`skills/assayer/SKILL.md`](skills/assayer/SKILL.md).
  To use it from another repository, copy `skills/assayer/` into that repository's skills folder
  (`.claude/skills/` or `.agents/skills/`).
- **Changing Assayer itself:** `./gradlew build` builds and checks the harness and Gradle plugin.
  `cd examples/demo-plugin && ./gradlew test` runs the demo suite against a real server, and
  `cd examples/monorepo && ./gradlew test` the multi-project example. Run both
  before you finish. A change to `maven-plugin/` or `plugin-common/` also needs the Maven example:
  `./gradlew publishToMavenLocal`, then `cd examples/maven && ./mvnw test`. A change to the DSL updates `skills/assayer/` in the same
  commit.

The harness compiles against Paper server internals, once per group of Minecraft versions whose
internals it uses are the same. `build-logic/src/main/kotlin/PaperTarget.kt` lists the supported
versions, their groups ("lines") and default builds. Shared code is in `harness/src/main`; code
that differs between versions is in `harness/src/versions/<range>` (for example `1.21.5-26.1` or
`26.3+`), one object per difference, listed in `internal/version/Seams.kt`. Differences that need no
compile-time types branch on `Bukkit.getMinecraftVersion()` in `src/main` instead (`TickLoop`,
`ConsoleCapture`). Each line compiles the
range directories that hold all its versions. `harness` builds the newest line and
`harness/lines/<id>` the older ones.

To support a new Minecraft version, add it to `PaperTarget.LINES` and to the matrix in
`.github/workflows/paper-versions.yml`, run `./gradlew build`, and split a range directory where
it no longer compiles. Every line but the newest needs a `harness/lines/<id>/build.gradle.kts`, so
a new newest line also means adding one for the line that was newest before. Then run the demo
suite on the version with `cd examples/demo-plugin && ./gradlew test -PpaperVersion=<version>`,
and on every version whose line you changed. Names the harness reaches by reflection (`TickLoop`,
`awaitingPositionFromClient` in `Players.kt`, `allPacketCounts` in `FakeClient.kt`) don't fail the
compile; the demo suite catches them. A new newest version also means re-checking the logger names
and prefix `console()` captures in `internal/runtime/ConsoleCapture.kt`, and moving real clients
to it: `client-agent/` compiles against that version's vanilla client (fix it where it no longer
compiles; names it reaches by reflection are in `Commands.java`), and `RealClientSpec` in the demo
suite only runs on it, so update the version in `examples/demo-plugin/build.gradle.kts` and in the
Mesa step of `.github/workflows/paper-versions.yml`.
