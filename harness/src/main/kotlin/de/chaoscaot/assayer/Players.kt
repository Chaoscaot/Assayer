package de.chaoscaot.assayer

import com.destroystokyo.paper.event.brigadier.AsyncPlayerSendSuggestionsEvent
import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent
import de.chaoscaot.assayer.internal.client.FakeClient
import de.chaoscaot.assayer.internal.runtime.HarnessRuntime
import io.papermc.paper.adventure.PaperAdventure
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.minecraft.core.BlockPos
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.craftbukkit.block.CraftBlock
import org.bukkit.craftbukkit.entity.CraftPlayer
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.inventory.EquipmentSlot
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/*
 * Client-side actions and received-packet assertions for players created with `player()`.
 *
 * Actions build the same serverbound packet a vanilla client sends and hand it to the player's
 * packet listener on the main thread. Effects (events, inventory changes, block updates) are
 * therefore visible as soon as the call returns. Received-packet accessors are suspending: they
 * first wait (while the server keeps ticking) until every packet sent so far has arrived.
 */

private val runtime get() = HarnessRuntime.current
private val Player.client: FakeClient get() = runtime.clientOf(this)
private val Player.nms get() = (this as CraftPlayer).handle
private val sequence = AtomicInteger(1)
private val suggestionIds = AtomicInteger()
private val tabCompleting = java.util.concurrent.ConcurrentHashMap.newKeySet<java.util.UUID>()

/** Handles a serverbound packet as if this player's client had sent it. */
fun Player.receivePacket(packet: Packet<ServerGamePacketListener>) {
    check(org.bukkit.Bukkit.isPrimaryThread()) { "Player actions must run on the main thread" }
    packet.handle(nms.connection)
}

/** Whether this player is driven by a harness client. */
val Player.isTestPlayer: Boolean get() = runtime.isFake(this)

// ---- chat & commands ----

/**
 * Types `/command` in chat. Fires PlayerCommandPreprocessEvent and dispatches like a real client.
 * Works the same for Brigadier commands and for legacy Bukkit commands (`plugin.yml` commands,
 * `CommandExecutor`, or `Command` objects registered on the CommandMap), since Paper routes both
 * through its dispatcher.
 */
fun Player.command(command: String) = receivePacket(ServerboundChatCommandPacket(command.removePrefix("/")))

/**
 * Presses Tab after typing `/[input]` and returns the suggestions the client receives, or an
 * empty list if the server sends none. Covers Brigadier suggestions, legacy `TabCompleter` and
 * `Command.tabComplete`, and `AsyncTabCompleteEvent`/`TabCompleteEvent` listeners.
 *
 * Throws if another call for the same player is still waiting, because Paper drops the older
 * request.
 */
suspend fun Player.tabComplete(input: String): List<String> {
    check(tabCompleting.add(uniqueId)) { "$name is already waiting for tab completion" }
    val watcher = object : Listener {}
    try {
        return requestTabCompletion(input, watcher)
    } finally {
        HandlerList.unregisterAll(watcher)
        tabCompleting.remove(uniqueId)
    }
}

private suspend fun Player.requestTabCompletion(input: String, watcher: Listener): List<String> {
    val buffer = "/" + input.removePrefix("/")
    val id = suggestionIds.incrementAndGet()
    // Paper answers asynchronously and sends nothing when there is nothing to suggest, so watch
    // the two events every request ends in to learn whether a reply packet is coming.
    val willReply = CompletableDeferred<Boolean>()
    val pluginManager = org.bukkit.Bukkit.getPluginManager()
    pluginManager.registerEvent(AsyncTabCompleteEvent::class.java, watcher, EventPriority.MONITOR, { _, e ->
        e as AsyncTabCompleteEvent
        // Cancelled: nothing is sent. Handled: Paper sends the completions itself, if any.
        if (e.sender === this && e.buffer == buffer && (e.isCancelled || (e.isHandled && e.completions().isEmpty()))) {
            willReply.complete(false)
        }
    }, runtime.plugin, false)
    pluginManager.registerEvent(AsyncPlayerSendSuggestionsEvent::class.java, watcher, EventPriority.MONITOR, { _, e ->
        e as AsyncPlayerSendSuggestionsEvent
        if (e.player === this && e.buffer == buffer) willReply.complete(!e.isCancelled && !e.suggestions.isEmpty)
    }, runtime.plugin, false)
    receivePacket(ServerboundCommandSuggestionPacket(id, buffer))
    return withTimeoutOrNull(10.seconds) { if (willReply.await()) awaitSuggestions(id) else emptyList() }
        ?: error("$name got no tab-completion answer for $buffer within 10s (tab completion disabled or throttled?)")
}

private suspend fun Player.awaitSuggestions(id: Int): List<String> {
    while (true) {
        packets<ClientboundCommandSuggestionsPacket>().firstOrNull { it.id() == id }
            ?.let { reply -> return reply.suggestions().map { it.text() } }
        de.chaoscaot.assayer.internal.runtime.awaitTicks(runtime.plugin, 1)
    }
}

