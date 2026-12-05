package de.chaoscaot.assayer

import org.bukkit.Bukkit
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Records every [E] fired while it is active, including cancelled ones.
 * Created through [TestContext.recordEvents] and stopped automatically when the test ends.
 */
class EventRecorder<E : Event> internal constructor(
    val type: Class<E>,
    plugin: Plugin,
    priority: EventPriority,
    private val filter: (E) -> Boolean,
) : Listener {
    private val recorded = CopyOnWriteArrayList<E>()

    init {
        Bukkit.getPluginManager().registerEvent(type, this, priority, { _, event ->
            if (type.isInstance(event)) {
                val e = type.cast(event)
                if (filter(e)) recorded += e
            }
        }, plugin, false)
    }

    val events: List<E> get() = recorded.toList()
    val count: Int get() = recorded.size
    val first: E get() = recorded.firstOrNull() ?: fail("no ${type.simpleName} was fired")
    val last: E get() = recorded.lastOrNull() ?: fail("no ${type.simpleName} was fired")

    fun clear() = recorded.clear()
    fun stop() = HandlerList.unregisterAll(this)

    /** Asserts the event fired, exactly [times] times if given. Returns the events. */
    fun shouldHaveFired(times: Int? = null): List<E> {
        if (times == null && recorded.isEmpty()) fail("expected ${type.simpleName} to fire, but it did not")
        if (times != null && recorded.size != times) {
            throw HarnessAssertionError("expected ${type.simpleName} to fire $times time(s) but fired ${recorded.size}", "$times", "${recorded.size}")
        }
        return events
    }

    fun shouldNotHaveFired() {
        if (recorded.isNotEmpty()) fail("expected no ${type.simpleName}, but got ${recorded.size}")
    }
}
