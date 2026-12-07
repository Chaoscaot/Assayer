# Assayer DSL reference

Everything below is in package `de.chaoscaot.assayer`; `import de.chaoscaot.assayer.*` brings it in.
Source of truth: [`harness/src/main/kotlin/de/chaoscaot/assayer/`](https://github.com/Chaoscaot/Assayer/tree/main/harness/src/main/kotlin/de/chaoscaot/assayer) (`PaperSpec.kt`,
`TestContext.kt`, `Players.kt`, `Assertions.kt`, `EventRecorder.kt`).

## Spec structure

```kotlin
class ShopSpec : PaperSpec({
    tags(Tags.INTEGRATION)                     // UNIT, INTEGRATION, E2E, PERFORMANCE, SLOW, or any valid JUnit tag ("player-join")

    beforeAll { }; afterAll { }                // once per container; own context, lives until the container ends
    beforeEach { }; afterEach { }              // around every nested test

    test("name", "extra-tag", timeout = 30.seconds) { }   // timeout is wall clock, default 30s
    it("alias of test") { }
    xtest("reported as skipped") { }

    describe("group") { /* nested tests and hooks */ }    // also context(...), xcontext(...)

    withData(0, -1, -100) { amount -> }        // one test per row, named by toString()
    withData(rows, name = { "case $it" }) { row -> }

    restartServer()                            // top level only: stop the server here and start it again
    test("after the restart") { }              // runs on the new server; plugin data and world kept
})
```

Test names must be unique within their container. `restartServer()` costs a server start; the
spec's `beforeAll`/`afterAll` run again on each server, and values in the spec body don't carry over. The server
gets a new port unless `serverProperties` sets `server-port`. `origin` keeps counting, so a test
after the restart sees what an earlier test built only at that test's coordinates. With
`parallelServers` above 1, a spec stays on one server and `restartServer()` restarts that
server's JVM in the same directory.

## TestContext (receiver of every test and hook)

