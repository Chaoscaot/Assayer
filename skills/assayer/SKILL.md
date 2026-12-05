---
name: assayer
description: Test a Paper (Minecraft server) plugin inside a real Paper server with Assayer. Use when writing, running or debugging tests for a Paper or Bukkit plugin, or when you need proof that plugin code works in-game.
---

# Testing Paper plugins with Assayer

Assayer runs your specs inside a real Paper server that Gradle starts for you. Players are
headless clients that log in over the real protocol, so a green spec shows the behaviour it
asserts happens in a running server, not against a mock.

Built for Paper 26.3 build 273, Java 25, Gradle 9, JUnit Platform 6 and Kotlin 2.4. The plugin
under test may be Java or Kotlin; the specs are Kotlin.

## 1. Set up the project

Skip this step if the build files already apply `de.maxsp.assayer`.

There is no published release yet. Clone Assayer next to the plugin and include it as a
composite build:

```bash
git clone https://github.com/Chaoscaot/Assayer ../assayer
```

`settings.gradle.kts`:

```kotlin
pluginManagement {
    includeBuild("../assayer")
    repositories { gradlePluginPortal(); mavenCentral() }
}
includeBuild("../assayer")
```

`build.gradle.kts`:

```kotlin
plugins {
    kotlin("jvm") version "2.4.20"   // an existing Kotlin plugin must be 2.3 or newer
    id("de.maxsp.assayer")
}

repositories { mavenCentral() }      // Assayer adds the PaperMC repository itself

kotlin { jvmToolchain(25) }

assayer {
    acceptEula = true   // https://aka.ms/MinecraftEULA
}
```

`acceptEula = true` accepts the Minecraft EULA on the user's behalf. Ask the user before you add
it to their build. Without it every spec fails with an explanation.

The plugin adds the harness, `paper-api` and the JUnit launcher to the test classpath. If the
build forbids project repositories (`FAIL_ON_PROJECT_REPOS`), set `configureDependencies = false`
and declare the PaperMC repository and those dependencies yourself.

Packaging rules:

- The plugin jar must carry its own runtime libraries: Shadow (picked up automatically), a fat
  `jar` task like the demo's `build.gradle.kts`, or Paper's `libraries:` / `PluginLoader`. For the
  last two, also add the libraries to `assayer { providedByPlugin.from(...) }`, or passing their
  types between test and plugin fails with `ClassCastException`.
- A Java plugin that does not bundle Kotlin: add `kotlin.stdlib.default.dependency=false` to
  `gradle.properties`. Otherwise Assayer expects the plugin jar to provide the Kotlin stdlib and
  the harness fails to load.
- Plugins your plugin depends on (Vault, LuckPerms) go in `assayer { extraPlugins.from(...) }`.

