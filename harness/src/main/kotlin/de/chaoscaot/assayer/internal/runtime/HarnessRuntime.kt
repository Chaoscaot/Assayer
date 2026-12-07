package de.chaoscaot.assayer.internal.runtime

import de.chaoscaot.assayer.internal.client.FakeClient
import de.chaoscaot.assayer.internal.client.HarnessClient
import de.chaoscaot.assayer.internal.client.RealClientConnection
import de.chaoscaot.assayer.internal.client.RealClients
import de.chaoscaot.assayer.internal.version.Transport
import kotlinx.coroutines.CoroutineDispatcher
import net.minecraft.server.MinecraftServer
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Server-side state shared by the runner, test contexts and player extensions. */
internal class HarnessRuntime(val plugin: JavaPlugin) : Listener {
    val dispatcher: CoroutineDispatcher = MainThreadDispatcher(plugin)
    val nms: MinecraftServer get() = MinecraftServer.getServer()

    private val clientAddress: SocketAddress by lazy { Transport.serverAddress(nms) }
    private val pendingByName = ConcurrentHashMap<String, HarnessClient>()
    private val clients = ConcurrentHashMap<UUID, HarnessClient>()

    /** Real client processes, started when a test first asks for one. */
    val realClients = RealClients(java.io.File(Bukkit.getWorldContainer(), "real-clients"))

    init {
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun clientOf(player: Player): HarnessClient = clients[player.uniqueId]
        ?: error("${player.name} is not a harness player; only players created with player()/join() can be driven")

    fun isFake(player: Player) = clients.containsKey(player.uniqueId)

    fun connect(client: FakeClient) {
        pendingByName[client.name.lowercase()] = client
        client.connect(clientAddress)
    }

    /** Expects [client], a real client about to connect, to join as its name. */
    fun expect(client: RealClientConnection) {
        pendingByName[client.name.lowercase()] = client
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoin(event: PlayerJoinEvent) {
        val client = pendingByName.remove(event.player.name.lowercase()) ?: return
        if (client is RealClientConnection) client.attach((event.player as org.bukkit.craftbukkit.entity.CraftPlayer).handle)
        val replaced = clients.put(event.player.uniqueId, client)
        // A rejoin under the same name: the earlier connection's player has left.
        if (replaced is RealClientConnection && replaced !== client) realClients.release(replaced, healthy = true)
        client.joined.complete(Unit)
    }

    /**
     * Drops a client once its test ended. Kept until then so e.g. a kick reason stays readable.
     * A real client goes back to the pool for the next test.
     */
    fun release(uuid: UUID, healthy: Boolean = true) {
        val client = clients.remove(uuid)
        if (client is RealClientConnection) realClients.release(client, healthy)
    }

    /**
     * Frees the real client of a player who left and now rejoins under the same name, so the
     * rejoin reuses it instead of starting another.
     */
    fun reclaim(uuid: UUID) {
        val client = clients[uuid] as? RealClientConnection ?: return
        if (Bukkit.getPlayer(uuid) == null && clients.remove(uuid, client)) realClients.release(client, healthy = true)
    }

    fun forget(name: String) {
        pendingByName.remove(name.lowercase())
    }

    /** Drops a real client whose join failed or was cancelled, wherever the join got to. */
    fun forget(client: RealClientConnection) {
        pendingByName.remove(client.name.lowercase(), client)
        clients.entries.removeIf { it.value === client }
    }

    companion object {
        @Volatile private var instance: HarnessRuntime? = null
        val current: HarnessRuntime
            get() = instance ?: error("The harness runtime is only available inside a running Paper test server")

        fun install(runtime: HarnessRuntime) {
            instance = runtime
        }
    }
}
