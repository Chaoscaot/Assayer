---
name: assayer
description: Test a Paper (Minecraft server) plugin inside a real Paper server with Assayer. Use when writing, running or debugging tests for a Paper or Bukkit plugin, or when you need proof that plugin code works in-game.
---

# Testing Paper plugins with Assayer

Assayer runs your specs inside a real Paper server that Gradle starts for you. Players are
headless clients that log in over the real protocol, so a green spec shows the behaviour it
asserts happens in a running server, not against a mock.

Runs on Paper 1.21 to 26.3 (26.3 build 273 by default), Java 21 for 1.21.x or Java 25 from 26.1
on, Gradle 9, JUnit 5.8.2+ or 6 and Kotlin 2.4. The plugin under test may be Java or Kotlin; the
specs are Kotlin.

## 1. Set up the project

Skip this step if the build files already apply `de.chaoscaot.assayer`.

Assayer is on the Gradle Plugin Portal and Maven Central, so `build.gradle.kts` only needs the
plugin with a version. Use the latest release from
https://github.com/Chaoscaot/Assayer/releases.

`build.gradle.kts`:

```kotlin
plugins {
    kotlin("jvm") version "2.4.20"
    id("de.chaoscaot.assayer") version "0.1.0"
}

repositories { mavenCentral() }      // Assayer adds the PaperMC repository itself

kotlin { jvmToolchain(25) }

assayer {
    acceptEula = true   // https://aka.ms/MinecraftEULA
}
```

Use Kotlin 2.4.20 or newer, and kotlinx-coroutines 1.11.0 or newer if the plugin bundles it. An
older copy in the plugin makes the tests load a second one, and passing Kotlin types between
test and plugin fails. A JDK 25 must be installed. `jvmToolchain(25)` also compiles the plugin
itself for Java 25; ask the user before raising it for a plugin that supports older servers.

For a plugin that targets an older server, set `paperVersion` (1.21 to 26.3; see
`reference.md` for the list) and compile for that server's Java, which Assayer also runs the
server and tests on. Versions before 26.3 and `assayer.paperApi` need an Assayer release newer than
0.1.0:

```kotlin
kotlin { jvmToolchain(21) }          // Java 21 for 1.21.x, 25 from 26.1 on
dependencies { compileOnly(assayer.paperApi) }   // the paper-api of paperVersion

assayer {
    acceptEula = true
    paperVersion = "1.21.4"
}
```

A `src/test/world` template must be saved by that version or an older one; 26.1 changed the
world layout.

`acceptEula = true` accepts the Minecraft EULA on the user's behalf. Ask the user before you add
it to their build. Without it every spec fails with an explanation.

The plugin adds the harness, `paper-api` and the JUnit launcher to the test classpath. If the
build forbids project repositories (`FAIL_ON_PROJECT_REPOS`), drop the `repositories {}` block,
add Maven Central and `https://repo.papermc.io/repository/maven-public/` to the settings
repositories, set `configureDependencies = false` and declare:

```kotlin
dependencies {
    testImplementation("de.chaoscaot.assayer:harness:0.1.0")   // harness-<group> for older versions, see reference.md
    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3") // 1.x.y on JUnit 5.x.y
}
```

On JUnit 5, use the launcher that matches the project's Jupiter (`1.12.2` for Jupiter `5.12.2`).
With the plugin's dependencies, the launcher follows the JUnit version the build already has,
including JUnit that comes through `kotlin("test")`, so do not upgrade a project to JUnit 6 for
Assayer. A build without any JUnit runs on Platform 1.8.2, the oldest the engine supports.

Packaging rules:

- The plugin jar must carry its own runtime libraries: Shadow, a fat `jar` task like the demo's `build.gradle.kts`, or Paper's `libraries:` / `PluginLoader`. Assayer
  reads your plugin's `plugin.yml` `libraries:` itself. For a `PluginLoader`, or the `libraries:` of
  another plugin installed for the tests, add the libraries to
  `assayer { providedByPlugin.from(...) }`, or passing their types between test and plugin fails
  with a message that the class is loaded twice.
- Assayer picks up `shadowJar` only for the `com.gradleup.shadow` plugin id. With another Shadow
  plugin set `pluginJar = tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }`. Do not
  relocate `kotlin` or `kotlinx`; the harness needs them under their real names.
- A Java plugin that does not bundle Kotlin: add `kotlin.stdlib.default.dependency=false` to
  `gradle.properties`. Otherwise Assayer expects the plugin jar to provide the Kotlin stdlib and
  the harness fails to load.
- Plugins your plugin depends on (Vault, LuckPerms) go in `assayer { extraPlugins.from(...) }`.
  One built by another project of the same build goes in
  `dependencies { assayerPlugin(project(":shared")) }` (plus `compileOnly` and `testImplementation`
  of it); do not bundle it into your own plugin jar.

