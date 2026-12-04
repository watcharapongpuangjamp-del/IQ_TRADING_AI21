package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
fun TerminalCommandConsole(
    onExecute: (String) -> String,
    modifier: Modifier = Modifier
) {
    var input by remember { mutableStateOf("") }
    val history = remember { mutableStateListOf<Pair<String, String>>() }

    fun submit() {
        val command = input.trim()
        if (command.isBlank()) return
        val output = onExecute(command)
        if (output == "CLEAR") history.clear()
        else {
            history.add(command to output)
            while (history.size > 30) history.removeAt(0)
        }
        input = ""
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("COMMAND TERMINAL", style = MaterialTheme.typography.titleSmall)
            Text(
                "IQ Trading AI • Allow-listed commands • REAL LOCKED",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (history.isEmpty()) {
                    Text("พิมพ์ help เพื่อดูคำสั่ง", fontFamily = FontFamily.Monospace)
                } else {
                    history.takeLast(8).forEach { (command, output) ->
                        Text("> $command", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                        Text(output, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f).testTag("terminal_command_input"),
                    singleLine = true,
                    placeholder = { Text("พิมพ์คำสั่ง...") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submit() })
                )
                Button(onClick = { submit() }, modifier = Modifier.testTag("terminal_command_send")) {
                    Text("RUN")
                }
            }
        }
    }
}
