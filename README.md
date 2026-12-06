<img src="assets/icon.svg" width="64" height="64" alt="">

# Assayer

A Gradle plugin and Kotlin DSL for testing Paper plugins. Tests run inside a real Paper server
that the plugin starts for you, and players are headless clients that log in over the real
network protocol. Results show up in Gradle and your IDE like any JUnit test.

```kotlin
class ShopSpec : PaperSpec({
    test("/heal needs permission") {
        val player = player { permission("demo.heal") }
        player.health = 5.0
        player.command("heal")
        player.health shouldBe 20.0
        player.lastMessage() shouldHaveText "You have been healed"
    }
})
```

Runs on Paper 1.21 to 26.3 (26.3 build 273 by default), Java 21 or 25 depending on the
version, and Gradle 9.

Coding agents: start with [`skills/assayer/SKILL.md`](skills/assayer/SKILL.md). It is a skill you
can copy into a plugin repository's `.claude/skills/` or `.agents/skills/` folder.

## Why a real server and not MockBukkit

I compared the two approaches before writing any code.

MockBukkit reimplements the Bukkit API in memory. It starts fast, but every method it hasn't
implemented throws `UnimplementedOperationException`. It also has no Paper plugin lifecycle
(bootstrappers, loaders, `paper-plugin.yml` dependencies), no Brigadier command tree, no
registries, no world generation and no vanilla game logic. A test passing against a mock tells
you the plugin works against the mock.

A real server costs about 5 seconds of startup per test run, once, not per test. In exchange
every API call, event, command and packet behaves exactly as in production. The demo suite caught
one bug that only real behaviour shows: vanilla announced the "Diamonds!" advancement in chat
right after the plugin's reward message, which broke a `lastMessage()` assertion.

So the harness spawns a server. Startup is kept short with a flat world, no nether or end, a
4-chunk view distance, a cached, pre-patched Paper jar and a class data sharing archive of the
classes Paper loads. With `parallelServers`, specs can also run on several servers at once.

## Quick start

```kotlin
// build.gradle.kts of your plugin
plugins {
    kotlin("jvm") version "2.4.20"
    id("de.chaoscaot.assayer") version "0.1.0"
}

kotlin { jvmToolchain(25) }

assayer {
    acceptEula = true // you accept https://aka.ms/MinecraftEULA
}
```

Put specs in `src/test/kotlin` and run `./gradlew test`. The plugin adds the harness, `paper-api`
and the JUnit launcher to the test classpath, downloads Paper and builds your plugin jar. A
project on JUnit 5 stays on JUnit 5.

Releases are on the Gradle Plugin Portal and Maven Central (`de.chaoscaot.assayer:harness`).
To build against a local checkout instead, include this repository as a composite build like
[`examples/demo-plugin/settings.gradle.kts`](examples/demo-plugin/settings.gradle.kts) does.

## How it works

```
Gradle test JVM                                Paper server process
───────────────                                ────────────────────
AssayerEngine (JUnit Platform)                  plugins/
  1. discovers PaperSpec classes                 YourPlugin.jar
  2. writes server.properties, eula,             assayer-runtime.jar  (generated)
     copies plugins, builds the                    = test classes + harness + test libraries
     harness plugin jar                             depends on YourPlugin with join-classpath
  3. starts Paper                    ────────►
  4. hands out specs one by one ◄─── socket ───► HarnessPlugin runs tests on the main thread
  5. reports results to JUnit  ◄───────────────  streams started/finished/failure per test
```

The generated harness plugin declares your plugin as a dependency with `join-classpath: true`.
Test classes therefore see the exact `Class` objects of your loaded plugin, and
`plugin<YourPlugin>()` returns the live instance.

Fake players connect through an in-memory Netty channel. Each one runs handshake, login,
configuration and play like a vanilla client, so `AsyncPlayerPreLoginEvent`, whitelist checks,
player data loading and join listeners all happen for real. The client answers keep-alives,
pings, teleport confirmations, chunk batches, known packs and the code of conduct, and reports
"world loaded" the way a client leaving the loading screen does. Player actions such as
`click()` or `attack()` build the serverbound packet a real client would send and hand it to the
server's packet handler, so the call returns after the server has processed it.

