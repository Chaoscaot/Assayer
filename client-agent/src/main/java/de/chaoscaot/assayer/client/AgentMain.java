package de.chaoscaot.assayer.client;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Starts the vanilla client with a control connection to the Assayer harness.
 *
 * The harness launches the client with this class as main class. It connects to the port in
 * {@code assayer.control}, sends the token in {@code assayer.token}, then hands over to Minecraft's
 * own main. Requests from the harness run on the client thread (see {@link Commands}). When the
 * connection closes, because the harness or its server stopped, the client halts.
 */
public final class AgentMain {
    private AgentMain() {}

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getProperty("assayer.control"));
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        out.writeUTF(System.getProperty("assayer.token"));
        out.flush();
        Thread control = new Thread(() -> serve(in, out), "Assayer control");
        control.setDaemon(true);
        control.start();
        net.minecraft.client.main.Main.main(args);
    }

    /** Request: id, verb, argument count, arguments. Response: id, ok flag, text. */
    private static void serve(DataInputStream in, DataOutputStream out) {
        try {
            while (true) {
                int id = in.readInt();
                String verb = in.readUTF();
                String[] args = new String[in.readInt()];
                for (int i = 0; i < args.length; i++) args[i] = readString(in);
                java.util.concurrent.CompletableFuture<String> result;
                try {
                    result = Commands.handle(verb, args);
                } catch (Throwable t) {
                    result = java.util.concurrent.CompletableFuture.failedFuture(t);
                }
                result.whenComplete((value, error) -> {
                    synchronized (out) {
                        try {
                            out.writeInt(id);
                            out.writeBoolean(error == null);
                            writeString(out, error == null ? value : describe(error));
                            out.flush();
                        } catch (IOException e) {
                            halt();
                        }
                    }
                });
            }
        } catch (Throwable t) {
            // Connection lost, or a bug here: either way the harness can't reach this client any more.
        } finally {
            halt();
        }
    }

    private static String describe(Throwable error) {
        Throwable cause = error.getCause() != null && error instanceof java.util.concurrent.CompletionException ? error.getCause() : error;
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    static String readString(DataInputStream in) throws IOException {
        byte[] bytes = new byte[in.readInt()];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    /** The harness is gone: nobody will stop this client otherwise. */
    private static void halt() {
        Runtime.getRuntime().halt(0);
    }
}
