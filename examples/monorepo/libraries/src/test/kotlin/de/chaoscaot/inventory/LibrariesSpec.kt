package de.chaoscaot.inventory

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.shouldBe
import org.apache.commons.collections4.Bag

/** Tests use the copy of commons-collections4 that the server loaded from the plugin's `libraries:`. */
class LibrariesSpec : PaperSpec({
    test("tests and the plugin share libraries from plugin.yml") {
        val stock: Bag<String> = plugin<InventoryPlugin>().stock
        stock.add("diamond", 3)
        stock.getCount("diamond") shouldBe 3
    }
})