| Member | Purpose |
|--------|---------|
| `server`, `world`, `harness` | Bukkit server, main overworld, the harness's own plugin (owner for tasks and listeners) |
| `origin` | loaded ground location, unique per test |
| `testPath` | display path, e.g. `ShopSpec > /shop > opens` |
| `plugin<T>()`, `plugin("Name")` | live plugin instance |
| `restart(plugin)` | doesn't compile in Kotlin; already compiled callers fail (Paper closes a disabled plugin's class loader). Use `restartServer()` in the spec |
| `player(name) { ... }` | join a fake client, wait until loaded, fail if denied |
| `join(name) { ... }` | returns `JoinResult.Joined(player)` or `JoinResult.Denied(reason)` |
| `players` | players this test created that are still online |
| `awaitTicks(n)`, `nextTick()` | suspend while the server ticks (back to back with `fastForwardTicks`) |
| `awaitCondition(timeout = 5.seconds, message) { bool }` | poll once per tick |
| `eventually(timeout = 5.seconds) { assertions }` | retry every tick until no `AssertionError`/`IllegalStateException` |
| `async { }` | run blocking work off the main thread, resume on it |
| `console("cmd")` | run as the real console sender (`server.consoleSender`); `CommandResult(success, messages)` holds what the console printed during the call, as plain text (plugin translations in the JVM's default locale); `.output` joins it |
| `callEvent(event)` | fire through the plugin manager, returns the event |
| `listen<E>(priority) { e -> }` | temporary listener |
| `recordEvents<E>(priority, filter)` | `EventRecorder<E>` until the test ends |
| `expectEvent<E>(timeout, filter) { action }` | run action, return first matching event or fail |
| `awaitEvent<E>(timeout, filter)` | wait for the next matching event |
| `expectNoEvent<E>(settle = 1, filter) { action }` | fail if a matching event fires during action plus `settle` ticks |
| `blockAt(x, y, z)` | block lookup in `world` |
| `setBlock(location, material)` | set block, restored after the test |
| `spawn<T>(location = origin) { configure }` | spawn entity, removed after the test |
| `benchmark(name, iterations = 1000, warmup = 100) { }` | `BenchmarkResult(mean, median, p95, max)`, also published as a JUnit report entry |
| `measureTicks(ticks = 100) { during }` | `TickStats(meanMspt, maxMspt, ticks)`, also published as a JUnit report entry |
| `allowServerErrors()` | logged server exceptions no longer fail this test |
| `report(key, value)` | JUnit report entry |
| `onCleanup { }` | run at test end, last registered first |

### PlayerOptions (block of `player {}` and `join {}`)

```kotlin
player("Alice") {
    op = true
    gameMode = GameMode.CREATIVE
    location = origin
    permission("shop.use", "shop.admin")   // granted through an attachment on the harness plugin
    locale = "de_de"
    keepPlayerData = true                  // default false: saved data is deleted before joining
    joinTimeout = 15.seconds
    afterJoin { p -> p.inventory.addItem(ItemStack(Material.DIAMOND)) }
}
```

Without a name, players are called `Tester1`, `Tester2`, ...

`realClient = true` joins with a real Minecraft client instead of the in-process one; it can't
be combined with `locale`. See "Real clients".

## Player actions (extension functions on `Player`)

Each builds the serverbound packet a vanilla client sends. Effects are visible when the call
returns. Call them on the main thread (test bodies already are).

| Call | Client action |
|------|---------------|
| `command("heal")` | types `/heal` (leading `/` optional) |
| `tabComplete("warp ar")` | suspend; presses Tab after `/warp ar`, returns suggestions (empty if none); covers Brigadier, `TabCompleter` and tab-complete events |
| `chat("hi")` | Bukkit's `Player.chat`, full chat pipeline |
| `rightClick(block, face = UP, hand = HAND)` | use held item on block; must be in reach |
| `rightClickAir(hand)` | use held item |
| `leftClick(block, face)` | start digging; breaks instantly in creative |
| `finishBreaking(block, face)` | stop digging, after the break time in survival |
| `interact(entity, hand)` | right-click entity |
| `attack(entity)` | hit entity |
| `selectSlot(0..8)` | hotbar selection |
| `dropHeldItem(wholeStack = false)` | Q / Ctrl+Q |
| `swapHands()` | F |
| `click(slot, Click.LEFT)` | click raw slot of the open view (top inventory first, then player inventory) |
| `clickNumberKey(slot, hotbarKey)` | number key while hovering a slot |
| `closeContainer()` | Escape; `InventoryCloseEvent.Reason.PLAYER` |
| `moveTo(location, onGround = true)` | movement packet; large jumps are rejected as "moved too quickly" |
| `quit()` | disconnect and wait for the quit |
| `receivePacket(packet)` | send any serverbound packet (needs server internals, not on the test classpath by default) |
| `isTestPlayer` | true for harness clients, real ones included |

`Click` values: `LEFT`, `RIGHT`, `SHIFT_LEFT`, `SHIFT_RIGHT`, `MIDDLE`, `DROP`, `CONTROL_DROP`,
`DOUBLE_CLICK`, `SWAP_OFFHAND`.

## What the client received (suspending)

Paper sends queued packets only while the server ticks, so these calls suspend until the client
has seen everything sent so far (a ping sent down the same connection) instead of blocking the
main thread, which could deadlock.

| Call | Returns |
|------|---------|
| `messages()` | chat box lines (system and player chat) as Adventure `Component`s, oldest first |
| `lastMessage()` | newest chat line or null |
| `actionBars()` | action bar texts |
| `titles()`, `subtitles()` | title texts |
| `sounds()` | sound keys, e.g. `minecraft:entity.experience_orb.pickup` |
| `particles()` | `ReceivedParticle(type, position, offset, speed, count, force)`; `type` is a key, compare with `Particle.FLAME.key()` |
| `resourcePacks()` | `ReceivedResourcePack(id, url, hash, required, prompt)` for each request |
| `bossBars()` | boss bars shown now, top to bottom: `ClientBossBar(id, name, progress, color, overlay, flags)` with Adventure enums |
| `sidebar()` | sidebar shown now or null: `title` and `lines` (`text`, `score`, `scoreText`) as drawn, team prefix/suffix and number formats applied, highest score first |
| `clientScoreboard()` | `ClientScoreboard`: `objectives` (with `scores`), `displaySlots`, `teams`, `sidebar`, `objectiveIn(slot)`, `teamOf(entry)`; built from packets, so it covers libraries that send scoreboard packets themselves |
| `tabListHeader()`, `tabListFooter()` | tab list texts shown now (empty if none sent) |
| `packets<T>()` | raw clientbound packets of type `T` (needs server internals, not on the test classpath by default) |
| `receivedPackets()` | all clientbound packets (needs server internals, not on the test classpath by default) |
| `clearReceived()` | forget the history so far; `bossBars()`, `sidebar()`, `clientScoreboard()` and the tab list keep what the client shows |
| `syncClient()` | wait until every packet sent so far arrived; usually returns within the tick, so use `eventually`/`nextTick` for scheduled work |
| `kickReason` | disconnect-screen reason or null (not suspending) |

## Real clients

`player { realClient = true }` joins with a real, unmodified Minecraft client in its own JVM
instead of the in-process one. It decodes every packet over TCP and renders offscreen, so a test
sees what a player would: a packet the client can't read disconnects it, and its screens, chat
and screenshots come from the client itself. The player actions and received-packet calls above
work for these players too; the received-packet calls read what the server sent them from the join
event on, so packets sent earlier in the login (the login packet, the scoreboard at join) are
missing. A denied join's `JoinResult.Denied.reason` is plain text.

```kotlin
test("the menu shows the reward", timeout = 3.minutes) {   // room for the first client start
    val player = player { realClient = true }
    ServerMenu.open(player)
    val menu = player.realClient.screen().shouldNotBeNull()
    menu.title shouldBe "Server Menu"
    menu.items[4]?.type shouldBe Material.DIAMOND.key()
    player.realClient.click(4)                   // through the client's own container code
    player.realClient.chatLines() shouldContain "You claimed your daily diamond"
}
```

| Call on `player.realClient` | Does |
|------|------|
| `command("heal")` | the client sends `/heal` like a player pressing Enter; returns once the server handled it |
| `chat("hi")` | the client sends a chat message; Paper handles chat off the main thread, so wait with `eventually` |
| `click(slot, Click.LEFT)` | clicks a raw slot of the client's open container; returns once the server handled it; fails without one |
| `closeContainer()` | Escape on the open container; fails without one |
| `screen()` | `ClientScreen(type, title, items)` the client shows, or null in game; `items` maps raw slots to `ClientItem(type, amount, name)` |
| `chatLines()` | chat lines the client shows, oldest first, plain text |
| `view()` | `RealClientView(screen, chat, disconnectReason)` in one call |
| `screenshot(name)` | PNG of what the client renders, under `<server dir>/real-clients/screenshots/`; returns the file |

The client actions and view calls first wait until the client handled every packet sent so far,
so a click right after the server opened a container hits that container.

Limits:

- Only on the Paper version the Assayer release was built for (26.3 for this one); others fail
  with the version needed. Only tested on Linux x86_64.
- The first use on a machine downloads the client and its libraries (about 130 MB, no sounds)
  into Assayer's cache next to the Paper downloads (`~/.gradle/caches/assayer/client` for Gradle).
- Starting a client takes 10 to 20 seconds and up to 2 GB of memory, and counts towards the test's
  `timeout` (30 s by default), so give tests that may start one a longer `timeout`. Each server
  starts a client when a test first asks for one and reuses it, under the new name, in later
  tests; a test with two real players starts a second.
- It renders through SDL's offscreen driver and OpenGL. Without a GPU that needs Mesa
  (`libegl1` and `libgl1-mesa-dri` on Debian and Ubuntu).
- The client uses `en_us`; `locale` can't be set. It moves on its own (gravity, the server's
  corrections), so prefer its own actions over server-side ones like `moveTo` for it.
