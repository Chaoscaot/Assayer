<img src="assets/icon.svg" width="64" height="64" alt="">

# Assayer

A Gradle plugin, Maven plugin and Kotlin DSL for testing Paper plugins. Tests run inside a real Paper server
that the plugin starts for you, and players are headless clients that log in over the real
network protocol. Results show up in the build and your IDE like any JUnit test.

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
version, and Gradle 9 or Maven 3.9 on Java 17+.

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

Maven projects use `de.chaoscaot.assayer:assayer-maven-plugin` and declare the harness and
paper-api themselves; [`examples/maven/pom.xml`](examples/maven/pom.xml) is a working pom, and
[Maven configuration](skills/assayer/reference.md#maven-configuration) lists the options.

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

Fake players connect through an in-memory Netty channel (loopback TCP before 26.3, see
[older Paper versions](skills/assayer/reference.md#older-paper-versions)). Each one runs handshake, login,
configuration and play like a vanilla client, so `AsyncPlayerPreLoginEvent`, whitelist checks,
player data loading and join listeners all happen for real. The client answers keep-alives,
pings, teleport confirmations, chunk batches, known packs and the code of conduct, and reports
"world loaded" the way a client leaving the loading screen does. Player actions such as
`click()` or `attack()` build the serverbound packet a real client would send and hand it to the
server's packet handler, so the call returns after the server has processed it.

## Documentation

[`skills/assayer/SKILL.md`](skills/assayer/SKILL.md) walks through setup, writing specs, running
them and reading failures. [`skills/assayer/reference.md`](skills/assayer/reference.md) lists the
whole DSL (test context, player actions, what the client received, assertions), every
`assayer {}` option, the supported Paper versions and how they differ, server files, the main
world, parallel servers, fast-forwarded ticks and other test runners.
[`examples/demo-plugin`](examples/demo-plugin/src/test/kotlin/de/chaoscaot/demo) has a working
example of each kind of test: plain JUnit, in-server unit, integration (commands, including
`plugin.yml` and CommandMap ones, events, config), end-to-end with fake players, lifecycle and
performance.

## Repository layout

| Path | Contents |
|------|----------|
| `harness/` | DSL, assertions, JUnit engine, in-server runner, fake client; published as `harness` for the newest Paper version |
| `harness/src/versions/` | the code that differs between Minecraft versions, one directory per version range |
| `client-agent/` | the agent a real client runs (`player { realClient = true }`), compiled against the vanilla client of the newest Paper version and embedded in `harness` |
| `harness/lines/` | the harness for each older group of Paper versions, published as `harness-<group>` from the same sources |
| `gradle-plugin/` | `de.chaoscaot.assayer` Gradle plugin |
| `maven-plugin/` | `assayer-maven-plugin`, which writes the same config from Maven |
| `plugin-common/` | code both build plugins compile in: Paper download, supported versions, `plugin.yml` reading, the config file |
| `build-logic/` | the supported Paper versions (`PaperTarget.kt`), and patching the Paper server jar (from Mojang's jar plus Paper's bsdiff patch) so the harness compiles against server internals |
| `examples/demo-plugin/` | a Kotlin Paper plugin with 84 tests of every kind; `-PpaperVersion=<version>` runs them on another Paper version, `-PserverOutput=true` shows the server console |
| `examples/monorepo/` | a plugin and the shared library plugin it depends on, plus a `plugin.yml` plugin with `libraries:` that stays on JUnit 5, built in one Gradle build |
| `examples/maven/` | a Java plugin with `libraries:` and Kotlin specs, built with Maven |

Build with `./gradlew build`; run the demo suite with `cd examples/demo-plugin && ./gradlew test`
and the multi-project example with `cd examples/monorepo && ./gradlew test`. The Maven example
uses this checkout from Maven's local repository: `./gradlew publishToMavenLocal`, then
`cd examples/maven && ./mvnw test`.

## Releasing

Publishing a GitHub release tagged `v<x.y.z>` runs [`release.yml`](.github/workflows/release.yml),
which publishes version `x.y.z` to Maven Central and the Gradle Plugin Portal. Bump the
`-SNAPSHOT` version in `gradle.properties` and `assayer.version` in `examples/maven/pom.xml`
afterwards. If one target fails, run the workflow by
hand with the tag and only that target.

The workflow needs these repository secrets: `MAVEN_CENTRAL_USERNAME` and
`MAVEN_CENTRAL_PASSWORD` (a Central Portal user token), `SIGNING_KEY` (an ASCII-armored GPG
secret key), `SIGNING_KEY_PASSWORD`, and `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET` from the
Gradle Plugin Portal.

## License

[GPL-3.0-only](LICENSE)
