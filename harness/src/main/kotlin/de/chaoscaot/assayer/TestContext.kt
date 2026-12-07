package de.chaoscaot.assayer

import com.destroystokyo.paper.event.server.ServerTickEndEvent
import de.chaoscaot.assayer.internal.client.FakeClient
import de.chaoscaot.assayer.internal.client.KickedException
import de.chaoscaot.assayer.internal.client.RealClientConnection
import de.chaoscaot.assayer.internal.runtime.FastTicks
import de.chaoscaot.assayer.internal.runtime.HarnessRuntime
import de.chaoscaot.assayer.internal.runtime.captureConsole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Receiver of every test body and hook. Runs on the server main thread. Anything created through
 * it (players, entities, listeners, recorders) is cleaned up when the test ends.
 */
@AssayerDsl
class TestContext internal constructor(
    /** Full display path of the running test, e.g. `ShopSpec > /shop > opens the GUI`. */
    val testPath: String,
    internal val runtime: HarnessRuntime,
    private val reporter: (String, String) -> Unit,
    private val testIndex: Int,
) {
    private val cleanups = ArrayDeque<suspend () -> Unit>()
    private val ownPlayers = mutableListOf<Player>()

    val server: Server get() = Bukkit.getServer()

    /** The main overworld. */
    val world: World get() = server.worlds.first()

    /** The harness's own plugin, usable as owner for tasks and listeners registered in tests. */
    val harness: Plugin get() = runtime.plugin

    /** A chunk-loaded spot on the ground, 128 blocks apart for every test, so tests don't collide. */
    val origin: Location by lazy {
        val x = 1024 + testIndex * 128
        val z = 1024
        world.getChunkAt(x shr 4, z shr 4).load(true)
        Location(world, x + 0.5, world.getHighestBlockYAt(x, z) + 1.0, z + 0.5)
    }

    // ---- plugins ----

    /** The loaded plugin instance of type [T], e.g. `plugin<MyPlugin>()`. */
    inline fun <reified T : Plugin> plugin(): T =
        server.pluginManager.plugins.firstNotNullOfOrNull { it as? T }
            ?: fail("Plugin ${T::class.qualifiedName} is not loaded. Loaded: ${server.pluginManager.plugins.map { it.name }}")

    fun plugin(name: String): Plugin = server.pluginManager.getPlugin(name) ?: fail("Plugin '$name' is not loaded")

    /**
     * Always fails: Paper closes a plugin's class loader when it disables it, for `paper-plugin.yml`
     * and `plugin.yml` plugins alike. Neither the plugin nor the tests, which load classes through
     * it, can load another class afterwards, so the plugin can't be enabled again in the same
     * server. Call `restartServer()` between two tests in the spec instead.
     */
    @Deprecated(RESTART_MESSAGE, level = DeprecationLevel.ERROR)
    @Suppress("RedundantSuspendModifier")
    suspend fun restart(plugin: Plugin): Unit = fail("restart(${plugin.name}): $RESTART_MESSAGE")

    // ---- players ----

    /**
     * Connects a fake client and waits until the player has joined. The client goes through the
     * real login pipeline, so join listeners, permissions and player data behave like production.
     */
    suspend fun player(name: String = nextPlayerName(), configure: PlayerOptions.() -> Unit = {}): Player {
        return when (val result = join(name, configure)) {
            is JoinResult.Joined -> result.player
            is JoinResult.Denied -> fail("$name could not join: ${result.reason.plainText()}")
        }
    }

    /**
     * Like [player], but returns a [JoinResult] so tests can assert that a join is denied. Runs at
     * normal tick speed even inside a fast wait: the server times the loading client out in ticks.
     */
    suspend fun join(name: String = nextPlayerName(), configure: PlayerOptions.() -> Unit = {}): JoinResult = FastTicks.normal {
        val options = PlayerOptions().apply(configure)
        if (!options.keepPlayerData) deletePlayerData(FakeClient.offlineUuid(name))
        if (options.realClient) {
            require(options.locale == "en_us") { "Real clients always use en_us; leave locale unset for $name" }
            connectRealClient(name, options)?.let { return it }
        } else {
            val client = FakeClient(name, FakeClient.information(options.locale))
            runtime.connect(client)
            try {
                withTimeout(options.joinTimeout) { client.joined.await() }
            } catch (e: KickedException) {
                return JoinResult.Denied(e.reason)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                runtime.forget(name)
                client.disconnect()
                fail("$name did not join within ${options.joinTimeout}")
            }
        }
        val player = server.getPlayerExact(name) ?: run {
            // Kicked by a join listener: drop the client, so a real one is not kept from the pool.
            // Not healthy: a real client may still be on its way in and would ignore the next join.
            runtime.release(FakeClient.offlineUuid(name), healthy = false)
            fail("$name joined but is not online")
        }
        val client = runtime.clientOf(player)
        ownPlayers += player
        // Wait until the client confirmed its spawn position and reported the world as loaded,
        // like a real client leaving the loading screen; before that interactions are ignored.
        val handle = (player as org.bukkit.craftbukkit.entity.CraftPlayer).handle
        awaitCondition(options.joinTimeout, "$name to finish loading") { de.chaoscaot.assayer.internal.version.ClientLoading.hasLoaded(handle) }
        client.sync(runtime.nms)
        options.gameMode?.let { player.gameMode = it }
        if (options.op) player.isOp = true
        if (options.permissions.isNotEmpty()) {
            val attachment = player.addAttachment(runtime.plugin)
            options.permissions.forEach { attachment.setPermission(it, true) }
        }
        options.location?.let {
            player.teleport(it)
            player.awaitTeleportConfirmed()
        }
        options.configure?.invoke(player)
        return JoinResult.Joined(player)
    }

    /**
     * Starts or reuses a real client and connects it as [name]. Returns null once the player
     * joined, or the reason the server refused it. The client shows a disconnect screen then, so
     * the agent is asked what it shows while the join is pending.
     */
    private suspend fun connectRealClient(name: String, options: PlayerOptions): JoinResult.Denied? {
        runtime.reclaim(FakeClient.offlineUuid(name))
        val process = runtime.realClients.acquire()
        val client = RealClientConnection(name, process)
        var settled = false
        try {
            runtime.expect(client)
            val address = de.chaoscaot.assayer.internal.version.tcpServerAddress(runtime.nms)
            process.call("join", name, address.hostString, address.port.toString())
            val denied = withTimeoutOrNull(options.joinTimeout) {
                while (!client.joined.isDone) {
                    RealClientView.parse(process.call("view")).disconnectReason?.let { return@withTimeoutOrNull JoinResult.Denied(Component.text(it)) }
                    de.chaoscaot.assayer.internal.runtime.awaitTicks(runtime.plugin, 5)
                }
                null
            }
            if (denied != null) {
                runtime.forget(client)
                runtime.realClients.release(client, healthy = true)
                settled = true
                return denied
            }
            if (!client.joined.isDone) fail("$name did not join within ${options.joinTimeout}; the real client's log is ${process.log}")
            settled = true
            return null
        } finally {
            if (!settled) {
                runtime.forget(client)
                runtime.realClients.release(client, healthy = false)
            }
        }
    }

    /** Players created by this test that are still online. */
    val players: List<Player> get() = ownPlayers.filter { it.isOnline }

    // ---- time ----

    /** Suspends while the server runs [ticks] ticks. */
    suspend fun awaitTicks(ticks: Int) = FastTicks.fast { de.chaoscaot.assayer.internal.runtime.awaitTicks(runtime.plugin, ticks.toLong()) }

    suspend fun nextTick() = awaitTicks(1)

    /** Suspends until [condition] is true, checking once per tick. */
    suspend fun awaitCondition(timeout: Duration = 5.seconds, message: String = "condition", condition: () -> Boolean) {
        FastTicks.fast {
            withTimeoutOrNull(timeout) {
                while (!condition()) nextTick()
            }
        } ?: fail("timed out after $timeout waiting for $message")
    }

    /** Retries [block] every tick until it stops throwing, then returns its result. */
    suspend fun <T> eventually(timeout: Duration = 5.seconds, block: suspend () -> T): T = FastTicks.fast {
        val mark = TimeSource.Monotonic.markNow()
        var last: Throwable? = null
        while (mark.elapsedNow() < timeout) {
            try {
                return block()
            } catch (e: AssertionError) {
                last = e
            } catch (e: IllegalStateException) {
                last = e
            }
            nextTick()
        }
        throw HarnessAssertionError("eventually: still failing after $timeout: ${last?.message}").apply { initCause(last) }
    }

    /** Runs [block] off the main thread (for blocking I/O or futures) and resumes on the main thread. */
    suspend fun <T> async(block: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO, block)

    // ---- events ----

    /** Calls [event] through the plugin manager like the server would, and returns it. */
    fun <E : Event> callEvent(event: E): E = event.also { server.pluginManager.callEvent(it) }

    /** Starts recording [E] events for the rest of the test. */
    inline fun <reified E : Event> recordEvents(
        priority: EventPriority = EventPriority.MONITOR,
        noinline filter: (E) -> Boolean = { true },
    ): EventRecorder<E> = recordEvents(E::class.java, priority, filter)

    fun <E : Event> recordEvents(type: Class<E>, priority: EventPriority, filter: (E) -> Boolean): EventRecorder<E> {
        val recorder = EventRecorder(type, runtime.plugin, priority, filter)
        onCleanup { recorder.stop() }
        return recorder
    }

    /** Registers a listener for [E] for the rest of the test, e.g. to cancel events or spy on them. */
    inline fun <reified E : Event> listen(
        priority: EventPriority = EventPriority.NORMAL,
        noinline handler: (E) -> Unit,
    ): Listener = listen(E::class.java, priority, handler)

    fun <E : Event> listen(type: Class<E>, priority: EventPriority, handler: (E) -> Unit): Listener {
        val listener = object : Listener {}
        server.pluginManager.registerEvent(type, listener, priority, { _, e -> if (type.isInstance(e)) handler(type.cast(e)) }, runtime.plugin, false)
        onCleanup { HandlerList.unregisterAll(listener) }
        return listener
    }

    /** Waits for the next [E] matching [filter]. */
    suspend inline fun <reified E : Event> awaitEvent(
        timeout: Duration = 5.seconds,
        noinline filter: (E) -> Boolean = { true },
    ): E = expectEvent(timeout, filter) {}

    /** Runs [action] and returns the first [E] matching [filter] fired during or after it. */
    suspend inline fun <reified E : Event> expectEvent(
        timeout: Duration = 5.seconds,
        noinline filter: (E) -> Boolean = { true },
        noinline action: suspend () -> Unit,
    ): E = expectEvent(E::class.java, timeout, filter, action)

    suspend fun <E : Event> expectEvent(type: Class<E>, timeout: Duration, filter: (E) -> Boolean, action: suspend () -> Unit): E {
        val deferred = CompletableDeferred<E>()
        val listener = object : Listener {}
        server.pluginManager.registerEvent(type, listener, EventPriority.MONITOR, { _, e ->
            if (type.isInstance(e) && filter(type.cast(e))) deferred.complete(type.cast(e))
        }, runtime.plugin, false)
        try {
            action()
            return withTimeoutOrNull(timeout) { deferred.await() }
                ?: fail("expected ${type.simpleName} within $timeout, but it was not fired")
        } finally {
            HandlerList.unregisterAll(listener)
        }
    }

    /** Runs [action] and fails if an [E] matching [filter] fires during it (plus [settle] ticks). */
    suspend inline fun <reified E : Event> expectNoEvent(
        settle: Int = 1,
        noinline filter: (E) -> Boolean = { true },
        noinline action: suspend () -> Unit,
    ) {
        val recorder = recordEvents<E>(filter = filter)
        action()
        if (settle > 0) awaitTicks(settle)
        recorder.stop()
        recorder.shouldNotHaveFired()
    }

    // ---- commands ----

    /**
     * Runs a command as the real console sender (`server.consoleSender`) and captures what the
     * console prints while it runs: messages sent to the console sender and vanilla command
     * feedback, as plain text. Messages sent later, or from another thread, are not captured.
     */
    fun console(command: String): CommandResult {
        val (success, lines) = captureConsole { server.dispatchCommand(server.consoleSender, command.removePrefix("/")) }
        return CommandResult(success, lines.map { Component.text(it) })
    }

    // ---- world ----

    fun blockAt(x: Int, y: Int, z: Int, world: World = this.world): Block = world.getBlockAt(x, y, z)

    /** Sets a block and restores the previous type when the test ends. */
    fun setBlock(location: Location, material: Material): Block {
        val block = location.block
        val previous = block.blockData
        block.type = material
        onCleanup { block.blockData = previous }
        return block
    }

    /** Spawns an entity that is removed when the test ends. */
    inline fun <reified T : Entity> spawn(location: Location = origin, noinline configure: (T) -> Unit = {}): T =
        spawn(T::class.java, location, configure)

    fun <T : Entity> spawn(type: Class<T>, location: Location, configure: (T) -> Unit): T {
        val entity = location.world.spawn(location, type, configure)
        onCleanup { if (entity.isValid) entity.remove() }
        return entity
    }

    // ---- performance ----

    /**
     * Runs [block] [iterations] times on the main thread after [warmup] runs, and reports the
     * timings to the test report. Assert on the result, e.g. `result.p95 shouldBeLessThan 1.milliseconds`.
     */
    fun benchmark(name: String, iterations: Int = 1_000, warmup: Int = 100, block: () -> Unit): BenchmarkResult {
        repeat(warmup) { block() }
        val samples = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            block()
            samples[i] = System.nanoTime() - start
        }
        samples.sort()
        val result = BenchmarkResult(
            name = name,
            iterations = iterations,
            mean = samples.average().nanoseconds,
            median = samples[iterations / 2].nanoseconds,
            p95 = samples[(iterations * 0.95).toInt().coerceAtMost(iterations - 1)].nanoseconds,
            max = samples.last().nanoseconds,
        )
        report("benchmark.$name", result.toString())
        return result
    }

    /** Measures the server's tick durations over the next [ticks] ticks (MSPT). */
    suspend fun measureTicks(ticks: Int = 100, during: suspend () -> Unit = {}): TickStats = FastTicks.normal {
        // At normal speed, so the ticks measured are the ones the server runs in production.
        val durations = mutableListOf<Double>()
        val listener = listen<ServerTickEndEvent>(EventPriority.MONITOR) { durations += it.tickDuration }
        during()
        awaitCondition(timeout = (ticks * 200).milliseconds + 5.seconds, message = "$ticks ticks") { durations.size >= ticks }
        HandlerList.unregisterAll(listener)
        val stats = TickStats(durations.average(), durations.max(), durations.size)
        report("ticks", stats.toString())
        return stats
    }

    // ---- reporting & cleanup ----

    internal var serverErrorsAllowed = false
        private set

    /**
     * By default a test fails if the server logs an uncaught exception while it runs (a listener
     * or task throwing). Call this in tests that provoke such errors on purpose.
     */
    fun allowServerErrors() {
        serverErrorsAllowed = true
    }

    /** Publishes a key/value entry to the JUnit report for this test. */
    fun report(key: String, value: String) = reporter(key, value)

    /** Registers [block] to run when the test ends, in reverse registration order. */
    fun onCleanup(block: suspend () -> Unit) {
        cleanups.addFirst(block)
    }

    internal suspend fun runCleanups(): Throwable? {
        var failure: Throwable? = null
        for (c in cleanups) {
            try {
                c()
            } catch (t: Throwable) {
                if (failure == null) failure = t else failure.addSuppressed(t)
            }
        }
        cleanups.clear()
        disconnectOwnPlayers()
        return failure
    }

    private suspend fun disconnectOwnPlayers() {
        val online = ownPlayers.filter { it.isOnline }
        online.forEach { runtime.clientOf(it).disconnect() }
        withTimeoutOrNull(5.seconds) { while (online.any { it.isOnline }) nextTick() }
        // A real client whose player is still online did not leave; it is stopped, not reused.
        ownPlayers.forEach { runtime.release(it.uniqueId, healthy = !it.isOnline) }
        ownPlayers.clear()
    }

    private fun deletePlayerData(uuid: java.util.UUID) {
        val dir = runtime.nms.playerList.playerIo.playerDir
        java.io.File(dir, "$uuid.dat").delete()
        java.io.File(dir, "$uuid.dat_old").delete()
    }

    private fun nextPlayerName(): String = "Tester${playerCounter.incrementAndGet()}"

    companion object {
        /** Numbers generated player names; carried over a `restartServer()` so names don't repeat. */
        internal val playerCounter = AtomicInteger()
    }
}