## Writing tests

A spec is a class extending `PaperSpec`. Its constructor block registers tests. That block also
runs in the Gradle JVM for discovery, so only call Bukkit inside `test {}` and hooks.

```kotlin
class MenuSpec : PaperSpec({
    tags(Tags.E2E)

    beforeEach { world.time = 1000 }

    describe("the server menu") {
        test("opens with the compass") { /* ... */ }
        xtest("not ready yet") { }
    }

    withData(0, -1, -100) { amount ->
        shouldThrow<IllegalArgumentException> { plugin<DemoPlugin>().stats.addDiamonds(player(), amount) }
    }
})
```

Test bodies are suspending functions on the server main thread. Waiting with `awaitTicks(20)` lets
the server keep ticking. Every test gets a fresh `TestContext`, and it removes the players,
entities, listeners and blocks the test created when the test ends.

Each kind of test below has a working example in [`examples/demo-plugin`](examples/demo-plugin/src/test/kotlin/de/chaoscaot/demo).

### Plain JVM unit tests

Logic that doesn't touch Bukkit doesn't need a server. Write a normal JUnit Jupiter test in the
same source set; Gradle runs it alongside the specs.
See [`PriceCalculatorTest`](examples/demo-plugin/src/test/kotlin/de/chaoscaot/demo/PriceCalculatorTest.kt).

### In-server unit tests

Test one class against real Bukkit objects instead of mocks.

```kotlin
test("diamonds accumulate") {
    val stats = plugin<DemoPlugin>().stats
    val player = player()
    stats.addDiamonds(player, 2)
    stats.addDiamonds(player, 3) shouldBe 5
}
```

### Integration tests

Commands, config, events and the scheduler, wired together as the plugin registers them.

```kotlin
console("greet").output shouldContain "Hello"          // the real console sender, output captured
val event = expectEvent<PlayerCommandPreprocessEvent> { alice.command("greet") }
val joins = recordEvents<PlayerJoinEvent>()             // records until the test ends
listen<BlockBreakEvent> { it.isCancelled = true }       // temporary listener
callEvent(MyCustomEvent(...))
eventually { player.actionBars().last() shouldHaveText "Go!" }
awaitCondition { !player.isOnline }
```

Commands that don't use Brigadier work the same way: `plugin.yml` commands with a
`CommandExecutor`/`TabCompleter`, and `Command` objects registered on the CommandMap by older
command frameworks. Paper routes them through the same dispatcher, so `console(...)`,
`player.command(...)` and `player.tabComplete(...)` test them like any other command. See
[`LegacyCommandSpec`](examples/demo-plugin/src/test/kotlin/de/chaoscaot/demo/LegacyCommandSpec.kt).

### End-to-end tests

Players driven through client packets.

| Call | Client action |
|------|---------------|
| `player(name) { op = true; gameMode = CREATIVE; location = origin; permission("x") }` | joins and waits until loaded |
| `join(name)` | returns `Joined` or `Denied(reason)`, for testing login rules |
| `player.command("heal")` | types `/heal` |
| `player.tabComplete("warp ar")` | presses Tab after `/warp ar`, returns the suggestions (empty if none) |
| `player.chat("hi")` | Bukkit's own chat pipeline |
| `player.rightClick(block, face)` / `rightClickAir()` / `leftClick(block)` | use item on block, use item, start digging |
| `player.interact(entity)` / `attack(entity)` | right-click and hit entities |
| `player.click(slot, Click.SHIFT_LEFT)` / `clickNumberKey` / `closeContainer()` | inventory clicks |
| `player.selectSlot(3)` / `dropHeldItem()` / `swapHands()` | hotbar, Q, F |
| `player.moveTo(location)` | movement packet |
| `player.quit()` | disconnects and waits for the quit |

What the client received:

