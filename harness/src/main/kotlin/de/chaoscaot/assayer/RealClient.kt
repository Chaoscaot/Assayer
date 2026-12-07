package de.chaoscaot.assayer

import de.chaoscaot.assayer.internal.client.RealClientConnection
import de.chaoscaot.assayer.internal.runtime.HarnessRuntime
import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import java.io.File

/*
 * Players joined with `player { realClient = true }` are driven by a real, unmodified Minecraft
 * client in its own JVM. Everything a fake player supports works for them too (the server-side
 * actions and the received-packet accessors). `player.realClient` adds what only a real client
 * can do: act through the client's own code and report what it shows after decoding the packets.
 */

/** The real client behind a player joined with `player { realClient = true }`. */
class RealClient internal constructor(private val player: Player, private val connection: RealClientConnection) {
    /**
     * Types `/command` in the client's chat: the client sends it like a player pressing Enter.
     * Returns once the server has handled it.
     */
    suspend fun command(command: String) = connection.act("command", command.removePrefix("/"))

    /**
     * Sends a chat message from the client. Paper handles chat off the main thread, so wait for
     * its effects with `eventually { }`.
     */
    suspend fun chat(message: String) = connection.act("chat", message)

    /**
     * Clicks [slot] (raw slot index, top inventory first) in the container the client has open,
     * through the client's own container code. Returns once the server has handled the click.
     * Fails when the client shows no container screen.
     */
    suspend fun click(slot: Int, click: Click = Click.LEFT) =
        connection.act("click", slot.toString(), click.button.toString(), click.input.name)

    /**
     * Closes the open container like pressing Escape. Returns once the server has handled it.
     * Fails when the client shows no container screen.
     */
    suspend fun closeContainer() = connection.act("closeContainer")

    /** What the client shows, after it handled every packet the server sent so far. */
    suspend fun view(): RealClientView {
        connection.checkCurrent()
        connection.sync(HarnessRuntime.current.nms)
        connection.checkCurrent()
        return RealClientView.parse(connection.process.call("view"))
    }

    /** The screen the client shows (a container, the chat, a disconnect screen), or null in game. */
    suspend fun screen(): ClientScreen? = view().screen

    /** The chat lines the client shows, oldest first, as plain text. */
    suspend fun chatLines(): List<String> = view().chat

    /**
     * Saves what the client renders now as a PNG under `<server dir>/real-clients/screenshots/`
     * and returns the file. Look at it to check a GUI or a HUD element.
     */
    suspend fun screenshot(name: String = "${player.name}-${System.currentTimeMillis()}"): File {
        require(name.matches(Regex("[A-Za-z0-9._-]+"))) { "Screenshot names may only use letters, digits, '.', '_' and '-'" }
        connection.checkCurrent()
        connection.sync(HarnessRuntime.current.nms)
        connection.checkCurrent()
        val file = File(connection.process.gameDir.parentFile, "screenshots/$name.png").absoluteFile
        file.parentFile.mkdirs()
        connection.process.call("screenshot", file.path)
        return file
    }
}

/** The real client of a player joined with `player { realClient = true }`. */
val Player.realClient: RealClient
    get() {
        val connection = HarnessRuntime.current.clientOf(this) as? RealClientConnection
            ?: error("$name has no real client; join it with player { realClient = true }")
        // After a rejoin under the same name, an old Player object would find the new client.
        check(connection.belongsTo((this as org.bukkit.craftbukkit.entity.CraftPlayer).handle)) {
            "This Player object is from an earlier join of $name; use the Player the rejoin returned"
        }
        return RealClient(this, connection)
    }

/** An item a real client shows in a container slot. [name] is the name as displayed, as plain text. */
data class ClientItem(val type: Key, val amount: Int, val name: String)

/**
 * A screen a real client shows. [type] is the client's screen class, for example
 * `net.minecraft.client.gui.screens.inventory.ContainerScreen`; [title] is plain text; [items]
 * holds the non-empty slots of a container screen by raw slot index.
 */
data class ClientScreen(val type: String, val title: String, val items: Map<Int, ClientItem>)

/** What a real client shows: the open [screen], the [chat] lines and, after a disconnect, its reason. */
data class RealClientView(
    val screen: ClientScreen?,
    val chat: List<String>,
    val disconnectReason: String?,
) {
    internal companion object {
        /** Reads the agent's `key=value` lines (see client-agent's Commands.view). */
        fun parse(text: String): RealClientView {
            var type: String? = null
            var title = ""
            var reason: String? = null
            val items = LinkedHashMap<Int, ClientItem>()
            val chat = mutableListOf<String>()
            for (line in text.lineSequence().filter { it.isNotEmpty() }) {
                val key = line.substringBefore('=')
                val value = unescape(line.substringAfter('='))
                when (key) {
                    "screen" -> type = value
                    "title" -> title = value
                    "disconnect" -> reason = value
                    "chat" -> chat += value
                    "slot" -> {
                        val (index, item, amount, name) = value.split('\t', limit = 4)
                        items[index.toInt()] = ClientItem(Key.key(item), amount.toInt(), name)
                    }
                }
            }
            return RealClientView(type?.let { ClientScreen(it, title, items) }, chat, reason)
        }

        private fun unescape(value: String): String = buildString {
            var i = 0
            while (i < value.length) {
                val c = value[i++]
                if (c != '\\' || i == value.length) {
                    append(c)
                    continue
                }
                append(
                    when (val escaped = value[i++]) {
                        'n' -> '\n'
                        'r' -> '\r'
                        else -> escaped
                    },
                )
            }
        }
    }
}
