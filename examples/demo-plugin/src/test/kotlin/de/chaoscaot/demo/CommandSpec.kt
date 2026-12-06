package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.command
import de.chaoscaot.assayer.lastMessage
import de.chaoscaot.assayer.messages
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldContain
import de.chaoscaot.assayer.shouldContainMessage
import de.chaoscaot.assayer.shouldContainText
import de.chaoscaot.assayer.shouldHaveText
import de.chaoscaot.assayer.shouldNotContainMessage
import de.chaoscaot.assayer.shouldStartWith
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.event.player.PlayerCommandPreprocessEvent

/** Integration tests: commands registered through Brigadier, run by console and players. */
class CommandSpec : PaperSpec({
    tags(Tags.INTEGRATION)

    describe("/greet") {
        test("greets the console") {
            val result = console("greet")
            result.output shouldBe "Hello, console!"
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

    test("captures vanilla command feedback on the console") {
        console("difficulty").output shouldStartWith "The difficulty is"
    }

    test("leaves System.out out of console output") {
        val command = object : Command("diagnose") {
            override fun execute(sender: CommandSender, label: String, args: Array<String>): Boolean {
                println("debug: diagnosing")
                sender.sendMessage("All good")
                return true
            }
        }
        server.commandMap.register("demotest", command)
        onCleanup { server.commandMap.knownCommands.values.removeIf { it === command } }
        console("diagnose").output shouldBe "All good"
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
