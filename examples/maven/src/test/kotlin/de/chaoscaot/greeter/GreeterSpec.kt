package de.chaoscaot.greeter

import de.chaoscaot.assayer.*
import org.apache.commons.collections4.Bag
import org.bukkit.Difficulty

class GreeterSpec : PaperSpec({
    test("/greet answers the player and counts greetings") {
        val player = player()
        player.command("greet Alice")
        player.command("greet Alice")
        player.messages() shouldContainMessage "Hello, Alice! (greeting #2)"
    }

    test("tests and the plugin share libraries from plugin.yml") {
        val greeted: Bag<String> = plugin<GreeterPlugin>().greeted()
        greeted.add("Bob", 3)
        greeted.getCount("Bob") shouldBe 3
    }

    test("serverProperties from the pom reach the server") {
        world.difficulty shouldBe Difficulty.HARD
    }
})