Other `assayer {}` options are in [reference.md](reference.md#gradle-configuration).

## 2. Write a spec

Put specs in `src/test/kotlin`. One class per feature, extending `PaperSpec`:

```kotlin
package com.example

import de.maxsp.assayer.*

class HealSpec : PaperSpec({
    tags(Tags.E2E)

    test("/heal restores health for players with permission") {
        val player = player { permission("myplugin.heal") }
        player.health = 5.0
        player.command("heal")
        player.health shouldBe 20.0
        player.messages() shouldContainMessage "You have been healed"
    }

    test("/heal is denied without permission") {
        val player = player()
        player.hasPermission("myplugin.heal").shouldBeFalse()
        player.health = 5.0
        player.command("heal")
        player.health shouldBe 5.0
        player.messages() shouldContainMessage "no permission"   // your plugin's denial text
    }
})
```

Assert a positive signal in denial tests too. Unchanged state alone also passes when the command
is missing.

Rules that keep specs correct:

- The constructor block runs twice: once in the Gradle JVM for discovery (no server there) and
  once in the server. Call Bukkit and plugin code only inside `test {}` and hooks.
- Test bodies run on the server main thread and may suspend. A blocking wait (`Thread.sleep`,
  `future.get()`) freezes the server; put blocking I/O inside `async { }`.
- Player actions (`command`, `click`, `rightClick`, ...) return after the server processed the
  packet, so their direct effects are visible on the next line. Effects the plugin schedules for
  later need `eventually { }`, `awaitCondition { }` or `expectEvent { }`.
- What the client received (`messages()`, `titles()`, `sounds()`) is `suspend` and first waits
  for every packet already sent. Vanilla also talks to players (advancements, join messages), so
  prefer `messages() shouldContainMessage` over `lastMessage()`.
- Get the live plugin with `plugin<MyPlugin>()`. It is the same instance the server loaded.
- `player { op = true; gameMode = ...; permission(...); location = ... }` applies after the join.
  Join listeners see a plain player. `op` is saved in `ops.json` and survives into later tests and
  runs for the same name, so use unnamed players or `onCleanup { player.isOp = false }`.
- Each test gets a fresh context. Players, spawned entities, listeners, recorders and blocks set
  with `setBlock` are removed when the test ends (`setBlock` restores block data only, not chest
  contents or sign text). Restore anything else you change with `onCleanup { }`.
- `beforeEach` shares the test's context. `beforeAll` has its own context that lives until the
  container ends; share values from it through a `lateinit var` in the spec body.
- Build in-world things at `origin`, a loaded spot 128 blocks away from every other test's.
- A listener that throws fails the test (exceptions logged at ERROR). Bukkit logs exceptions in
  scheduled tasks at WARNING, which does not fail the test, so assert the task's effect. Call
  `allowServerErrors()` only when the test provokes an error on purpose.

Pick the cheapest kind of test that proves the behaviour:

| Behaviour | Test style |
|-----------|------------|
| Pure logic, no Bukkit types | plain JUnit Jupiter test in the same source set, no server; needs `testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")` |
| One class against real Bukkit objects | `PaperSpec` calling the class directly |
| Commands, events, config, scheduler wired together | `console(...)`, `expectEvent`, `recordEvents`, `callEvent` |
| What a player does and sees | `player()` plus client actions and received-packet accessors |
| Speed | `benchmark(...)`, `measureTicks(...)` |

The full DSL is in [reference.md](reference.md). Working examples of each style are in
`../assayer/examples/demo-plugin/src/test/kotlin/`.

## 3. Run and read results

```bash
./gradlew test                                   # everything
./gradlew test --tests 'com.example.HealSpec'    # one spec class
```

Filtering works per spec class. To narrow further, give tests a tag and register a tagged `Test`
task (see [reference.md](reference.md#running-subsets)).

The first run downloads and patches Paper (cached in `~/.gradle/caches/assayer`). After that,
server startup adds about 7 seconds per run, not per test.

When a test fails, read the evidence instead of guessing:

| What | Where |
|------|-------|
| Assertion message, expected/actual, stack trace | `build/test-results/<task>/TEST-<fully.qualified.Spec>.xml` |
| Server console of the last run | `build/assayer/server/logs/latest.log` |
| Raw server process output, including early startup | `build/assayer/server/logs/assayer-server.log` |

Common failure messages:

| Message | Cause |
|---------|-------|
| `ServerCrashedException` on every spec | server did not start or the harness plugin did not load; read `assayer-server.log` (missing dependency plugin, bad plugin descriptor, `onEnable` threw, missing Kotlin stdlib) |
| one failure named after the spec class | the constructor threw during discovery: Bukkit call outside `test {}`, `Duplicate name`, no no-arg constructor |
| `Test timed out after 30s` | a wait never finished; raise `timeout =` only if the test is slow on purpose |
| `server stopped responding (main thread blocked?)` | blocking call on the main thread |
| `server logged an uncaught exception during the test` | a listener threw; the cause is attached |

Done when the spec covering your change is green and you have seen it fail without the change, or
you can name why that was not possible.

## Limits to plan around

- One server per run. Specs run one after another; world changes persist between tests.
- Paper plugins (`paper-plugin.yml`) cannot be disabled and re-enabled in the same server.
  `restart(plugin)` only works for `plugin.yml` plugins. Test `onDisable` logic by calling the
  code it calls.
- `console("cmd")` uses a sender with console permissions that is not a `ConsoleCommandSender`.
- Raw packet access (`packets<T>()`, `receivePacket`) needs server internals, which are not on the
  test classpath. Use the typed accessors.
- Another Minecraft version needs a matching Assayer release. Other builds of 26.3 probably work.
