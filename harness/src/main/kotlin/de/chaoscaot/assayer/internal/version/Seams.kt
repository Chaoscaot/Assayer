package de.chaoscaot.assayer.internal.version

import net.kyori.adventure.text.format.NamedTextColor
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import java.net.InetAddress
import java.net.InetSocketAddress

/*
 * Server internals that differ between Minecraft versions live in harness/src/versions/<range>,
 * one object per difference: ClientLoading, CodeOfConduct, ContainerClicks, EntityInteractions,
 * GameProtocol, Login, Movement, ReceivedPackets, Teams, Teleports, TickLoop, Transport and
 * ConsoleFeedback. Each harness line compiles the one directory per object whose range holds its
 * versions (see build-logic/src/main/kotlin/assayer.harness.gradle.kts). Every variant of an object
 * keeps the same signatures, so the shared code compiles against any of them. This file holds the
 * types those signatures share.
 */

/** A container click kind; each variant maps it to the server's own enum by name. */
internal enum class ClickInput { PICKUP, QUICK_MOVE, SWAP, CLONE, THROW, PICKUP_ALL }

/** What a team packet's parameters carry, in the form the client view needs. */
internal data class TeamParameters(val displayName: Component, val prefix: Component, val suffix: Component, val color: NamedTextColor?)

/**
 * Where a TCP harness client connects: the address the server is bound to (127.0.0.1 unless the
 * build's `serverProperties` sets another `server-ip`), or loopback when it listens on all of them.
 */
internal fun tcpServerAddress(server: MinecraftServer): InetSocketAddress {
    val bound = server.localIp.takeUnless { it.isNullOrEmpty() }?.let(InetAddress::getByName)
    return InetSocketAddress(bound?.takeUnless { it.isAnyLocalAddress } ?: InetAddress.getLoopbackAddress(), server.port)
}
