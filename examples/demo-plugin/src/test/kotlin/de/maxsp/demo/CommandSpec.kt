package de.maxsp.demo

import de.maxsp.assayer.PaperSpec
import de.maxsp.assayer.Tags
import de.maxsp.assayer.command
import de.maxsp.assayer.lastMessage
import de.maxsp.assayer.messages
import de.maxsp.assayer.shouldBe
import de.maxsp.assayer.shouldContain
import de.maxsp.assayer.shouldContainMessage
import de.maxsp.assayer.shouldContainText
import de.maxsp.assayer.shouldHaveText
import de.maxsp.assayer.shouldNotContainMessage
import org.bukkit.event.player.PlayerCommandPreprocessEvent

/** Integration tests: commands registered through Brigadier, run by console and players. */
class CommandSpec : PaperSpec({
    tags(Tags.INTEGRATION)

    describe("/greet") {
        test("greets the console") {
            val result = console("greet")
            result.output shouldContain "Hello"
        }

        test("greets the player who runs it") {
            val alice = player("Alice")
            alice.command("greet")
            alice.lastMessage() shouldHaveText "Hello, Alice!"
        }

        test("greets another player") {
            val alice = player("Alice")
            val bob = player("Bob")
            alice.command("greet Bob")
            bob.messages() shouldContainMessage "Hello, Bob!"
            alice.messages() shouldNotContainMessage "Hello, Bob!"
        }

        test("reports unknown players") {
            val alice = player("Alice")
            alice.command("greet Nobody")
            alice.lastMessage() shouldContainText "is not online"
        }

        test("goes through PlayerCommandPreprocessEvent like a real client") {
            val alice = player()
            val event = expectEvent<PlayerCommandPreprocessEvent> { alice.command("greet") }
            event.message shouldBe "/greet"
        }
    }

    describe("/heal") {
        test("requires the demo.heal permission") {
            val player = player()
            player.health = 5.0
            player.command("heal")
            player.health shouldBe 5.0
        }

        test("heals players with permission") {
            val medic = player { permission("demo.heal") }
            medic.health = 5.0
            medic.foodLevel = 3
            medic.command("heal")
            medic.health shouldBe 20.0
            medic.foodLevel shouldBe 20
            medic.lastMessage() shouldHaveText "You have been healed"
        }
    }
})