- The client's log is `<server dir>/real-clients/<n>/logs/`; a client that fails to start or join
  names it in the error.

## Assertions

Failures carry expected and actual values. kotlin.test, Kotest assertions and AssertJ also work.

- Values: `shouldBe`, `shouldNotBe`, `shouldBeNull()`, `shouldNotBeNull()`, `shouldBeTrue()`,
  `shouldBeFalse()`, `shouldBeInstanceOf<T>()`
- Comparisons: `shouldBeGreaterThan`, `shouldBeLessThan`, `shouldBeAtLeast`, `shouldBeAtMost`,
  `shouldBeIn(range)`
- Collections: `shouldContain`, `shouldNotContain`, `shouldHaveSize`, `shouldBeEmpty()`,
  `shouldNotBeEmpty()`
- Strings: `shouldContain`, `shouldStartWith`
- Exceptions: `shouldThrow<T> { }` returns the exception, `shouldNotThrow { }`
- Components: `plainText()`, `shouldHaveText` (exact plain text), `shouldContainText`,
  `List<Component>.shouldContainMessage`, `shouldNotContainMessage`
- Bukkit: `Block.shouldBeType`, `Location.shouldBeType`, `ItemStack?.shouldBeItem`,
  `Inventory.shouldContainItem(material, amount = 1)` (at least `amount` in total), `shouldNotContainItem`
