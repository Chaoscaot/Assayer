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
spec's `beforeAll`/`afterAll` run again on each server, and values in the spec body don't carry over.

## TestContext (receiver of every test and hook)

| Member | Purpose |
|--------|---------|
| `server`, `world`, `harness` | Bukkit server, main overworld, the harness's own plugin (owner for tasks and listeners) |
| `origin` | loaded ground location, unique per test |
| `testPath` | display path, e.g. `ShopSpec > /shop > opens` |
| `plugin<T>()`, `plugin("Name")` | live plugin instance |
| `restart(plugin)` | always fails (Paper closes a disabled plugin's class loader); use `restartServer()` in the spec |
| `player(name) { ... }` | join a fake client, wait until loaded, fail if denied |
| `join(name) { ... }` | returns `JoinResult.Joined(player)` or `JoinResult.Denied(reason)` |
| `players` | players this test created that are still online |
| `awaitTicks(n)`, `nextTick()` | suspend while the server ticks (back to back with `fastForwardTicks`) |
| `awaitCondition(timeout = 5.seconds, message) { bool }` | poll once per tick |
| `eventually(timeout = 5.seconds) { assertions }` | retry every tick until no `AssertionError`/`IllegalStateException` |
| `async { }` | run blocking work off the main thread, resume on it |
| `console("cmd")` | run as the real console sender (`server.consoleSender`); `CommandResult(success, messages)` holds what the console printed during the call, as plain text; `.output` joins it |
| `callEvent(event)` | fire through the plugin manager, returns the event |
| `listen<E>(priority) { e -> }` | temporary listener |
| `recordEvents<E>(priority, filter)` | `EventRecorder<E>` until the test ends |
| `expectEvent<E>(timeout, filter) { action }` | run action, return first matching event or fail |
| `awaitEvent<E>(timeout, filter)` | wait for the next matching event |
| `expectNoEvent<E>(settle = 1, filter) { action }` | fail if a matching event fires during action plus `settle` ticks |
| `blockAt(x, y, z)` | block lookup in `world` |
| `setBlock(location, material)` | set block, restored after the test |
| `spawn<T>(location = origin) { configure }` | spawn entity, removed after the test |
| `benchmark(name, iterations = 1000, warmup = 100) { }` | `BenchmarkResult(mean, median, p95, max)` |
| `measureTicks(ticks = 100) { during }` | `TickStats(meanMspt, maxMspt, ticks)` |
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
| `isTestPlayer` | true for harness clients |

`Click` values: `LEFT`, `RIGHT`, `SHIFT_LEFT`, `SHIFT_RIGHT`, `MIDDLE`, `DROP`, `CONTROL_DROP`,
`DOUBLE_CLICK`, `SWAP_OFFHAND`.

## What the client received (suspending)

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
| `clientScoreboard()` | `ClientScoreboard`: `objectives` (with `scores`), `displaySlots`, `teams`, `sidebar`, `objectiveIn(slot)`, `teamOf(entry)` |
| `tabListHeader()`, `tabListFooter()` | tab list texts shown now (empty if none sent) |
| `packets<T>()` | raw clientbound packets of type `T` (needs server internals, not on the test classpath by default) |
| `receivedPackets()` | all clientbound packets (needs server internals, not on the test classpath by default) |
| `clearReceived()` | forget the history so far; `bossBars()`, `sidebar()`, `clientScoreboard()` and the tab list keep what the client shows |
| `syncClient()` | wait until every packet sent so far arrived; usually returns within the tick, so use `eventually`/`nextTick` for scheduled work |
| `kickReason` | disconnect-screen reason or null (not suspending) |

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
    paperBuild = 232                          // default: the tested build of paperVersion
    pluginJar = tasks.named<Jar>("myJar").flatMap { it.archiveFile }   // default: jar, or shadowJar if `com.gradleup.shadow` is applied
    extraPlugins.from(file("libs/LuckPerms.jar"))   // for another project's plugin: dependencies { assayerPlugin(project(":shared")) }
    serverProperties.put("difficulty", "hard")  // wins over src/test/server/server.properties
    serverFiles.from(file("src/shared-server")) // default: src/test/server; copied into the server dir, later ones win
    worldTemplate = file("src/test/world")    // default if it exists: world folder copied as the main world
    worldName = "world"                       // main world's name (level-name), Bukkit.getWorlds()[0].name
    serverArgs = listOf("--max-players=150")  // Paper arguments; ones that move worlds, plugins or configs are rejected
    jvmArgs = listOf("-Xmx3G")                // default -Xms1G -Xmx2G
    startupTimeoutSeconds = 300L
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
26.1 on.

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
