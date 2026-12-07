package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.server.MinecraftServer

/** Real clients only run on the newest Paper version (see RealClients), never on these. */
internal object ActionMarkers {
    fun afterHandled(server: MinecraftServer, marker: ServerboundPongPacket, done: Runnable): Unit =
        throw UnsupportedOperationException("Real clients are not supported on this Paper version")
}
