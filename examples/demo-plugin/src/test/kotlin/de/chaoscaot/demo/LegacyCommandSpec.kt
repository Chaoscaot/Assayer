package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.command
import de.chaoscaot.assayer.lastMessage
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeEmpty
import de.chaoscaot.assayer.shouldContain
import de.chaoscaot.assayer.shouldHaveText
import de.chaoscaot.assayer.tabComplete
import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent
import org.bukkit.event.EventPriority
import org.bukkit.event.player.PlayerCommandPreprocessEvent

/** Integration tests for a legacy Bukkit command that doesn't use Brigadier. */
class LegacyCommandSpec : PaperSpec({
    tags(Tags.INTEGRATION)

    describe("/warp") {
        test("runs from the console and reports its result") {
            val result = console("warp spawn")
            result.success shouldBe true
            result.output shouldContain "Only players can warp"
        }

        test("teleports a player with permission") {
            val alice = player("Alice") { permission("demo.warp") }
            alice.command("warp arena")
            alice.location.blockX shouldBe world.spawnLocation.blockX + 10
            alice.lastMessage() shouldHaveText "Warped to arena"
        }

        test("works through its alias and the plugin prefix") {
            val alice = player("Alice") { permission("demo.warp") }
            alice.command("wp spawn")
            alice.lastMessage() shouldHaveText "Warped to spawn"
            alice.command("demo:warp arena")
            alice.lastMessage() shouldHaveText "Warped to arena"
        }

        test("prints usage for an unknown warp") {
            val alice = player("Alice") { permission("demo.warp") }
            alice.command("warp nowhere")
            alice.lastMessage() shouldHaveText "Usage: /warp <spawn|arena>"
        }

        test("refuses players without permission") {
            val bob = player("Bob")
            val before = bob.location
            bob.command("warp arena")
            bob.location shouldBe before
        }

        test("goes through PlayerCommandPreprocessEvent like a real client") {
            val alice = player { permission("demo.warp") }
            val event = expectEvent<PlayerCommandPreprocessEvent> { alice.command("warp spawn") }
            event.message shouldBe "/warp spawn"
        }

        test("tab-completes warp names from its TabCompleter") {
            val alice = player { permission("demo.warp") }
            alice.tabComplete("warp ") shouldBe listOf("arena", "spawn")
            alice.tabComplete("warp ar") shouldBe listOf("arena")
            alice.tabComplete("warp x").shouldBeEmpty()
        }
    }

    test("returns completions supplied by an AsyncTabCompleteEvent listener") {
        listen<AsyncTabCompleteEvent> { if (it.buffer == "/warp ") it.completions = listOf("hub") }
        player().tabComplete("warp ") shouldBe listOf("hub")
    }

    test("returns nothing when an AsyncTabCompleteEvent listener cancels") {
        listen<AsyncTabCompleteEvent> { if (it.buffer == "/warp ") it.completions = listOf("hub") }
        listen<AsyncTabCompleteEvent>(EventPriority.HIGHEST) { if (it.buffer == "/warp ") it.isCancelled = true }
        player { permission("demo.warp") }.tabComplete("warp ").shouldBeEmpty()
    }

    test("tab-completes Brigadier commands too") {
        val alice = player("Alice")
        alice.tabComplete("gre") shouldContain "greet"
    }
})
