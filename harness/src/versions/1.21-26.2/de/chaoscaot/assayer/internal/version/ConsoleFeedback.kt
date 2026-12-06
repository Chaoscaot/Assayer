package de.chaoscaot.assayer.internal.version

internal object ConsoleFeedback {
    /**
     * Before 26.3, `MinecraftServer.sendSystemMessage` logs the bare text, so every line its logger
     * prints while a command runs counts as feedback.
     */
    const val PREFIX = ""
}