class PlayerOptions {
    var op: Boolean = false
    var gameMode: GameMode? = null
    var location: Location? = null
    val permissions: MutableSet<String> = mutableSetOf()
    /** Client locale, visible through `Player.locale()`. */
    var locale: String = "en_us"
    /** By default saved player data is deleted before joining so every test starts fresh. */
    var keepPlayerData: Boolean = false
    var joinTimeout: Duration = 15.seconds
    /**
     * Joins with a real, unmodified Minecraft client instead of the in-process one: a separate
     * client JVM that renders offscreen, decodes every packet and can act through
     * `player.realClient`. Needs the Paper version this Assayer release was built for.
     */
    var realClient: Boolean = false
    internal var configure: ((Player) -> Unit)? = null

    fun permission(vararg nodes: String) { permissions += nodes }

    /** Runs after the player joined and the options above were applied. */
    fun afterJoin(block: (Player) -> Unit) { configure = block }
}

sealed interface JoinResult {
    data class Joined(val player: Player) : JoinResult
    data class Denied(val reason: Component) : JoinResult
}

data class CommandResult(val success: Boolean, val messages: List<Component>) {
    val output: String get() = messages.joinToString("\n") { it.plainText() }
}

data class BenchmarkResult(
    val name: String,
    val iterations: Int,
    val mean: Duration,
    val median: Duration,
    val p95: Duration,
    val max: Duration,
) {
    override fun toString() = "$name: n=$iterations mean=$mean median=$median p95=$p95 max=$max"
}

data class TickStats(val meanMspt: Double, val maxMspt: Double, val ticks: Int) {
    override fun toString() = "ticks=$ticks mean=%.2fms max=%.2fms".format(meanMspt, maxMspt)
}

private const val RESTART_MESSAGE = "Paper closes a plugin's class loader when it disables it, so a plugin can't be " +
    "enabled again in the same server. Call restartServer() between two tests in the spec instead."