// Sending chat: use Bukkit's Player.chat(String), which runs the full chat pipeline.

// ---- interaction ----

/** Right-clicks [block] on [face], like using the held item on it. The player must be in reach. */
fun Player.rightClick(block: Block, face: BlockFace = BlockFace.UP, hand: EquipmentSlot = EquipmentSlot.HAND) {
    val pos = (block as CraftBlock).position
    val hit = BlockHitResult(Vec3.atCenterOf(pos), CraftBlock.blockFaceToNotch(face)!!, pos, false)
    receivePacket(ServerboundUseItemOnPacket(hand.nms(), hit, sequence.incrementAndGet()))
}

/** Right-clicks the air with the held item (eating, throwing, using a custom item...). */
fun Player.rightClickAir(hand: EquipmentSlot = EquipmentSlot.HAND) {
    receivePacket(ServerboundUseItemPacket(hand.nms(), sequence.incrementAndGet(), location.yaw, location.pitch))
}

/** Starts digging [block]. In creative mode this breaks it instantly. */
fun Player.leftClick(block: Block, face: BlockFace = BlockFace.UP) =
    playerAction(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, block, face)

/** Finishes digging [block] (send after the block's break time in survival). */
fun Player.finishBreaking(block: Block, face: BlockFace = BlockFace.UP) =
    playerAction(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, block, face)

/** Right-clicks [entity] (villager trades, mounting, custom NPC interactions). */
fun Player.interact(entity: Entity, hand: EquipmentSlot = EquipmentSlot.HAND) {
    val offset = Vec3(0.0, entity.height / 2, 0.0)
    receivePacket(ServerboundInteractPacket(entity.entityId, hand.nms(), offset, isSneaking))
}

/** Attacks [entity] with the held item. */
fun Player.attack(entity: Entity) = receivePacket(ServerboundAttackPacket(entity.entityId))

/** Selects hotbar slot 0-8. */
fun Player.selectSlot(slot: Int) {
    require(slot in 0..8) { "hotbar slot must be 0-8" }
    receivePacket(ServerboundSetCarriedItemPacket(slot))
}

/** Drops the held item (or the whole stack). */
fun Player.dropHeldItem(wholeStack: Boolean = false) = playerAction(
    if (wholeStack) ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS else ServerboundPlayerActionPacket.Action.DROP_ITEM,
    null, BlockFace.DOWN,
)

/** Swaps main and off hand (the F key). */
fun Player.swapHands() = playerAction(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, null, BlockFace.DOWN)

/**
 * Moves to [target] like a walking client would. Large jumps are rejected by the server as
 * "moved too quickly". If the server teleported the player, this first waits until the client's
 * teleport confirmation was processed, because the server ignores movement until then.
 */
suspend fun Player.moveTo(target: Location, onGround: Boolean = true) {
    awaitTeleportConfirmed()
    receivePacket(ServerboundMovePlayerPacket.PosRot(target.x, target.y, target.z, target.yaw, target.pitch, onGround, false))
}

// ---- inventories ----

/** How a slot is clicked, mirroring vanilla client inputs. */
enum class Click(internal val input: ContainerInput, internal val button: Int) {
    LEFT(ContainerInput.PICKUP, 0),
    RIGHT(ContainerInput.PICKUP, 1),
    SHIFT_LEFT(ContainerInput.QUICK_MOVE, 0),
    SHIFT_RIGHT(ContainerInput.QUICK_MOVE, 1),
    MIDDLE(ContainerInput.CLONE, 2),
    DROP(ContainerInput.THROW, 0),
    CONTROL_DROP(ContainerInput.THROW, 1),
    DOUBLE_CLICK(ContainerInput.PICKUP_ALL, 0),
    SWAP_OFFHAND(ContainerInput.SWAP, 40),
}

/**
 * Clicks [slot] in the currently open inventory view (raw slot index: top inventory first,
 * then the player's inventory). Fires InventoryClickEvent exactly like a real client click.
 */
fun Player.click(slot: Int, click: Click = Click.LEFT) {
    val menu = nms.containerMenu
    receivePacket(
        ServerboundContainerClickPacket(
            menu.containerId, menu.stateId, slot.toShort(), click.button.toByte(), click.input,
            Int2ObjectOpenHashMap(), HashedStack.EMPTY,
        ),
    )
}

/** Presses number key [hotbarKey] (0-8) while hovering [slot]. */
fun Player.clickNumberKey(slot: Int, hotbarKey: Int) {
    val menu = nms.containerMenu
    receivePacket(
        ServerboundContainerClickPacket(
            menu.containerId, menu.stateId, slot.toShort(), hotbarKey.toByte(), ContainerInput.SWAP,
            Int2ObjectOpenHashMap(), HashedStack.EMPTY,
        ),
    )
}

