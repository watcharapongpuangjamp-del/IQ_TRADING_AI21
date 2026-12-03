package com.example.terminal

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * In-process handoff for explicit ADB intent commands. No network listener or shell
 * interpreter is exposed by the Android app.
 */
object ExternalTerminalCommandBus {
    private val channel = Channel<String>(capacity = Channel.BUFFERED)
    val commands = channel.receiveAsFlow()

    fun submit(command: String) {
        if (command.isNotBlank()) channel.trySend(command.take(240))
    }
}
