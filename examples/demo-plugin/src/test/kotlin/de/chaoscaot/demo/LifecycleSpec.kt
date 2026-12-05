package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.messages
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeTrue
import de.chaoscaot.assayer.shouldContainMessage
import de.chaoscaot.assayer.shouldHaveSize
import org.bukkit.event.player.PlayerJoinEvent

/** Plugin lifecycle and failure behaviour. */
class LifecycleSpec : PaperSpec({
    tags(Tags.INTEGRATION)

    test("the plugin is enabled with its default config") {
        val plugin = plugin<DemoPlugin>()
        plugin.isEnabled.shouldBeTrue()
        plugin.config.getStringList("blocked-names") shouldBe listOf("Griefer")
    }

    test("config changes on disk apply after reloadConfig") {
        val plugin = plugin<DemoPlugin>()
        val file = plugin.dataFolder.resolve("config.yml")
        val original = file.readText()
        onCleanup {
            file.writeText(original)
            plugin.reloadConfig()
        }
        file.writeText(original.replace("Welcome, <player>!", "Hi <player>"))
        plugin.reloadConfig()
        player("Reloaded").messages() shouldContainMessage "Hi Reloaded"
    }

    test("an exception in a listener fails the test unless allowed") {
        allowServerErrors()
        listen<PlayerJoinEvent> { error("boom") }
        player()
    }

    test("an exception in a scheduled task fails the test unless allowed") {
        allowServerErrors()
        var ran = false
        server.scheduler.runTask(plugin<DemoPlugin>(), Runnable {
            ran = true
            error("task boom")
        })
        awaitTicks(3)
        ran.shouldBeTrue()
    }

    context("hooks") {
        val order = mutableListOf<String>()
        beforeEach { order += "before" }
        afterEach { order += "after" }

        test("run around each test") {
            order shouldBe listOf("before")
        }

        test("and again for the next one") {
            order shouldHaveSize 3
        }
    }
})
