# Assayer

Assayer tests Paper plugins inside a real Paper server. Its main users are coding agents that need
proof their plugin code works.

- **Testing a plugin with Assayer:** read [`skills/assayer/SKILL.md`](skills/assayer/SKILL.md).
  To use it from another repository, copy `skills/assayer/` into that repository's skills folder
  (`.claude/skills/` or `.agents/skills/`).
- **Changing Assayer itself:** `./gradlew build` builds and checks the harness and Gradle plugin.
  `cd examples/demo-plugin && ./gradlew test` runs the demo suite against a real server, and
  `cd examples/monorepo && ./gradlew test` the multi-project example. Run both
  before you finish. A change to the DSL updates `README.md` and `skills/assayer/` in the same
  commit.

The harness compiles against Paper server internals for one build, set in
`build-logic/src/main/kotlin/PaperTarget.kt`. Changing that build means re-checking the fake
client in `harness/src/main/kotlin/de/chaoscaot/assayer/internal/client/`, the reflected fields
in `harness/src/main/kotlin/de/chaoscaot/assayer/internal/runtime/FastTicks.kt`, and the logger
names and prefix `console()` captures in `internal/runtime/ConsoleCapture.kt`.
