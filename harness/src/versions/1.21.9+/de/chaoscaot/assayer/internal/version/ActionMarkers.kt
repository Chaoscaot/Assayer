package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.common.ServerCommonPacketListener
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.server.MinecraftServer
import java.lang.reflect.Proxy

/**
 * Learns when the server has handled what a real client sent before [marker]. The main thread
 * handles game packets (clicks) in its packet processor and chat and commands as tasks, so the
 * marker queues behind the packets, then behind the tasks.
 */
internal object ActionMarkers {
    fun afterHandled(server: MinecraftServer, marker: ServerboundPongPacket, done: Runnable) {
        val listener = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ServerCommonPacketListener::class.java)) { proxy, method, args ->
            when (method.name) {
                // On the main thread execute() would run at once; schedule() always queues.
                "handlePong" -> server.schedule(server.wrapRunnable(done))
                "shouldHandleMessage", "isAcceptingMessages" -> return@newProxyInstance true
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                "equals" -> return@newProxyInstance proxy === args?.get(0)
                "toString" -> return@newProxyInstance "AssayerActionMarker"
            }
            if (method.returnType == java.lang.Boolean.TYPE) false else null
        } as ServerCommonPacketListener
        server.packetProcessor().scheduleIfPossible(listener, marker)
    }
}
