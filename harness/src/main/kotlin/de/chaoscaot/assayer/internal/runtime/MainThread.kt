package de.chaoscaot.assayer.internal.runtime

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

/** Runs coroutines on the server main thread, resuming through the Bukkit scheduler. */
internal class MainThreadDispatcher(private val plugin: Plugin) : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = !Bukkit.isPrimaryThread()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (plugin.isEnabled) Bukkit.getScheduler().runTask(plugin, block) else block.run()
    }
}

/** Suspends for [ticks] server ticks. `0` resumes on the next tick. */
internal suspend fun awaitTicks(plugin: Plugin, ticks: Long) {
    suspendCancellableCoroutine { cont: CancellableContinuation<Unit> ->
        val task = Bukkit.getScheduler().runTaskLater(plugin, Runnable { cont.resume(Unit) }, ticks.coerceAtLeast(1))
        cont.invokeOnCancellation { task.cancel() }
    }
}
