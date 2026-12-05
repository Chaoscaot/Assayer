---
name: assayer
description: Test a Paper (Minecraft server) plugin inside a real Paper server with Assayer. Use when writing, running or debugging tests for a Paper or Bukkit plugin, or when you need proof that plugin code works in-game.
---

# Testing Paper plugins with Assayer

Assayer runs your specs inside a real Paper server that Gradle starts for you. Players are
headless clients that log in over the real protocol. A green spec is proof the code works in a
running server, so use it as the check for every plugin change you make.

Built for Paper 26.3 build 273, Java 25, Gradle 9, JUnit Platform 6, Kotlin specs. The plugin
under test may be Java or Kotlin; the specs are Kotlin.

## 1. Set up the project

Skip this step if `./gradlew tasks --all` already lists `assayerConfig`.

There is no published release yet. Clone https://github.com/Chaoscaot/Assayer next to the plugin and include it as a
composite build in the plugin's `settings.gradle.kts`:

```kotlin
pluginManagement {
    includeBuild("../assayer")          // path to the Assayer checkout
    repositories { gradlePluginPortal(); mavenCentral() }
}
includeBuild("../assayer")

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}
```

Then in `build.gradle.kts`:

```kotlin
plugins {
    kotlin("jvm") version "2.4.20"
    id("de.maxsp.assayer")
}

kotlin { jvmToolchain(25) }

assayer {
    acceptEula = true   // https://aka.ms/MinecraftEULA
}
```

`acceptEula = true` accepts the Minecraft EULA on the user's behalf. Ask the user before you add
it to their build. Without it every spec fails with an explanation.

The plugin adds the harness, `paper-api` and the JUnit launcher to the test classpath. Your
plugin jar must contain its runtime libraries (Kotlin stdlib, for example), either through Shadow
(picked up automatically) or a fat `jar` task like
[`examples/demo-plugin/build.gradle.kts`](https://github.com/Chaoscaot/Assayer/blob/main/examples/demo-plugin/build.gradle.kts). Other
`assayer {}` options are in [reference.md](reference.md#gradle-configuration).

Done when `./gradlew test` starts a server and reports at least one spec.

## 2. Write a spec

Put specs in `src/test/kotlin`. One class per feature, extending `PaperSpec`:

```kotlin
import de.maxsp.assayer.*

class HealSpec : PaperSpec({
    tags(Tags.E2E)

    test("/heal restores health for players with permission") {
        val player = player { permission("myplugin.heal") }
        player.health = 5.0
        player.command("heal")
        player.health shouldBe 20.0
        player.lastMessage() shouldHaveText "You have been healed"
    }

    test("/heal is denied without permission") {
        val player = player()
        player.health = 5.0
        player.command("heal")
        player.health shouldBe 5.0
    }
})
```

Rules that keep specs correct:

- The constructor block runs twice: once in the Gradle JVM for discovery (no server there) and
  once in the server. Call Bukkit and plugin code only inside `test {}` and hooks.
- Test bodies run on the server main thread and may suspend. Wait with `awaitTicks(n)`,
  `awaitCondition { }` or `eventually { }`. A blocking wait (`Thread.sleep`, `future.get()`)
  freezes the server; put blocking I/O inside `async { }`.
- Get the live plugin with `plugin<MyPlugin>()`. It is the same instance the server loaded.
- Each test gets a fresh context. Players, spawned entities, listeners, recorders and blocks set
  with `setBlock` are removed when the test ends. Anything else you change in the world or the
  plugin's state stays for later tests, so restore it with `onCleanup { }`.
- Build in-world things at `origin`, a loaded spot that is 128 blocks away from every other
  test's `origin`.
- Player actions (`command`, `click`, `rightClick`, ...) return after the server processed the
  packet, so assert right after them. What the client received (`messages()`, `titles()`,
  `sounds()`) is `suspend` and waits for packets in flight.
- Vanilla also talks to players (advancements, join messages). Prefer
  `messages() shouldContainMessage "..."` over `lastMessage()` when other chat can follow.
- A listener or task that throws during a test fails that test. Call `allowServerErrors()` only
  when the test provokes the error on purpose.

Pick the cheapest kind of test that proves the behaviour:

| Behaviour | Test style |
|-----------|------------|
| Pure logic, no Bukkit types | plain JUnit Jupiter test in the same source set, no server |
| One class against real Bukkit objects | `PaperSpec` calling the class directly |
| Commands, events, config, scheduler wired together | `console(...)`, `expectEvent`, `recordEvents`, `callEvent` |
| What a player does and sees | `player()` plus client actions and received-packet accessors |
| Speed | `benchmark(...)`, `measureTicks(...)` |

The full DSL is in [reference.md](reference.md). Working examples of each style are in
[`examples/demo-plugin/src/test/kotlin`](https://github.com/Chaoscaot/Assayer/blob/main/examples/demo-plugin/src/test/kotlin/de/maxsp/demo).

## 3. Run and read results

```bash
./gradlew test                                   # everything
./gradlew test --tests 'com.example.HealSpec'    # one spec class
```

Filtering works per spec class. To narrow further, give tests a tag and register a tagged `Test`
task (see [reference.md](reference.md#running-subsets)).

The first run downloads and patches Paper (cached in `~/.gradle/caches/assayer`). After that,
server startup adds about 7 seconds per run, not per test.

When a test fails, read these instead of guessing:

| What | Where |
|------|-------|
| Assertion message, expected/actual, stack trace | `build/test-results/test/TEST-<Spec>.xml` |
| Server console for the whole run | `build/assayer/server/logs/latest.log` |
| Live console in Gradle output | add `showServerOutput = true` to `assayer {}` |

If no test ran at all, the server failed to start or the harness plugin never connected. The
Gradle output then carries the tail of the server log; read `latest.log` for the cause (missing
plugin dependency, bad `paper-plugin.yml`, plugin threw in `onEnable`).

Done when the spec covering your change is green and you have seen it fail without the change, or
you can name why that was not possible.

## Limits to plan around

- One server per run. Specs run one after another; world changes persist between tests.
- Paper plugins (`paper-plugin.yml`) cannot be disabled and re-enabled in the same server.
  `restart(plugin)` only works for `plugin.yml` plugins. Test `onDisable` logic by calling the
  code it calls.
- Another Minecraft version needs a matching Assayer release. Other builds of 26.3 probably work.
- Libraries your plugin loads outside its `runtimeClasspath` (a `PluginLoader`, for example) must
  go in `assayer { providedByPlugin.from(...) }`, or passing their types between test and plugin
  fails with `ClassCastException`.
- Plugins your plugin depends on (Vault, LuckPerms) go in `assayer { extraPlugins.from(...) }`.