```kotlin
player.messages()        // chat lines as Adventure components
player.lastMessage()
player.actionBars()
player.titles(); player.subtitles()
player.sounds()          // e.g. Key.key("entity.experience_orb.pickup")
player.kickReason        // reason on the disconnect screen
player.particles()       // type key, position, offset, speed, count
player.resourcePacks()   // resource pack requests: id, url, hash, required, prompt
player.clearReceived()   // forget the history above

// What the client shows right now, kept across clearReceived()
player.bossBars()        // name, progress, color, overlay, flags
player.sidebar()         // title and lines as drawn, with team prefixes and number formats
player.clientScoreboard() // objectives, display slots, teams
player.tabListHeader(); player.tabListFooter()
```

The scoreboard view is built from the packets, so it also covers libraries that send scoreboard
packets themselves instead of using a Bukkit `Scoreboard`. `packets<T>()` and `receivedPackets()`
return the raw server packets for everything else, but need server internals on the test
classpath.

These accessors are `suspend` on purpose. Paper holds outbound packets behind ones that aren't
ready (chunks waiting for light) and only drains that queue while the server ticks. Blocking the
main thread until a packet arrives can deadlock, so the accessor sends a ping down the same
connection and suspends until the client has seen it.

### Lifecycle and failure tests

Config reloads, failure handling and hooks. If a listener or a synchronous Bukkit scheduler task
(`runTask`, `runTaskLater`, `runTaskTimer`) throws while a test runs, Bukkit only logs it. The
harness watches the server log and Paper's scheduler error reports and fails the test with that
exception. Exceptions in async tasks and in Paper's global region, region and entity schedulers
do not fail the test, so assert the task's effect. Call `allowServerErrors()` in tests that provoke
errors on purpose.

To test what a plugin does on shutdown and startup, such as saving state in `onDisable` and
loading it in `onEnable`, call `restartServer()` between two tests at the top level of a spec. The
server stops, so every plugin goes through a real `onDisable`, and starts again in the same
directory with the world and plugin data it saved:

```kotlin
class RestartSpec : PaperSpec({
    test("the message of the day is only in memory while the server runs") {
        plugin<DemoPlugin>().motd = "Back after the restart"
    }

    restartServer()

    test("onDisable saved it and onEnable loaded it again") {
        plugin<DemoPlugin>().motd shouldBe "Back after the restart"
    }
})
```

Each restart costs a server start (about 5 seconds). Values kept in the spec body don't survive it,
only the server's files do. The server gets a new port unless `serverProperties` sets `server-port`.
`origin` and generated player names keep counting, so a test after the restart sees what an
earlier test built only at that test's coordinates. To find a player's saved data, join with the
same name in both tests, after the restart with `player("Alice") { keepPlayerData = true }`. The
spec's own `beforeAll` and `afterAll` run again on each server. A run that selects only the tests
on one side of a restart skips it. Tests after a restart usually depend on the ones before it, so
run the whole spec. If a plugin isn't enabled again after the restart, for example because its
`onEnable` threw, the rest of the spec fails; errors in `onDisable` only show in the server log,
so assert what it saved.

### Performance tests

```kotlin
val result = benchmark("lookup", iterations = 10_000) { stats.diamonds(player) }
result.p95 shouldBeLessThan 1.milliseconds

val ticks = measureTicks(ticks = 40) { repeat(20) { player() } }
ticks.meanMspt shouldBeLessThan 50.0
```

Both publish their numbers as JUnit report entries.

### Assertions

The DSL ships `shouldBe`, `shouldContain`, `shouldThrow`, `shouldHaveSize`, comparison matchers,
component matchers (`shouldHaveText`, `shouldContainText`, `shouldContainMessage`) and Bukkit
matchers (`shouldBeType`, `shouldContainItem`). Failures carry expected and actual values, so
IntelliJ shows a diff. kotlin.test, Kotest assertions and AssertJ work too.

## Running subsets

Tags become JUnit tags, so standard Gradle filtering works:

```kotlin
tasks.register<Test>("e2eTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("e2e") }
}
```

`./gradlew test --tests 'de.chaoscaot.demo.MenuSpec'` runs a single spec. Pass
`-PserverOutput=true` in the demo to see the server console.

## Configuration