- `fail("message")`

### EventRecorder

`events`, `count`, `first`, `last`, `clear()`, `stop()`, `shouldHaveFired(times = null)`,
`shouldNotHaveFired()`. Records cancelled events too.

## Running subsets

Tags become JUnit tags. Register a task per tag:

```kotlin
tasks.register<Test>("e2eTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("e2e") }
}
```

## Gradle configuration

```kotlin
assayer {
    acceptEula = true
    paperVersion = "1.21.4"                   // 1.21 to 26.3 (see below); default: 26.3
    paperBuild = 232                          // default: the tested build of paperVersion; other builds probably work
    pluginJar = tasks.named<Jar>("myJar").flatMap { it.archiveFile }   // default: jar, or shadowJar if `com.gradleup.shadow` is applied
    extraPlugins.from(file("libs/LuckPerms.jar"))   // for another project's plugin: dependencies { assayerPlugin(project(":shared")) }
    serverProperties.put("difficulty", "hard")  // wins over src/test/server/server.properties
    serverFiles.setFrom("src/shared-server", "src/test/server") // default: src/test/server; copied in order, so src/test/server wins
    worldTemplate = file("src/test/world")    // default if it exists: world folder copied as the main world; worldTemplate.unsetConvention() turns it off
    worldName = "world"                       // main world's name, Bukkit.getWorlds()[0].name; a level-name in serverProperties wins
    serverArgs = listOf("--max-players=150")  // Paper arguments; ones that move worlds, plugins or configs are rejected
    jvmArgs = listOf("-Xmx3G")                // default -Xms1G -Xmx2G
    startupTimeoutSeconds = 300L
    shutdownTimeoutSeconds = 60L              // how long a server may take to stop after the last spec
    freshWorld = true                         // default: delete the world before each run
    showServerOutput = false                  // log is always in build/assayer/server*/logs
    parallelServers = 2                       // default: 1; each server is a JVM with jvmArgs; maxParallelForks works too
    fastForwardTicks = true                   // default: false; ticks run back to back while a test waits for them
    providedByPlugin.from(configurations.named("pluginLibraries"))   // libraries your PluginLoader adds; plugin.yml libraries: are read automatically
    configureDependencies = true              // add PaperMC repo and test dependencies
}
```

`assayer.paperApi` is read-only: the paper-api dependency for `paperVersion`, for
`compileOnly(assayer.paperApi)`. `javaLauncher` defaults to Java 21 for 1.21.x and Java 25 from
26.1 on. The engine needs JUnit Platform 1.8.2 (JUnit 5.8.2) or newer; older JUnit 5 versions are
raised to 5.8.2, and a build that enforces an older one is unsupported.

Supported versions and the harness artifact each uses (for `configureDependencies = false`, which
also leaves out paper-api: `<version>-R0.1-SNAPSHOT` before 26.1, `<version>.build.<build>-<channel>`
from 26.1 on, e.g. `26.3.build.273-stable`):

