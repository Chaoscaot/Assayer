package de.chaoscaot.assayer.internal.client

import net.kyori.adventure.text.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.server.MinecraftServer
import java.util.concurrent.CompletableFuture

/**
 * The client behind a test player: a [FakeClient] in the server JVM, or a [RealClientConnection]
 * to a vanilla client process. The received-packet accessors read from it.
 */
internal interface HarnessClient {
    val name: String

    /** Game packets sent to the client since it joined or `clearReceived()`, oldest first. */
    val received: MutableList<Packet<*>>

    /** Packets that make up what the client shows; see [FakeClient.shownState]. */
    val shownState: MutableList<Packet<*>>

    /** Completes once the player joined; fails with [KickedException] if the server refused it. */
    val joined: CompletableFuture<Unit>

    /** Reason shown on the disconnect screen, if the server disconnected the client. */
    val disconnectReason: Component?

    /** Suspends until every packet the server sent before the call has reached the client. */
    suspend fun sync(server: MinecraftServer)

    /** Disconnects the client; the server processes the quit later. */
    fun disconnect()
}