```kotlin
assayer {
    acceptEula = true
    paperVersion = "1.21.4"                  // 1.21 to 26.3; default: 26.3
    paperBuild = 232                         // default: the tested build of paperVersion
    pluginJar = tasks.shadowJar.flatMap { it.archiveFile }  // automatic with the com.gradleup.shadow plugin
    extraPlugins.from(file("libs/LuckPerms.jar"))
    serverProperties.put("difficulty", "hard")
    jvmArgs = listOf("-Xmx3G")
    serverArgs = listOf("--max-players=150")  // passed to Paper after --nogui
    serverFiles.setFrom("src/shared-server", "src/test/server") // copied in order, later ones win
    worldTemplate = file("src/test/world")    // the default (if it exists); copied as the main world
    worldName = "world"                       // the main world's name (level-name)
    freshWorld = true                        // delete the world before each run
    showServerOutput = false                 // the log is always in build/assayer/server*/logs
    parallelServers = 2                      // default: 1
    fastForwardTicks = true                  // default: false
    providedByPlugin.from(configurations.named("pluginLibraries")) // libraries your PluginLoader adds
}
```

### Paper versions

`paperVersion` takes any Paper version from 1.21 to 26.3: 1.21, 1.21.1, 1.21.3 to 1.21.11, 26.1.1,
26.1.2, 26.2 and 26.3 (Paper has no 1.21.2 build). The Gradle plugin picks the harness built for
it, the paper-api for the tests and a default `paperBuild`; any other version fails with the list of
supported ones. To compile the plugin against the same API, use `assayer.paperApi`, a read-only
value with the paper-api dependency for `paperVersion`:

```kotlin
dependencies { compileOnly(assayer.paperApi) }
```

The server and the test JVM run on a toolchain of the oldest Java the version needs: Java 21 for
1.21.x, Java 25 from 26.1 on (`javaLauncher` changes it). Compile the plugin and the tests for that
Java too, e.g. `kotlin { jvmToolchain(21) }` for 1.21.x, or the server can't load them.

What differs on older versions:

