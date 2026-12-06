package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeFalse
import de.chaoscaot.assayer.shouldBeTrue

/**
 * restartServer() stops the server between two tests and starts it again, so the plugin goes
 * through a real onDisable and onEnable. Only the server's files carry state across.
 */
class RestartSpec : PaperSpec({
    tags(Tags.INTEGRATION)

    test("the message of the day is only in memory while the server runs") {
        val plugin = plugin<DemoPlugin>()
        val file = plugin.dataFolder.resolve("motd.txt")
        file.delete() // left by an earlier run
        plugin.motd = "Back after the restart"
        file.exists().shouldBeFalse()
    }

    restartServer()

    test("onDisable saved it and onEnable loaded it again") {
        val plugin = plugin<DemoPlugin>()
        onCleanup { plugin.motd = null } // the final shutdown then deletes the file
        plugin.dataFolder.resolve("motd.txt").exists().shouldBeTrue()
        plugin.motd shouldBe "Back after the restart"
    }
})