Other `assayer {}` options are in [reference.md](reference.md#gradle-configuration).

## 2. Write a spec

Put specs in `src/test/kotlin`. One class per feature, extending `PaperSpec`:

```kotlin
package com.example

import de.chaoscaot.assayer.*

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
  once in the server. Call Bukkit and plugin code only inside `test {}` and hooks. Test names,
  group names and `withData` rows must come out identical both times, or a test is reported as
  skipped ("not in the server's copy of the spec").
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
  Join listeners see the player without them (but with any op status saved earlier). `op` is saved in `ops.json` and survives into later tests and
  runs, and generated names (`Tester1`, ...) repeat every run. Prefer `permission(...)`; when you
  need op, add `onCleanup { player.isOp = false }`.
- Each test gets a fresh context. Players, spawned entities, listeners, recorders and blocks set
  with `setBlock` are removed when the test ends (`setBlock` restores block data only, not chest
  contents or sign text). Restore anything else you change with `onCleanup { }`.
- `beforeEach` shares the test's context. `beforeAll` has its own context that lives until the
  container ends; share values from it through a `lateinit var` in the spec body.
- Build in-world things at `origin`, a loaded spot 128 blocks away from every other test's.
- Code in a test or hook that throws fails it directly. Exceptions Bukkit catches and logs are
  different: a listener or synchronous Bukkit scheduler task (`runTask`, `runTaskLater`,
  `runTaskTimer`) that throws during a test or its `beforeEach`/`afterEach` fails the test, but
  async tasks, Paper's global region/region/entity schedulers, plugin startup and anything during
  `beforeAll`/`afterAll` do not. Assert the effect of those. Call `allowServerErrors()` only when
  the test provokes an error on purpose.

Pick the cheapest kind of test that proves the behaviour:

| Behaviour | Test style |
|-----------|------------|
| Pure logic, no Bukkit types | plain JUnit Jupiter test in the same source set, no server; needs `testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")`, or the 5.x version the project already uses |
| One class against real Bukkit objects | `PaperSpec` calling the class directly |
| Commands (Brigadier and `plugin.yml`/CommandMap ones alike), events, config, scheduler wired together | `console(...)`, `player.command(...)`, `player.tabComplete(...)`, `expectEvent`, `recordEvents`, `callEvent` |
| What a player does and sees | `player()` plus client actions and received-packet accessors |
| Speed | `benchmark(...)`, `measureTicks(...)` |

The full DSL is in [reference.md](reference.md). Working examples of each style are in
[`examples/demo-plugin/src/test/kotlin/`](https://github.com/Chaoscaot/Assayer/tree/main/examples/demo-plugin/src/test/kotlin/de/chaoscaot/demo).

## 3. Run and read results

```bash
./gradlew test                                   # everything
./gradlew test --tests 'com.example.HealSpec'    # one spec class
```

Filtering works per spec class. To narrow further, give tests a tag and register a tagged `Test`
task (see [reference.md](reference.md#running-subsets)).

The first run downloads and patches Paper (cached in `~/.gradle/caches/assayer`). After that,
server startup adds about 5 seconds per run, not per test. The first run on a machine also records
a startup cache, which adds about 15 seconds once.

When a test fails, read the evidence instead of guessing:

| What | Where |
|------|-------|
| Assertion message, expected/actual, stack trace | `build/test-results/<task>/TEST-<fully.qualified.Spec>.xml` |
| Server console of the last run | `build/assayer/server/logs/latest.log` (parallel servers, forks or concurrent runs: also `server-2/`, `server-3/`, ...; take the newest) |
| Raw server process output, including early startup | `build/assayer/server/logs/assayer-server.log` (same for the other server directories) |

Common failure messages:

| Message | Cause |
|---------|-------|
| `ServerCrashedException` on every spec | server did not start or the harness plugin did not load; read `assayer-server.log` (missing dependency plugin, bad plugin descriptor, constructor or `onLoad` threw, missing Kotlin stdlib) |
| `NoClassDefFoundError` for your plugin's classes | `onEnable` threw and Bukkit disabled the plugin; tests still run, and ones that only check unchanged state can pass. `latest.log` shows `Error occurred while enabling` |
| Gradle: `TestEngine with ID 'assayer' failed to discover tests` | discovery itself broke, e.g. a tag that is not a valid JUnit tag (spaces); rerun with `--stacktrace` |
| Gradle: `TestEngine with ID 'junit-jupiter' (or another engine) failed to discover tests` | rerun with `--stacktrace`. If the cause mentions unaligned versions, or `junit-platform-launcher` on the test runtime classpath is older than `junit-platform-engine`, JUnit came from a repository without Gradle module metadata (`.module` files), such as a `mavenLocal()` filled by Maven; declare `testRuntimeOnly("org.junit.platform:junit-platform-launcher:<Platform version>")` (`1.12.2` for Jupiter `5.12.2`, `6.1.3` for `6.1.3`) |
| `No Assayer config found` | the specs ran outside Gradle without a config; run them with `./gradlew test`, or run `./gradlew assayerConfig` before each run with another runner (the server runs the jar and test classes that task built) |
| one failure named after the spec class | the constructor threw during discovery: Bukkit call outside `test {}`, `Duplicate name`, no no-arg constructor |
| `Test timed out after 30s` | a wait never finished; raise `timeout =` only if the test is slow on purpose |
| `The server stopped while tests were running` | crash, `System.exit`, out of memory, or Paper's watchdog after the main thread blocked (thread dump in `latest.log`) |
| `server stopped responding (main thread blocked?)` | blocking call on the main thread |
| `server logged an uncaught exception during the test` | a listener or Bukkit scheduler task threw; the cause is attached |

Done when the spec covering your change is green and you have seen it fail without the change, or
you can name why that was not possible.

## Limits to plan around

- One server runs all specs unless the build sets `parallelServers` or Gradle's
  `maxParallelForks` (every fork starts its own servers). Then specs are spread over several
  servers; each is a JVM with `jvmArgs`, and fixed ports (`rcon.port`, plugin web servers) or
  external databases are shared and can collide. A spec runs on one server, its tests in order;
  world changes persist between the tests and specs of one server. Never make one spec depend on
  another. A second test run started at the same time works too: every server locks the first
  free `build/assayer/server*` directory, so which directory a spec's server gets can change
  between runs. On a file system without file locks (some network mounts) only one test JVM may
  run at a time. A server crash names its log file. Otherwise, to find which server ran a spec,
  search the newest `latest.log` files for its test player names or messages; older ones may be
  left from earlier runs, newer ones from a run going on at the same time.
- With `fastForwardTicks = true`, ticks run back to back while a test waits for them. Tick counts
  stay right, but each tick takes about 1 ms: async work and anything on the clock gets far less
  time per tick. After async work, wait with `eventually`/`awaitCondition`, never a fixed
  `awaitTicks(n)`; tests that measure real time against ticks need the option off.
- The world is reset every run (with `freshWorld`, the default), but the rest of each
  `build/assayer/server*` directory is not: plugin data folders (saved `config.yml`, databases),
  `ops.json` and ban lists survive, and with `freshWorld = false` the world too. A run may land in
  a different directory than the last one. Put configs the tests
  rely on in `src/test/server` (same layout as the server directory, e.g.
  `plugins/<PluginName>/config.yml`); they are copied in every run. Otherwise, after changing a
  default config or database schema, delete `build/assayer/server*/plugins/<PluginName>`. For a
  full reset, including ops and bans, run `./gradlew clean`.
- Tests that need a prepared map get it from `src/test/world`, a world folder copied as the main
  world before each run (with `freshWorld`, the default); `worldName` sets the world's name. Since Minecraft 26.1, `world.worldFolder`
  is `<world>/dimensions/minecraft/overworld`, so plugin data the plugin reads from the world
  folder goes there in the template.
- A plugin can't be disabled and re-enabled in the same server: Paper closes its class loader,
  and `restart(plugin)` always fails. To test `onDisable`/`onEnable` (saving and loading state),
  call `restartServer()` between two tests at the top level of the spec. It stops the server and
  starts it again in the same directory, which costs a server start (about 5 s). Only the server's
  files carry over, not values in the spec body; the spec's `beforeAll`/`afterAll` run again on each
  server. `origin` and generated player names keep counting, so to reach a player's saved data
  join with the same name in both tests, after the restart with
  `player("Alice") { keepPlayerData = true }`. Running only the tests on one side of it skips the
  restart, so run the whole spec. A plugin that isn't enabled again after the restart fails the
  rest of the spec; errors in `onDisable` only show in the server log, so assert what it saved.
- `console("cmd")` runs as the real `ConsoleCommandSender` and captures what the console prints
  during the call (including `Bukkit.broadcast` messages) as plain text: no colours, nothing sent
  later or from another thread.
- Raw packet access (`packets<T>()`, `receivePacket`) needs server internals, which are not on the
  test classpath. Use the typed accessors: chat, action bars, titles, sounds, particles, resource
  packs, boss bars, sidebar/scoreboard and tab list. Entity metadata, single-client block changes
  and custom payloads have no typed accessor yet.
- Only Paper 1.21 to 26.3 are supported; another `paperVersion` fails with the supported list.
  Before 26.3 the fake players connect over loopback TCP, before 1.21.4 `player()` waits for the
  first server tick instead of a "world loaded" packet, and up to 1.21.11 `interact(entity)` fires
  both `PlayerInteractAtEntityEvent` and `PlayerInteractEntityEvent`; an armor stand can use up
  the first, and then only that one fires, as with a vanilla client. Switching to an older version
  starts the server directory over.
