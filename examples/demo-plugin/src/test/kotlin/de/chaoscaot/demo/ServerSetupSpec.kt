package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.plainText
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeType
import org.bukkit.Difficulty
import org.bukkit.Material

/** The server setup from build.gradle.kts, src/test/server and the world template in src/test/world. */
class ServerSetupSpec : PaperSpec({
    tags(Tags.INTEGRATION)

    describe("server files") {
        test("server.properties entries are merged into the defaults") {
            server.motd().plainText() shouldBe "Demo-Testserver für Grüße"
        }

        test("serverProperties in the build script win over the file") {
            world.difficulty shouldBe Difficulty.HARD
        }

        test("the file cannot switch on online mode, so fake players still join") {
            server.onlineMode shouldBe false
            player().isOnline shouldBe true
        }

        test("plugin config files replace the plugin's defaults") {
            plugin<DemoPlugin>().config.getInt("diamond-reward") shouldBe 3
        }
    }

    test("server arguments reach Paper") {
        server.maxPlayers shouldBe 150
    }

    describe("the main world") {
        test("has the configured name, not the one in server.properties") {
            world.name shouldBe "42"
        }

        test("starts from the template") {
            world.getBlockAt(5, -60, 5) shouldBeType Material.GOLD_BLOCK
        }

        test("keeps plugin data from the template in its world folder") {
            world.worldFolder.resolve("regions.json").readText().trim() shouldBe """{"regions":["spawn"]}"""
        }
    }
})