| `paperVersion` | Harness artifact | Java |
| --- | --- | --- |
| 1.21, 1.21.1 | `harness-1.21.1` | 21 |
| 1.21.3 | `harness-1.21.3` | 21 |
| 1.21.4 | `harness-1.21.4` | 21 |
| 1.21.5 | `harness-1.21.5` | 21 |
| 1.21.6, 1.21.7, 1.21.8 | `harness-1.21.8` | 21 |
| 1.21.9, 1.21.10 | `harness-1.21.10` | 21 |
| 1.21.11 | `harness-1.21.11` | 21 |
| 26.1.1, 26.1.2 | `harness-26.1` | 25 |
| 26.2 | `harness-26.2` | 25 |
| 26.3 | `harness` | 25 |

## Maven configuration

The Maven plugin (`de.chaoscaot.assayer:assayer-maven-plugin`, Maven 3.9+ on Java 17+, in Assayer
releases newer than 0.1.0) writes the same config from its `config` goal, which runs in
`process-test-classes`. It doesn't add dependencies, so the
pom declares the harness artifact and paper-api of `paperVersion` (see the table above), and Kotlin
for the specs. Maven doesn't align JUnit versions the way Gradle does: a pom that also has JUnit
Jupiter tests imports `org.junit:junit-bom` in `<dependencyManagement>`, or Jupiter gets the
harness's older `junit-platform-engine`. `acceptEula` accepts the Minecraft EULA on the user's
behalf; ask the user before adding it. [`examples/maven`](https://github.com/Chaoscaot/Assayer/tree/main/examples/maven)
is a working pom.

```xml
<plugin>
    <groupId>de.chaoscaot.assayer</groupId>
    <artifactId>assayer-maven-plugin</artifactId>
    <version><!-- the latest release --></version>
    <executions><execution><goals><goal>config</goal></goals></execution></executions>
    <configuration>
        <acceptEula>true</acceptEula>
        <paperVersion>26.3</paperVersion>               <!-- like Gradle's; the harness and paper-api dependencies must match -->
        <paperBuild>273</paperBuild>
        <!-- <pluginJar>${project.build.directory}/my-plugin-shaded.jar</pluginJar>  default: a jar of target/classes; a shaded jar needs the Failsafe setup below -->
        <extraPlugins><extraPlugin>libs/LuckPerms.jar</extraPlugin></extraPlugins>
        <serverProperties><difficulty>hard</difficulty></serverProperties>
        <serverFiles><serverFile>src/shared-server</serverFile><serverFile>src/test/server</serverFile></serverFiles>
        <worldTemplate>src/test/world</worldTemplate>
        <worldName>world</worldName>
        <serverArgs><serverArg>--max-players=150</serverArg></serverArgs>
        <jvmArgs><jvmArg>-Xmx3G</jvmArg></jvmArgs>
        <java>/usr/lib/jvm/java-25/bin/java</java>   <!-- default: a JDK toolchain of the version's Java, else the build's selected toolchain, else Maven's Java -->
        <startupTimeoutSeconds>300</startupTimeoutSeconds>
        <shutdownTimeoutSeconds>60</shutdownTimeoutSeconds>
        <freshWorld>true</freshWorld>
        <showServerOutput>false</showServerOutput>   <!-- log is always in target/assayer/server*/logs -->
        <parallelServers>1</parallelServers>
        <fastForwardTicks>false</fastForwardTicks>
        <providedByPlugin><file>libs/kotlin-stdlib.jar</file></providedByPlugin>
    </configuration>
</plugin>
```

`paperVersion`, `paperBuild`, `acceptEula`, `pluginJar`, `worldTemplate`, `java`, `freshWorld` and
`showServerOutput` can also come from the command line when the pom doesn't set them, e.g.
`-Dassayer.showServerOutput=true`. The goal does nothing in a `pom`-packaging module or a module
without compiled test classes, and with `-Dmaven.test.skip`. It still runs with `-DskipTests`, which a
pom can override for Failsafe.

- The server gets test classes, resources and `test`-scope libraries. Libraries of any other
  scope come from the plugin jar, the server (`provided`, paper-api and its dependencies) or the
  plugin's `plugin.yml` `libraries:`, so they stay out.
- `package` runs after `test`, so by default the goal packs `target/classes` into
  `target/assayer/<finalName>.jar` and installs that. A plugin that needs its libraries shaded in
  sets `pluginJar` to the shaded jar, binds the execution to `<phase>pre-integration-test</phase>`
  and runs the specs with Failsafe (`mvn verify`), with the `*Spec` include on Failsafe instead.
- The goal adds `-Dassayer.config=<path>` to the `argLine` property, which Surefire passes to the
  test JVM. A pom that sets Surefire's `<argLine>` itself must include `@{argLine}` in it.
  `-DargLine=...` on the command line replaces it, and `forkCount=0` ignores it; there, set
  `<systemPropertyVariables><assayer.config>${project.build.directory}/assayer/config.properties</assayer.config></systemPropertyVariables>`
  in Surefire's configuration instead.
- Surefire runs only classes named `Test*`, `*Test`, `*Tests` and `*TestCase` by default. Setting
  `<includes>` replaces those, so list them next to `<include>**/*Spec.java</include>` as
  `examples/maven` does. Surefire's report names spec tests by their class only (`MySpec.null`): read which
  test failed from the failure message and the spec's line in the stack trace.

## Older Paper versions

What differs on older versions:

- **Worlds.** A world folder only loads on the version that saved it or a newer one, and 26.1
  changed the layout (see [The main world](#the-main-world)). Keep one `worldTemplate` per layout,
  saved by the oldest version you test: Assayer's demo plugin keeps `src/test/world` saved by 26.1.1
  and `src/test/world-1.21` saved by 1.21. Paper 1.21.x keeps a template's own difficulty instead of the one
  in `server.properties`. After a switch to an older `paperVersion`, the server directory starts
  over, since configs written by a newer Paper don't load.
- **Connection.** Before 26.3, fake players connect over loopback TCP to the `server-ip`
  (127.0.0.1 unless `serverProperties` changes it) instead of an in-memory channel, because
  Paper's pre-login code needs a socket address.
- **Joining.** Before 1.21.4 the client sends no "world loaded" packet, so `player()` returns once
  the server has ticked the new player, after every `PlayerJoinEvent` listener ran.
- **Entities.** Up to 1.21.11, `interact(entity)` sends an "interact at" and then an "interact"
  packet, as a vanilla client does, so both `PlayerInteractAtEntityEvent` and
  `PlayerInteractEntityEvent` fire. Armor stands use up the first one, so only
  `PlayerInteractAtEntityEvent` fires for them, unless the stand is a marker, the player holds a
  name tag or is in spectator mode. From 26.1 on the client sends one packet and Paper fires both, for armor stands too.
- **Console.** Before 26.3 vanilla command feedback has no `System chat:` prefix in the log, so
  `console(...)` collects every line `MinecraftServer`'s logger prints during the command.
- **Raw packets.** `packets<T>()` and `receivePacket` use the server's own packet classes, which
  change between versions.

## Server files

Everything in `serverFiles` (default `src/test/server`) is copied into the server directory before
each run, over the harness defaults, in the layout the server uses (`server.properties`,
`bukkit.yml`, `spigot.yml`, `config/paper-global.yml`, `plugins/YourPlugin/config.yml`). A
`server.properties` is merged into the generated one, and `serverProperties` win over it; a
`bukkit.yml` replaces the harness's one. A file
deleted from `src/test/server` is deleted from the server on the next run.

The file cannot change `online-mode`, `enforce-secure-profile`, `white-list` or
`enforce-whitelist` (fake players need them off), `server-ip` or `server-port` (the server runs on
a free local port), or `level-name` (from `worldName`). If `serverProperties` moves `server-ip`,
keep `connection-throttle: -1` in `bukkit.yml`. `eula.txt` is ignored; use `acceptEula`. Plugin jars
don't belong here; add them with `extraPlugins`. Keep BungeeCord (`spigot.yml`) and Velocity
forwarding (`paper-global.yml`) off in copied configs.

`serverArgs` that would change what the harness manages are rejected: the world and plugin
directories (`--world-container`, `--level-name`, `--plugins`), the config files (`--config`,
`--bukkit-settings`, `--spigot-settings`, `--paper-dir`), `--online-mode`, `--port` and `--host`.

## The main world

`worldTemplate` (default `src/test/world`, if it exists) is a world folder copied as the main world
before each run; with `freshWorld = false` only when the world does not exist yet. Since Minecraft
26.1, `world.worldFolder` is `<world>/dimensions/minecraft/overworld`, so plugin data the plugin
reads from the world folder belongs there. To make a template, let a test server write the world
and copy `<worldName>` out of a `build/assayer/server*` directory, without `players/` and
`session.lock`. Going by Paper 26.3's migration code (not tested with a real older world), Paper
migrates a pre-26.1 world (`region/` next to `level.dat`) each time it is copied in; it moves
Minecraft's own files and leaves everything else in the world root, where `world.worldFolder` no
longer points.

## Parallel servers and startup cache

By default one server runs every spec in discovery order. With `parallelServers` above 1, up to
that many servers (no more than there are specs) take specs from a shared queue, slowest first by
the previous run's timings (`build/assayer/spec-durations.properties`). Each server is its own JVM
with `jvmArgs`, so plan memory for all of them. Fixed ports (RCON, Query, plugin web servers,
Votifier) collide: leave them off, give plugins port 0 where they accept it, or run those tests on
one server. External services such as a database are shared. Gradle's `maxParallelForks` works too:
`parallelServers` applies per test JVM, so two forks with `parallelServers = 3` can start up to six servers.

Each server locks the first free directory of `build/assayer/server`, `server-2`, ...
(`server.lock` and so on), so other forks and concurrent test runs take the next one. A server whose
test JVM is killed stops itself, and its directory stays taken until it has. Plugin data,
`ops.json` and, with `freshWorld = false`, the world carry over per directory. On a file system
without file locks (some network mounts), only the servers of one test JVM are kept apart, so run
one test JVM at a time. Don't run `clean` while another
test run is going.

The servers start Paper's jars directly instead of through Paperclip (and fall back to Paperclip
when extracting them fails), so Paper runs on the system class loader, not Paperclip's, and the
JVM can map a class data sharing archive of the classes Paper loads. The first local run records
it when the first
server of each test JVM stops (about 15 seconds, once per JDK, Paper build and `jvmArgs`). Archives
live in `~/.gradle/caches/assayer/bundler/<version>/cds`; the newest three are kept. A class data
sharing flag in `jvmArgs`, such as `-Xshare:off`, turns this off. CI runs (`CI` is set) and runs
with a Java agent or debugger use an existing archive but never record one. Delete the `cds` directory to record again.

## Fast-forwarding ticks

With `fastForwardTicks = true`, ticks run back to back, up to 1000 a second, while a test waits in
`awaitTicks`, `nextTick`, `awaitCondition` or `eventually`. The tick rate stays 20 and players get
no tick-rate packet, but `Bukkit.getTPS()` reads higher. Tick-based code (scheduled tasks, growth)
sees the same ticks as before, in less wall-clock time. Joining, teleport confirmation and
`measureTicks` run at normal speed. What runs on the clock doesn't speed up, so leave the option
off for tests that measure real time against ticks:

- Async work gets far less time per tick; wait for it with `eventually` or `awaitCondition`, not a
  fixed `awaitTicks(n)`.
- Code that compares ticks with `System.currentTimeMillis()` sees a tick take about 1 ms.
- A failing `eventually` or `awaitCondition` runs up to 1000 ticks a second until its timeout, so
  time of day, weather and growth move on further before the next test.

## Other test runners

Specs need the config the Gradle plugin writes to `build/assayer/config.properties` (the Maven
plugin: `target/assayer/config.properties`, see [Maven configuration](#maven-configuration)).
IntelliJ's own runner works after `./gradlew assayerConfig`: the engine
finds the file above the spec classes, within their Gradle project (above the working directory
when IntelliJ puts the classes in the build's `out/`), or reads `-Dassayer.config=<path>`. The
server runs the plugin jar and test classes of that Gradle run, so add `assayerConfig` to the run
configuration's "Before launch" list. In a Maven project, run `mvn process-test-classes` instead and
pass `-Dassayer.config=target/assayer/config.properties`. A config older than a spec class gets a warning, and tests
the server's copy of the spec lacks are skipped.
