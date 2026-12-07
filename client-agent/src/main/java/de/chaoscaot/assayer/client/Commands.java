package de.chaoscaot.assayer.client;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * What the harness can ask the client to do. Everything that touches the game runs on the client
 * thread. Actions end by sending a pong with the harness's marker id right after their packet, so
 * the harness learns when the server has received it.
 */
final class Commands {
    private static final ScheduledExecutorService POLL = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Assayer poll");
        t.setDaemon(true);
        return t;
    });

    /** At the 30 frames per second the options set, several frames. */
    private static final long SCREENSHOT_DELAY_MS = 200;

    /**
     * Requests waiting for the client thread. Not the client's own task queue: disconnecting
     * clears that, which would drop a request sent just before a kick.
     */
    private static final ConcurrentLinkedQueue<Runnable> TASKS = new ConcurrentLinkedQueue<>();

    static {
        // Picks up requests whose drain task a disconnect dropped.
        POLL.scheduleWithFixedDelay(() -> {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && !TASKS.isEmpty()) mc.execute(Commands::drain);
            } catch (Throwable ignored) {
                // Retried on the next run.
            }
        }, 100, 100, TimeUnit.MILLISECONDS);
    }

    private Commands() {}

    static CompletableFuture<String> handle(String verb, String[] args) {
        return switch (verb) {
            case "ready" -> ready();
            case "join" -> onClient(() -> join(args[0], args[1], Integer.parseInt(args[2])));
            case "leave" -> onClient(Commands::leave);
            case "command" -> action(args[1], player -> player.connection.sendCommand(args[0]));
            case "chat" -> action(args[1], player -> player.connection.sendChat(args[0]));
            case "click" -> action(args[3], player -> {
                // Not player.containerMenu: without a screen that is the player's inventory.
                Minecraft.getInstance().gameMode.handleContainerInput(containerScreen().getMenu().containerId,
                    Integer.parseInt(args[0]), Integer.parseInt(args[1]), ContainerInput.valueOf(args[2]), player);
            });
            // Not LocalPlayer.closeContainer: without a screen that closes the player's inventory.
            case "closeContainer" -> action(args[0], player -> containerScreen().onClose());
            case "view" -> onClient(Commands::view);
            case "screenshot" -> screenshot(Path.of(args[0]));
            default -> CompletableFuture.failedFuture(new IllegalArgumentException("Unknown request " + verb));
        };
    }

    /** Completes once the client has loaded its resources and shows a screen without an overlay. */
    private static CompletableFuture<String> ready() {
        CompletableFuture<String> done = new CompletableFuture<>();
        POLL.scheduleWithFixedDelay(() -> {
            if (done.isDone()) throw new IllegalStateException("stop polling");
            Minecraft mc = Minecraft.getInstance();
            // Set early in the constructor, before the GUI exists.
            if (mc == null || mc.gui == null) return;
            mc.execute(() -> {
                if (mc.gui.overlay() == null && mc.gui.screen() != null) done.complete("");
            });
        }, 100, 100, TimeUnit.MILLISECONDS);
        return done;
    }

    private static String join(String name, String host, int port) throws ReflectiveOperationException {
        Minecraft mc = Minecraft.getInstance();
        joins++;
        // Still in the last test's world if that player's leave did not get through.
        if (mc.level != null) mc.disconnectFromWorld(Component.literal("Joining again"));
        // The client joins as a new name for each test player; the server is in offline mode.
        UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Field user = Minecraft.class.getDeclaredField("user");
        user.setAccessible(true);
        user.set(mc, new User(name, uuid, "0", Optional.empty(), Optional.empty()));
        String address = host + ":" + port;
        ConnectScreen.startConnecting(new TitleScreen(), mc, new ServerAddress(host, port),
            new ServerData(name, address, ServerData.Type.OTHER), false, null);
        return "";
    }

    private static String leave() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) mc.disconnectFromWorld(Component.literal("Test ended"));
        else if (!(mc.gui.screen() instanceof TitleScreen)) mc.gui.setScreen(new TitleScreen());
        return "";
    }

    private interface PlayerAction {
        void run(LocalPlayer player);
    }

    private static boolean insideDisconnect() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
            frame.getClassName().equals(Minecraft.class.getName()) && frame.getMethodName().startsWith("disconnect")));
    }

    private static AbstractContainerScreen<?> containerScreen() {
        if (Minecraft.getInstance().gui.screen() instanceof AbstractContainerScreen<?> screen) return screen;
        throw new IllegalStateException("The client shows no container screen");
    }

    private static CompletableFuture<String> action(String marker, PlayerAction action) {
        return onClient(() -> {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null || mc.getConnection() == null) throw new IllegalStateException("The client is not in a world");
            action.run(player);
            mc.getConnection().send(new ServerboundPongPacket(Integer.parseInt(marker)));
            return "";
        });
    }

    /**
     * What the client shows, one {@code key=value} line per item: the open screen's class and
     * title, the reason on a disconnect screen, the slots of an open container and the chat lines.
     */
    private static String view() throws ReflectiveOperationException {
        Minecraft mc = Minecraft.getInstance();
        StringBuilder out = new StringBuilder();
        Screen screen = mc.gui.screen();
        if (screen != null) {
            line(out, "screen", screen.getClass().getName());
            line(out, "title", screen.getTitle().getString());
        }
        if (screen instanceof DisconnectedScreen) {
            Field details = DisconnectedScreen.class.getDeclaredField("details");
            details.setAccessible(true);
            line(out, "disconnect", ((DisconnectionDetails) details.get(screen)).reason().getString());
        }
        if (screen instanceof AbstractContainerScreen<?> container) {
            for (Slot slot : container.getMenu().slots) {
                ItemStack item = slot.getItem();
                if (item.isEmpty()) continue;
                line(out, "slot", slot.index + "\t" + item.typeHolder().getRegisteredName() + "\t" + item.getCount() + "\t"
                    + item.getHoverName().getString());
            }
        }
        Field messages = net.minecraft.client.gui.components.ChatComponent.class.getDeclaredField("allMessages");
        messages.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.List<GuiMessage> chat = (java.util.List<GuiMessage>) messages.get(mc.gui.hud.getChat());
        // Newest first in the client; oldest first here.
        for (int i = chat.size() - 1; i >= 0; i--) line(out, "chat", chat.get(i).content().getString());
        return out.toString();
    }

    private static void line(StringBuilder out, String key, String value) {
        out.append(key).append('=').append(value.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")).append('\n');
    }

    /**
     * Captures the render target once a few frames went by: the client may have handled the
     * latest packets (an opened menu) without drawing them yet.
     */
    private static CompletableFuture<String> screenshot(Path target) {
        CompletableFuture<String> done = new CompletableFuture<>();
        long join = joins;
        // Through the agent's queue, so a disconnect in the meantime does not drop the capture.
        POLL.schedule(() -> onClient(() -> {
            if (joins != join) throw new IllegalStateException("The client joined again before the screenshot was taken");
            Minecraft mc = Minecraft.getInstance();
            Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    image.writeToFile(target);
                    done.complete(target.toString());
                } catch (Throwable t) {
                    done.completeExceptionally(t);
                }
            });
            return "";
        }).whenComplete((ignored, t) -> {
            if (t != null) done.completeExceptionally(t);
        }), SCREENSHOT_DELAY_MS, TimeUnit.MILLISECONDS);
        return done;
    }

    private interface ClientTask {
        String run() throws Exception;
    }

    private static CompletableFuture<String> onClient(ClientTask task) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return CompletableFuture.failedFuture(new IllegalStateException("The client has not started yet"));
        CompletableFuture<String> done = new CompletableFuture<>();
        TASKS.add(() -> {
            try {
                done.complete(task.run());
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        mc.execute(Commands::drain);
        return done;
    }

    /** Only on the client thread. */
    private static boolean draining;

    /** Counts joins, so a delayed screenshot does not capture a later player's session. */
    private static volatile long joins;

    /**
     * Runs the queued requests in order. Not nested: the client runs its tasks while it
     * disconnects, and a request must not start inside the one before it.
     */
    private static void drain() {
        // The client runs its tasks while it disconnects, also when a server kicks it; a join
        // run then would be undone by the rest of that disconnect. The poll retries later.
        if (draining || insideDisconnect()) return;
        draining = true;
        try {
            Runnable task;
            while ((task = TASKS.poll()) != null) task.run();
        } finally {
            draining = false;
        }
    }
}