- **Worlds.** A world folder only loads on the version that saved it or a newer one, and 26.1
  changed the layout (see [The main world](#the-main-world)). Keep one `worldTemplate` per layout,
  saved by the oldest version you test: the demo's `src/test/world` was saved by 26.1.1, and
  `src/test/world-1.21` by 1.21. Paper 1.21.x keeps a template's own difficulty instead
  of the one in `server.properties`. When you switch to an older `paperVersion`, the server
  directory (`build/assayer/server*`) starts over, since configs written by a newer Paper don't
  load.
- **Connection.** Before 26.3, fake players connect to the server's port over loopback TCP
  instead of an in-memory channel, because Paper's pre-login code needs a socket address.
  They connect to the `server-ip` (127.0.0.1 unless `serverProperties` changes it); Paper doesn't
  throttle connections from 127.0.0.1.
- **Joining.** Before 1.21.4 the client sends no "world loaded" packet, so `player()` returns
  once the server has ticked the new player, after every `PlayerJoinEvent` listener ran.
- **Entities.** Up to 1.21.11, `interact(entity)` sends what a vanilla client sends: an
  "interact at" packet, then an "interact" packet, so both `PlayerInteractAtEntityEvent` and
  `PlayerInteractEntityEvent` fire. Armor stands use up the first one, as in vanilla, so only
  `PlayerInteractAtEntityEvent` fires for them, unless the stand is a marker, the player holds a
  name tag or is in spectator mode. From 26.1 on the client sends one packet and
  Paper fires both events, for armor stands too.
- **Console.** Before 26.3 vanilla command feedback has no `System chat:` prefix in the log, so
  `console(...)` collects every line `MinecraftServer`'s logger prints during the command.
- **Raw packets.** `packets<T>()` and `receivePacket` use the server's own packet classes, which
  change between versions.

`./gradlew test -PpaperVersion=<version>` in `examples/demo-plugin` runs the demo suite on any of
these versions.

### Server files

Everything in `src/test/server` is copied into the server directory before each run, over the
harness defaults. Put Paper and plugin configs there in the layout the server uses:

```
src/test/server/
  server.properties              merged into the generated file, not replacing it
  bukkit.yml, spigot.yml
  config/paper-global.yml
  config/paper-world-defaults.yml
  plugins/YourPlugin/config.yml  replaces the plugin's default config
```

A file you delete from `src/test/server` is deleted from the server on the next run.
`serverProperties` in the build script win over the `server.properties` file. The file cannot
change `online-mode`, `enforce-secure-profile`, `white-list` or `enforce-whitelist`, which fake
players need off, `server-ip` or
`server-port`, which keep the server on a free local port, or `level-name`, which comes from
`worldName`. A `bukkit.yml` replaces the harness's one. Fake players connect from 127.0.0.1, which Paper
doesn't throttle; if `serverProperties` moves `server-ip`, keep `connection-throttle: -1` in it. `eula.txt` is
ignored; use `acceptEula`. Plugin jars don't belong here; add them with `extraPlugins`. Fake players
connect directly, so keep BungeeCord (`spigot.yml`) and Velocity forwarding (`paper-global.yml`)
off in copied configs.

### The main world

Tests that need a prepared map, such as arenas, regions or builds, get it from a world template:
a world folder in `src/test/world` that is copied as the main world before each run. With
`freshWorld = false` it is only copied when the world does not exist yet.

```
src/test/world/
  level.dat
  dimensions/minecraft/overworld/
    region/                      the map
    regions.yapion               plugin data the plugin reads from world.worldFolder
```

Since Minecraft 26.1, `world.worldFolder` is `dimensions/minecraft/overworld` inside the world, so
plugin data stored "in the world folder" belongs there. The easiest way to make a template is to
let a test server write the world and copy `<worldName>` out of a `build/assayer/server*`
directory (without `players/` and `session.lock`). Going by Paper 26.3's migration code (not
tested with a real older world), Paper migrates a world with `region/` next to `level.dat` every
time the template is copied in. It moves Minecraft's own files and leaves everything else in the
world root, where `world.worldFolder` no longer points.

`worldName` sets the main world's name (a `level-name` entry in `serverProperties` takes
precedence), which is what `Bukkit.getWorlds()[0].name` returns, for
plugins that read meaning from it (for example the owner's id on a per-player server). `serverArgs`
that would change what the harness manages are rejected: the world and plugin directories
(`--world-container`, `--level-name`, `--plugins`), the config files (`--config`, `--bukkit-settings`,
`--spigot-settings`, `--paper-dir`), `--online-mode`, `--port` and `--host`.

Each server takes the first free directory of `build/assayer/server`, `server-2`, `server-3` and
so on (see [Parallel servers](#parallel-servers-and-startup-cache)). Paper's patched jar and
libraries are cached in `~/.gradle/caches/assayer`, so only the first run downloads anything.

### Parallel servers and startup cache

By default one server runs every spec in discovery order. Set `parallelServers` above 1 and that
many servers start at once and take specs from a shared queue, slowest first by the previous
run's timings (`build/assayer/spec-durations.properties`). A spec runs on one server from start to
end, so its tests still run in order; `restartServer()` starts that server's JVM again in the same
directory. Specs on different servers share nothing, which also means:

- Every server is its own JVM with `jvmArgs`, so plan memory for all of them.
- Fixed ports collide: RCON, Query and plugin web servers or Votifier can't be shared. Leave
  them off, give plugins a free port where they accept 0, or run tests that need them on one server.
- External services such as a database or Redis are shared by all servers at once.

Gradle's `maxParallelForks` works as well: every forked test JVM starts its own servers. While a
server runs, it holds a lock on its directory (`build/assayer/server.lock` and so on), so the
servers of other forks, and of a second test run started at the same time from the IDE or another
terminal, take the next free directory instead of sharing one. A server whose test JVM is killed
stops itself, and its directory stays taken until it has. Plugin data, `ops.json` and, with
`freshWorld = false`, the world carry over per directory, and which directory a server gets can
change from run to run. On a file system without file locks (some network mounts), only the
servers of one test JVM are kept apart. Don't run `clean` while another test run is going: it
deletes the directories and locks that run is using.

The servers start Paper's jars directly instead of through Paperclip, so the JVM can map a class
data sharing archive of the classes Paper loads. The first run records it when the first server
of each test JVM stops, which adds about 15 seconds once per JDK, Paper build and `jvmArgs` (once
per fork with `maxParallelForks`). The archives live in `~/.gradle/caches/assayer/bundler/<version>/cds`
(the newest three are kept). Any class data
sharing flag in `jvmArgs`, such as `-Xshare:off`, turns this off. Runs on CI (the `CI` environment
variable is set) and runs with a Java agent or debugger use an existing archive but never record
one. Delete the `cds` directory to record it again. Paper runs on the system class loader this way, not Paperclip's.

### Fast-forwarding ticks

With `fastForwardTicks = true`, the server runs ticks back to back, up to 1000 a second, while a
test waits in `awaitTicks`, `nextTick`, `awaitCondition` or `eventually`. Scheduled tasks, growth
and other tick-based code see the same ticks as before, in less wall-clock time. The configured
tick rate stays 20 and players get no tick-rate packet, but `Bukkit.getTPS()` measures the real
spacing and reads higher. What doesn't speed up is everything that runs on the clock:

- Async work (`runTaskAsynchronously`, futures, chunk loading, databases) gets far less time per
  tick. After starting it, wait with `eventually` or `awaitCondition`, not a fixed `awaitTicks(n)`.
- Code that compares ticks with `System.currentTimeMillis()` sees a tick take about 1 ms.
- A failing `eventually` or `awaitCondition` runs up to 1000 ticks a second until its wall-clock
  timeout, so time of day, weather and growth move on further before the next test.

Joining, teleport confirmation and `measureTicks` run at normal speed. Leave the option
off for tests that rely on any of the above.

### Plugins from other projects

In a multi-project build, install a plugin that another project builds, such as a shared library
plugin, with the `assayerPlugin` configuration:

```kotlin
dependencies {
    compileOnly(project(":shared"))      // the shared plugin provides these classes on the server
    testImplementation(project(":shared"))
    assayerPlugin(project(":shared"))    // builds its jar and installs it on the test server
}
```

Gradle builds the jar before the tests run, using `shadowJar` if that project applies Shadow. The
shared plugin's classes and runtime libraries are left out of the harness jar, so tests use the
classes the server loaded from it. Don't bundle the shared plugin into your own plugin's jar. See
[`examples/monorepo`](examples/monorepo).

## Limitations

- **Paper 1.21 to 26.3 only.** The fake client uses server internals, so each Assayer release
  supports the versions it was built and tested for (see [Paper versions](#paper-versions)).
  Other builds of those versions probably work. Older Minecraft versions, and newer ones than the
  release knows, need a harness built for them.
- **Specs share their server.** Each spec runs on one server, after or alongside other specs. The
  context cleans up what it created, but other world changes persist between the tests and specs
  of one server. `origin` gives every test its own spot 128 blocks apart to keep them out of each
  other's way. Don't rely on one spec seeing another's changes; with `parallelServers` above 1
  or Gradle's `maxParallelForks` they may run on different servers.
- **No disabling and re-enabling a plugin in place.** Paper closes a plugin's class loader when it
  disables it, for `paper-plugin.yml` and `plugin.yml` plugins alike, so neither the plugin nor the
  tests can load its classes afterwards and Paper can't load it again either. `restart(plugin)`
  therefore always fails, and Kotlin code calling it doesn't compile. Use `restartServer()` between
  two tests instead, which costs a server start (see
  [Lifecycle and failure tests](#lifecycle-and-failure-tests)).
- **Libraries from a PluginLoader.** Libraries on your plugin's `runtimeClasspath` (Kotlin, for
  example) or in its `plugin.yml` `libraries:` list are left out of the harness jar so tests use the
  plugin's copy. Assayer can't see what a `PluginLoader` adds, or the `libraries:` of other plugins
  installed for the tests; put those libraries in `providedByPlugin`. Otherwise passing their types
  between test and plugin fails, and the failure names the class that was loaded twice. Tests run
  against the library versions the server loads for the plugin, not the ones on the test classpath.
- **Console output comes from the log.** `console(...)` collects the console sender's messages
  and vanilla feedback printed while the command runs, including `Bukkit.broadcast` messages, as
  plain text: `messages` lose their colours, plugin translations render in the JVM's default
  locale, and messages sent later or from another thread are missed.
- **Gradle builds only.** Specs need the config the Gradle plugin writes to
  `build/assayer/config.properties`, so Maven projects can't use Assayer. Other test runners, such
  as IntelliJ with "Run tests using: IntelliJ IDEA", work after `./gradlew assayerConfig`: the
  engine finds that file above the spec classes, within their Gradle project (above the working
  directory when IntelliJ puts the classes in the build's own `out/`), or reads
  `-Dassayer.config=<path>`. The server runs the plugin jar and test classes of
  that Gradle run, so add the `assayerConfig` task to the run configuration's "Before launch" list.
  Without it, a found config older than a spec class gets a warning, and tests the server's copy
  of the spec lacks are skipped.
- **Raw packets need server internals.** Typed accessors cover chat, action bars, titles,
  sounds, boss bars, the scoreboard, the tab list header and footer, particles and resource pack
  requests. Other packets (entity metadata, block changes sent to one client, custom payloads)
  only come through `packets<T>()`, and `receivePacket` takes server packets, which aren't on the
  test classpath by default.
- **JUnit 5.8.2 or newer.** The engine runs on JUnit Platform 1.8.2 (JUnit 5.8.2) and newer,
  including JUnit 6. Through JUnit's Gradle module metadata, the launcher Assayer adds follows the
  JUnit version your build already uses, also when JUnit only comes through another library such as
  `kotlin("test")`. A build with no JUnit of its own runs on Platform 1.8.2; add `junit-jupiter` in
  the version you want to change that. JUnit 5 versions before 5.8.2 are raised to 5.8.2; a build
  that enforces an older version is unsupported. A repository that serves JUnit without `.module`
  files, such as a `mavenLocal()` filled by Maven, leaves the launcher at 1.8.2, and discovery can
  fail with `TestEngine with ID 'junit-jupiter' failed to discover tests`. Then declare the launcher
  in your Platform version, e.g.
  `testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.2")` for JUnit 5.12.2.

## Repository layout

| Path | Contents |
|------|----------|
| `harness/` | DSL, assertions, JUnit engine, in-server runner, fake client; published as `harness` for the newest Paper version |
| `harness/src/versions/` | the code that differs between Minecraft versions, one directory per version range |
| `harness/lines/` | the harness for each older group of Paper versions, published as `harness-<group>` from the same sources |
| `gradle-plugin/` | `de.chaoscaot.assayer` Gradle plugin |
| `build-logic/` | the supported Paper versions (`PaperTarget.kt`), and patching the Paper server jar (from Mojang's jar plus Paper's bsdiff patch) so the harness compiles against server internals |
| `examples/demo-plugin/` | a Kotlin Paper plugin with 74 tests of every kind above; `-PpaperVersion=<version>` runs them on another Paper version |
| `examples/monorepo/` | a plugin and the shared library plugin it depends on, plus a `plugin.yml` plugin with `libraries:` that stays on JUnit 5, built in one Gradle build |

Build with `./gradlew build`; run the demo suite with `cd examples/demo-plugin && ./gradlew test`
and the multi-project example with `cd examples/monorepo && ./gradlew test`.

## Releasing

Publishing a GitHub release tagged `v<x.y.z>` runs [`release.yml`](.github/workflows/release.yml),
which publishes version `x.y.z` to Maven Central and the Gradle Plugin Portal. Bump the
`-SNAPSHOT` version in `gradle.properties` afterwards. If one target fails, run the workflow by
hand with the tag and only that target.

The workflow needs these repository secrets: `MAVEN_CENTRAL_USERNAME` and
`MAVEN_CENTRAL_PASSWORD` (a Central Portal user token), `SIGNING_KEY` (an ASCII-armored GPG
secret key), `SIGNING_KEY_PASSWORD`, and `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET` from the
Gradle Plugin Portal.

## License

[GPL-3.0-only](LICENSE)
