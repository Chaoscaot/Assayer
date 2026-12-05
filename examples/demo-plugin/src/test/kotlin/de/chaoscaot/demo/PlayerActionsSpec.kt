package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.attack
import de.chaoscaot.assayer.dropHeldItem
import de.chaoscaot.assayer.kickReason
import de.chaoscaot.assayer.messages
import de.chaoscaot.assayer.moveTo
import de.chaoscaot.assayer.selectSlot
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldContainMessage
import de.chaoscaot.assayer.shouldHaveText
import de.chaoscaot.assayer.sounds
import de.chaoscaot.assayer.swapHands
import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.entity.Zombie
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.ItemStack

/** The client actions available on harness players, each checked through the event it causes. */
class PlayerActionsSpec : PaperSpec({
    tags(Tags.E2E)

    test("selecting a hotbar slot") {
        val player = player()
        val event = expectEvent<PlayerItemHeldEvent> { player.selectSlot(3) }
        event.newSlot shouldBe 3
        player.inventory.heldItemSlot shouldBe 3
    }

    test("dropping the held item") {
        val player = player()
        player.inventory.setItemInMainHand(ItemStack(Material.STONE, 5))
        val event = expectEvent<PlayerDropItemEvent> { player.dropHeldItem() }
        event.itemDrop.itemStack.amount shouldBe 1
        player.inventory.itemInMainHand.amount shouldBe 4
    }

    test("swapping hands") {
        val player = player()
        player.inventory.setItemInMainHand(ItemStack(Material.SHIELD))
        expectEvent<PlayerSwapHandItemsEvent> { player.swapHands() }
        player.inventory.itemInOffHand.type shouldBe Material.SHIELD
    }

    test("attacking an entity") {
        val player = player { location = origin }
        val zombie = spawn<Zombie>(origin.clone().add(1.5, 0.0, 0.0)) { it.setAI(false) }
        val event = expectEvent<EntityDamageByEntityEvent> { player.attack(zombie) }
        event.damager shouldBe player
    }

    test("walking") {
        val player = player { location = origin }
        val target = player.location.clone().add(0.5, 0.0, 0.0)
        val event = expectEvent<PlayerMoveEvent> { player.moveTo(target) }
        event.to.x shouldBe target.x
    }

    test("chat reaches other players") {
        val alice = player("Alice")
        val bob = player("Bob")
        val event = expectEvent<AsyncChatEvent> { alice.chat("hi bob") }
        event.signedMessage().message() shouldBe "hi bob"
        eventually { bob.messages() shouldContainMessage "hi bob" }
    }

    test("sounds played to the player are recorded") {
        val player = player()
        player.playSound(player.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f)
        player.sounds() shouldBe listOf(Key.key("entity.experience_orb.pickup"))
    }

    test("kicks are visible to the test") {
        val player = player()
        player.kick(Component.text("Bye"))
        awaitCondition { !player.isOnline }
        player.kickReason shouldHaveText "Bye"
    }
})