/** Closes the open inventory like pressing Escape (fires InventoryCloseEvent with reason PLAYER). */
fun Player.closeContainer() = receivePacket(ServerboundContainerClosePacket(nms.containerMenu.containerId))

// ---- received packets ----

/** Suspends until every packet sent to this player so far has reached its client. */
suspend fun Player.syncClient() = client.sync(runtime.nms)

/** Every clientbound packet received so far, oldest first. */
suspend fun Player.receivedPackets(): List<Packet<*>> {
    val c = client
    c.sync(runtime.nms)
    return c.received.toList()
}

/** Received packets of type [T], e.g. `player.packets<ClientboundBossEventPacket>()`. */
suspend inline fun <reified T : Packet<*>> Player.packets(): List<T> = receivedPackets().filterIsInstance<T>()

/** Chat messages shown in the chat box (system messages and player chat), oldest first. */
suspend fun Player.messages(): List<Component> = receivedPackets().mapNotNull {
    when (it) {
        is ClientboundSystemChatPacket -> if (it.overlay) null else PaperAdventure.asAdventure(it.content)
        is ClientboundPlayerChatPacket -> it.unsignedContent.orElse(null)?.let(PaperAdventure::asAdventure)
            ?: Component.text(it.body.content)
        is ClientboundDisguisedChatPacket -> PaperAdventure.asAdventure(it.message)
        else -> null
    }
}

/** The most recent chat message, or null. */
suspend fun Player.lastMessage(): Component? = messages().lastOrNull()

/** Action bar texts received, oldest first. */
suspend fun Player.actionBars(): List<Component> = receivedPackets().mapNotNull {
    when (it) {
        is ClientboundSetActionBarTextPacket -> PaperAdventure.asAdventure(it.text)
        is ClientboundSystemChatPacket -> if (it.overlay) PaperAdventure.asAdventure(it.content) else null
        else -> null
    }
}

suspend fun Player.titles(): List<Component> = packets<ClientboundSetTitleTextPacket>().map { PaperAdventure.asAdventure(it.text) }

suspend fun Player.subtitles(): List<Component> =
    packets<ClientboundSetSubtitleTextPacket>().map { PaperAdventure.asAdventure(it.text) }

/** Keys of sounds played to this player, e.g. `minecraft:entity.experience_orb.pickup`. */
suspend fun Player.sounds(): List<Key> =
    packets<ClientboundSoundPacket>().map { PaperAdventure.asAdventure(it.sound.value().location()) }

/** Reason shown on the disconnect screen if the player was kicked, else null. */
val Player.kickReason: Component? get() = client.disconnectReason

/**
 * Forgets every packet received so far, so later assertions only see new ones. What the client
 * currently shows ([bossBars], [clientScoreboard], [tabListHeader]) stays as it is.
 */
suspend fun Player.clearReceived() {
    client.sync(runtime.nms)
    client.received.clear()
}

/** Disconnects the client and waits until the server has processed the quit. */
suspend fun Player.quit() {
    client.disconnect()
    while (isOnline) de.chaoscaot.assayer.internal.runtime.awaitTicks(runtime.plugin, 1)
}

/** Packets that make up what the client shows now, oldest first. Kept across [clearReceived]. */
internal suspend fun Player.shownStatePackets(): List<Packet<*>> {
    val c = client
    c.sync(runtime.nms)
    // One snapshot: toList() reads size then index, which races with a clear on reconfiguration.
    return ArrayList(c.shownState)
}

// ---- helpers ----

private val awaitingPosition = net.minecraft.server.network.ServerGamePacketListenerImpl::class.java
    .getDeclaredField("awaitingPositionFromClient").apply { isAccessible = true }

/** Suspends until the server no longer waits for this client to confirm a teleport. */
internal suspend fun Player.awaitTeleportConfirmed() {
    if (awaitingPosition.get(nms.connection) == null) return
    client.sync(runtime.nms)
    var ticks = 0
    // At normal speed: the server resends the teleport every 20 ticks while it waits.
    de.chaoscaot.assayer.internal.runtime.FastTicks.normal {
        while (awaitingPosition.get(nms.connection) != null) {
            check(ticks++ < 100) { "$name never confirmed its teleport" }
            de.chaoscaot.assayer.internal.runtime.awaitTicks(runtime.plugin, 1)
        }
    }
}

private fun EquipmentSlot.nms(): InteractionHand =
    if (this == EquipmentSlot.OFF_HAND) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND

private fun Player.playerAction(action: ServerboundPlayerActionPacket.Action, block: Block?, face: BlockFace) {
    val pos = (block as CraftBlock?)?.position ?: BlockPos.ZERO
    receivePacket(ServerboundPlayerActionPacket(action, pos, CraftBlock.blockFaceToNotch(face)!!, sequence.incrementAndGet()))
}
