package de.chaoscaot.assayer.internal.runtime

import de.chaoscaot.assayer.internal.client.FakeClient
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
    private val pendingByName = ConcurrentHashMap<String, FakeClient>()
    private val clients = ConcurrentHashMap<UUID, FakeClient>()

    init {
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun clientOf(player: Player): FakeClient = clients[player.uniqueId]
        ?: error("${player.name} is not a harness player; only players created with player()/join() can be driven")

    fun isFake(player: Player) = clients.containsKey(player.uniqueId)

    fun connect(client: FakeClient) {
        pendingByName[client.name.lowercase()] = client
        client.connect(clientAddress)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoin(event: PlayerJoinEvent) {
        val client = pendingByName.remove(event.player.name.lowercase()) ?: return
        clients[event.player.uniqueId] = client
        client.joined.complete(Unit)
    }

    /** Drops a client once its test ended. Kept until then so e.g. a kick reason stays readable. */
    fun release(uuid: UUID) {
        clients.remove(uuid)
    }

    fun forget(name: String) {
        pendingByName.remove(name.lowercase())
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
