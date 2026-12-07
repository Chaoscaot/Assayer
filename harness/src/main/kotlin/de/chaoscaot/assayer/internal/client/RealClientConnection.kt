package de.chaoscaot.assayer.internal.client

import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.papermc.paper.adventure.PaperAdventure
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import net.kyori.adventure.text.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import de.chaoscaot.assayer.internal.version.ActionMarkers
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/**
 * The server's side of a player whose client is a real one ([ClientProcess]).
 *
 * The packets the real client decodes are not visible here, so the received-packet accessors read
 * what the server sends it, recorded by a handler in the player's Netty pipeline from the join
 * event on. The same handler takes the pongs that answer the harness's pings: the real client
 * answers a ping only after it handled every packet before it, and the agent sends one right after
 * each action it performs.
 */
internal class RealClientConnection(override val name: String, val process: ClientProcess) : HarnessClient {
    override val received = CopyOnWriteArrayList<Packet<*>>()
    override val shownState = CopyOnWriteArrayList<Packet<*>>()
    override val joined = CompletableFuture<Unit>()

    @Volatile override var disconnectReason: Component? = null
        private set

    @Volatile private var player: ServerPlayer? = null
    @Volatile private var closed = false

    /** Set once [process] went back to the pool; it may already drive another player. */
    @Volatile var released = false

    /** Fails once the client no longer belongs to this join, e.g. after a rejoin under the same name. */
    fun checkCurrent() = check(!released) { "$name's real client was handed back after its test or a rejoin; use the current Player" }

    /** Whether this connection belongs to [player], and not to an earlier or later join under the name. */
    fun belongsTo(player: ServerPlayer) = this.player === player

    /** Pings sent by [sync], answered once the client handled everything before them. */
    private val syncs = ConcurrentHashMap<Int, CompletableFuture<Unit>>()

    /** Markers the agent sends after an action, until the server received them. */
    private val markers = ConcurrentHashMap<Int, CompletableFuture<Unit>>()

    /** Starts recording; called on the main thread from the join event, before join listeners send anything. */
    fun attach(player: ServerPlayer) {
        this.player = player
        player.connection.connection.channel.pipeline().addBefore("packet_handler", "assayer_real_client", Recorder())
    }

    override suspend fun sync(server: MinecraftServer) {
        val player = player ?: return
        if (closed || !player.connection.connection.isConnected) return
        val id = IDS.decrementAndGet()
        val future = CompletableFuture<Unit>()
        syncs[id] = future
        try {
            player.connection.connection.send(ClientboundPingPacket(id), null, true)
            if (closed) return
            withTimeoutOrNull(10.seconds) { future.await() } ?: throw IllegalStateException("Real client $name did not answer within 10s")
        } finally {
            syncs.remove(id)
        }
    }

    /**
     * Runs a client action through the agent and suspends until the server has handled it. It
     * first syncs, so the client acts on everything the server sent so far (a container opened
     * just before). The agent's marker pong follows the action's packet; see [ActionMarkers].
     */
    suspend fun act(verb: String, vararg args: String) {
        checkCurrent()
        sync(MinecraftServer.getServer())
        val id = IDS.decrementAndGet()
        val future = CompletableFuture<Unit>()
        markers[id] = future
        try {
            // After registering, so a disconnect from now on fails the future (see onClosed).
            check(!closed) { "$name is disconnected; its real client can't $verb" }
            process.call(verb, *args, id.toString())
            withTimeoutOrNull(10.seconds) { future.await() }
                ?: throw IllegalStateException("The server did not receive $verb from real client $name within 10s")
        } finally {
            markers.remove(id)
        }
    }

    override fun disconnect() {
        // The agent handles requests in order, so a later join waits until this one has left.
        process.callAsync("leave")
    }

    /**
     * The connection closed: nothing pending will be answered any more. A marker the server
     * received still completes once the action was handled; one it never got means the action may
     * not have reached it either.
     */
    private fun onClosed() {
        closed = true
        syncs.values.forEach { it.complete(Unit) }
        markers.values.forEach { it.completeExceptionally(IllegalStateException("$name was disconnected before the server received the action")) }
    }

    private inner class Recorder : ChannelDuplexHandler() {
        override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
            if (msg is Packet<*>) record(msg)
            super.write(ctx, msg, promise)
        }

        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            if (msg is ServerboundPongPacket) {
                syncs[msg.id]?.let {
                    it.complete(Unit)
                    return
                }
                markers.remove(msg.id)?.let {
                    ActionMarkers.afterHandled(MinecraftServer.getServer(), msg) { it.complete(Unit) }
                    return
                }
            }
            super.channelRead(ctx, msg)
        }

        override fun channelInactive(ctx: ChannelHandlerContext) {
            onClosed()
            super.channelInactive(ctx)
        }

        private fun record(packet: Packet<*>) {
            when (packet) {
                is ClientboundBundlePacket -> {
                    packet.subPackets().forEach(::record)
                    return
                }
                is ClientboundPingPacket -> if (syncs.containsKey(packet.id)) return
                is ClientboundDisconnectPacket -> {
                    disconnectReason = PaperAdventure.asAdventure(packet.reason())
                    onClosed()
                }
                // Like a vanilla client, which drops its HUD and scoreboard on reconfiguration.
                is ClientboundStartConfigurationPacket -> shownState.clear()
            }
            received += packet
            if (FakeClient.STATE_PACKETS.any { it.isInstance(packet) }) shownState += packet
        }
    }

    private companion object {
        /** Pings and markers the harness sends; vanilla servers use small positive ids. */
        val IDS = AtomicInteger(-2_000_000)
    }
}
