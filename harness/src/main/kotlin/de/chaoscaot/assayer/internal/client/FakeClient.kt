package de.chaoscaot.assayer.internal.client

import io.papermc.paper.adventure.PaperAdventure
import net.minecraft.network.Connection
import net.minecraft.network.DisconnectionDetails
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener
import net.minecraft.network.protocol.configuration.ClientboundCodeOfConductPacket
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks
import net.minecraft.network.protocol.configuration.ConfigurationProtocols
import net.minecraft.network.protocol.configuration.ServerboundAcceptCodeOfConductPacket
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundResetScorePacket
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.network.protocol.game.ClientboundSetScorePacket
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket
import net.minecraft.network.protocol.game.ClientboundTabListPacket
import net.minecraft.network.protocol.game.GameProtocols
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket
import net.minecraft.network.protocol.login.ClientLoginPacketListener
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket
import net.minecraft.network.protocol.login.ServerboundHelloPacket
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ClientInformation
import net.minecraft.world.entity.player.ChatVisiblity
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.server.level.ParticleStatus
import net.kyori.adventure.text.Component
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * A headless Minecraft client connected through an in-memory Netty channel.
 *
 * It runs the real login, configuration and play protocol, so the server treats it like any
 * other player: pre-login and login events fire, player data loads, packets get sent. Clientbound
 * packets are recorded for assertions, and the client answers the packets a vanilla client must
 * answer (keep-alive, ping, teleport confirmation, chunk batches, known packs, code of conduct).
 */
internal class FakeClient(val name: String, private val information: ClientInformation) {
    val received = CopyOnWriteArrayList<Packet<*>>()

    /**
     * Packets that change what the client shows (boss bars, scoreboard, tab list), since the last
     * configuration phase. Unlike [received], `clearReceived()` keeps them, so the client-state
     * accessors can replay them.
     */
    val shownState = CopyOnWriteArrayList<Packet<*>>()
    val joined = CompletableFuture<Unit>()

    @Volatile var disconnectReason: Component? = null
        private set

    lateinit var connection: Connection
        private set

    private val pendingSyncs = ConcurrentHashMap<Int, CompletableFuture<Unit>>()
    private val loadedSent = AtomicBoolean()

    val isConnected: Boolean get() = this::connection.isInitialized && connection.isConnected

    fun connect(serverAddress: SocketAddress) {
        connection = Connection.connectToLocalServer(serverAddress)
        patchServerSideAddress()
        connection.initiateServerboundPlayConnection("127.0.0.1", 25565, proxy<ClientLoginPacketListener>(::onLogin))
        connection.send(ServerboundHelloPacket(name, offlineUuid(name)))
    }

    fun disconnect() {
        if (isConnected) connection.disconnect(net.minecraft.network.chat.Component.literal("Disconnected by test"))
    }

