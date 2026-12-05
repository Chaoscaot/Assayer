package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.shouldBeLessThan
import kotlin.time.Duration.Companion.milliseconds

/** Performance budgets: micro-benchmarks on the main thread and server tick times under load. */
class PerformanceSpec : PaperSpec({
    tags(Tags.PERFORMANCE, Tags.SLOW)

    test("stats lookups are cheap") {
        val stats = plugin<DemoPlugin>().stats
        val player = player()
        val result = benchmark("diamonds lookup", iterations = 10_000) { stats.diamonds(player) }
        result.p95 shouldBeLessThan 1.milliseconds
    }

    test("twenty players keep the server under 50 mspt") {
        val ticks = measureTicks(ticks = 40) {
            repeat(20) { player() }
        }
        ticks.meanMspt shouldBeLessThan 50.0
    }
})
