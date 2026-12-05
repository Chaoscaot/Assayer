package de.maxsp.demo

import de.maxsp.assayer.PaperSpec
import de.maxsp.assayer.Tags
import de.maxsp.assayer.shouldBe
import de.maxsp.assayer.quit
import de.maxsp.assayer.shouldThrow

/** Unit tests of one class, run against real Bukkit objects (a real player and its PDC). */
class StatsServiceSpec : PaperSpec({
    tags(Tags.UNIT)

    test("a new player has mined no diamonds") {
        val stats = plugin<DemoPlugin>().stats
        stats.diamonds(player()) shouldBe 0
    }

    test("diamonds accumulate") {
        val stats = plugin<DemoPlugin>().stats
        val player = player()
        stats.addDiamonds(player, 2)
        stats.addDiamonds(player, 3) shouldBe 5
    }

    test("stats survive a rejoin") {
        val stats = plugin<DemoPlugin>().stats
        stats.addDiamonds(player("Persistent"), 7)
        players.single().quit()
        val again = player("Persistent") { keepPlayerData = true }
        stats.diamonds(again) shouldBe 7
    }

    withData(0, -1, -100) { amount ->
        val stats = plugin<DemoPlugin>().stats
        shouldThrow<IllegalArgumentException> { stats.addDiamonds(player(), amount) }
    }
})
