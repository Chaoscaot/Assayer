package de.chaoscaot.demo

import de.chaoscaot.assayer.JoinResult
import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.messages
import de.chaoscaot.assayer.plainText
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeInstanceOf
import de.chaoscaot.assayer.shouldContainItem
import de.chaoscaot.assayer.shouldContainMessage
import org.bukkit.Material
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.event.player.PlayerJoinEvent

/** End-to-end: real clients go through login, configuration and join. */
class JoinSpec : PaperSpec({
    tags(Tags.E2E)

    test("players are welcomed with the configured message") {
        val steve = player("Steve")
        steve.messages() shouldContainMessage "Welcome, Steve!"
    }

    test("new players get the menu compass") {
        player().inventory.shouldContainItem(Material.COMPASS)
    }

    test("blocked names are denied at pre-login") {
        val result = join("Griefer")
        val denied = result.shouldBeInstanceOf<JoinResult.Denied>()
        denied.reason.plainText() shouldBe "You are not welcome here"
    }

    test("join fires the full event chain") {
        val preLogin = recordEvents<AsyncPlayerPreLoginEvent>()
        val join = expectEvent<PlayerJoinEvent> { player("Eventful") }
        join.player.name shouldBe "Eventful"
        preLogin.shouldHaveFired(times = 1)
    }

    test("the welcome message can be changed in the config") {
        val plugin = plugin<DemoPlugin>()
        val original = plugin.config.getString("welcome-message")
        plugin.config.set("welcome-message", "<player> joined the party")
        onCleanup { plugin.config.set("welcome-message", original) }
        player("Party").messages() shouldContainMessage "Party joined the party"
    }
})
