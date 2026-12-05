package de.chaoscaot.shop

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.shared.SharedLib

/** The shared plugin comes from the `:shared` project and its classes are the ones the server loaded. */
class SharedLibSpec : PaperSpec({
    test("the shared plugin is installed and enabled") {
        plugin<SharedLib>().isEnabled shouldBe true
    }

    test("tests, the plugin and the shared plugin use the same classes") {
        val player = player()
        plugin<ShopPlugin>().wallets.deposit(player.uniqueId, 5)
        plugin<SharedLib>().wallets().balance(player.uniqueId) shouldBe 5L
    }
})