    /**
     * Suspends until every packet the server sent before this call has reached this client.
     * The server sends a ping with a unique id over the same ordered connection; once the client
     * sees it, everything sent earlier has been recorded. The flushed ping usually arrives within
     * microseconds, so the main thread waits up to [QUICK_SYNC_MILLIS] for it instead of resuming
     * a tick later. It must not wait longer: Paper queues packets behind ones that are not ready yet
     * (chunks waiting for light) and only drains that queue while the server ticks, so then this
     * suspends while the server keeps ticking. So it does not wait for a tick; scheduled work
     * needs `eventually` or `nextTick`.
     */
    suspend fun sync(server: MinecraftServer) {
        if (!isConnected) return
        val player = server.playerList.getPlayerByName(name) ?: return
        val id = SYNC_IDS.decrementAndGet()
        val future = CompletableFuture<Unit>()
        pendingSyncs[id] = future
        try {
            // Flushed, so the ping and everything before it leave now instead of at the end of the tick.
            player.connection.connection.send(ClientboundPingPacket(id), null, true)
            try {
                future.get(QUICK_SYNC_MILLIS, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
            }
            withTimeoutOrNull(10.seconds) { future.await() }
                ?: throw IllegalStateException("Client $name did not receive packets within 10s")
        } finally {
            pendingSyncs.remove(id)
        }
    }

    // ---- protocol handling (runs on the Netty event loop) ----

    private fun onLogin(packet: Any) {
        when (packet) {
            is ClientboundLoginFinishedPacket -> {
                connection.setupInboundProtocol(ConfigurationProtocols.CLIENTBOUND, proxy<ClientConfigurationPacketListener>(::onConfiguration))
                connection.send(ServerboundLoginAcknowledgedPacket.INSTANCE)
                connection.setupOutboundProtocol(ConfigurationProtocols.SERVERBOUND)
                connection.send(ServerboundClientInformationPacket(information))
            }
            is ClientboundLoginDisconnectPacket -> onDisconnected(PaperAdventure.asAdventure(packet.reason()))
        }
    }

    private fun onConfiguration(packet: Any) {
        if (handleCommon(packet)) return
        when (packet) {
            is ClientboundSelectKnownPacks -> connection.send(ServerboundSelectKnownPacks(packet.knownPacks()))
            is ClientboundCodeOfConductPacket -> connection.send(ServerboundAcceptCodeOfConductPacket.INSTANCE)
            is ClientboundFinishConfigurationPacket -> {
                val registries = MinecraftServer.getServer().registryAccess()
                connection.setupInboundProtocol(
                    GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)),
                    proxy<ClientGamePacketListener>(::onGame),
                )
                connection.send(ServerboundFinishConfigurationPacket.INSTANCE)
                connection.setupOutboundProtocol(
                    GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries), GameContext),
                )
            }
        }
    }

    private fun onGame(packet: Any) {
        if (packet is ClientboundBundlePacket) {
            packet.subPackets().forEach { onGame(it) }
            return
        }
        if (packet is Packet<*>) {
            received += packet
            if (STATE_PACKETS.any { it.isInstance(packet) }) shownState += packet
        }
        if (handleCommon(packet)) return
        when (packet) {
            is ClientboundPlayerPositionPacket -> {
                val pos = packet.change().position()
                connection.send(ServerboundAcceptTeleportationPacket(packet.id(), pos.x, pos.y, pos.z, packet.change().yRot(), packet.change().xRot()))
                // A vanilla client reports "world loaded" after the first position; until then the
                // server ignores interactions and keeps the player invulnerable.
                if (loadedSent.compareAndSet(false, true)) connection.send(ServerboundPlayerLoadedPacket())
            }
            is ClientboundChunkBatchFinishedPacket -> connection.send(ServerboundChunkBatchReceivedPacket(64f))
            is ClientboundStartConfigurationPacket -> {
                loadedSent.set(false)
                // Like a vanilla client, which drops its HUD and scoreboard on reconfiguration.
                shownState.clear()
                connection.setupInboundProtocol(ConfigurationProtocols.CLIENTBOUND, proxy<ClientConfigurationPacketListener>(::onConfiguration))
                connection.send(ServerboundConfigurationAcknowledgedPacket.INSTANCE)
                connection.setupOutboundProtocol(ConfigurationProtocols.SERVERBOUND)
            }
        }
    }

    /** Packets shared by configuration and play. Returns true when handled. */
    private fun handleCommon(packet: Any): Boolean {
        when (packet) {
            is ClientboundKeepAlivePacket -> connection.send(ServerboundKeepAlivePacket(packet.id))
            is ClientboundPingPacket -> {
                val sync = pendingSyncs[packet.id]
                if (sync != null) sync.complete(Unit) else connection.send(ServerboundPongPacket(packet.id))
            }
            is ClientboundDisconnectPacket -> onDisconnected(PaperAdventure.asAdventure(packet.reason()))
            else -> return false
        }
        return true
    }

    private fun onDisconnected(reason: Component) {
        disconnectReason = reason
        joined.completeExceptionally(KickedException(name, reason))
        pendingSyncs.values.forEach { it.complete(Unit) }
    }

    /**
     * The server stores the connection's remote address and casts it to InetSocketAddress during
     * login (pre-login events carry an InetAddress). In-memory channels have a LocalAddress, so we
     * replace it with a loopback address before the handshake is sent.
     */
    private fun patchServerSideAddress() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        // Connection.channel is assigned in channelActive on the event loop, possibly after connect returned.
        while (connection.channel == null && System.nanoTime() < deadline) Thread.onSpinWait()
        val clientAddress = connection.channel.localAddress()
        val connections = MinecraftServer.getServer().connection.connections
        while (System.nanoTime() < deadline) {
            // Match on the address field, not the channel: channelActive sets the channel first and
            // the address right after, and a patch in between would be overwritten.
            val serverSide = synchronized(connections) {
                connections.firstOrNull { it.address == clientAddress }
            }
            if (serverSide != null) {
                serverSide.address = InetSocketAddress("127.0.0.1", 40000 + (clientIds.incrementAndGet() % 20000))
                return
            }
            Thread.onSpinWait()
        }
        throw IllegalStateException("Server did not accept the in-memory connection for $name")
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : Any> proxy(noinline onPacket: (Any) -> Unit): T {
        val handler = InvocationHandler { proxy, method: Method, args: Array<Any?>? ->
            when {
                method.isDefault && method.name != "onPacketError" -> InvocationHandler.invokeDefault(proxy, method, *(args ?: emptyArray()))
                method.name == "isAcceptingMessages" -> connection.isConnected
                method.name == "onDisconnect" -> {
                    val details = args?.get(0) as? DisconnectionDetails
                    if (disconnectReason == null && details != null) onDisconnected(PaperAdventure.asAdventure(details.reason()))
                    null
                }
                method.name == "onPacketError" -> {
                    (args?.get(1) as? Throwable)?.printStackTrace()
                    null
                }
                method.name == "toString" -> "FakeClient[$name]"
                method.name == "hashCode" -> System.identityHashCode(proxy)
                method.name == "equals" -> proxy === args?.get(0)
                args != null && args.size == 1 && args[0] is Packet<*> -> {
                    try {
                        onPacket(args[0]!!)
                    } catch (t: Throwable) {
                        t.printStackTrace()
                    }
                    null
                }
                method.returnType == java.lang.Boolean.TYPE -> false
                else -> null
            }
        }
        return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java), handler) as T
    }

    private object GameContext : GameProtocols.Context {
        override fun hasInfiniteMaterials() = false
        override fun canUseCommandBlocks() = false
    }

    companion object {
        private val SYNC_IDS = AtomicInteger(-1_000_000)
        private const val QUICK_SYNC_MILLIS = 5L
        private val clientIds = AtomicInteger()
        private val STATE_PACKETS = listOf(
            ClientboundBossEventPacket::class.java,
            ClientboundSetObjectivePacket::class.java,
            ClientboundSetDisplayObjectivePacket::class.java,
            ClientboundSetScorePacket::class.java,
            ClientboundResetScorePacket::class.java,
            ClientboundSetPlayerTeamPacket::class.java,
            ClientboundTabListPacket::class.java,
        )

        fun offlineUuid(name: String): UUID = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(Charsets.UTF_8))

        fun information(locale: String, viewDistance: Int = 2): ClientInformation = ClientInformation(
            locale, viewDistance, ChatVisiblity.FULL, true, 0x7F, HumanoidArm.RIGHT, false, true, ParticleStatus.ALL,
        )
    }
}

class KickedException(val playerName: String, val reason: Component) :
    IllegalStateException("$playerName was disconnected: ${net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(reason)}")
