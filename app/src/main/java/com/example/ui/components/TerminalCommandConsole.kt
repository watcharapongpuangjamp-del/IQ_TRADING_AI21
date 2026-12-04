package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.engine.TerminalCommandEngine
import com.example.model.TerminalCommandLogEntry
import com.example.model.TerminalCommandStatus
import com.example.ui.theme.LocalTradingColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TerminalCommandConsoleCard(
    instrument: String,
    commandLogs: List<TerminalCommandLogEntry>,
    commandHistory: List<String>,
    onExecuteCommand: (String) -> Unit,
    onClearConsole: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    var expanded by remember { mutableStateOf(true) }
    var inputText by remember { mutableStateOf("") }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val outputScrollState = rememberScrollState()

    val suggestions = remember(inputText) {
        if (inputText.isBlank()) emptyList()
        else TerminalCommandEngine.autocompleteSuggestions(inputText)
    }

    LaunchedEffect(commandLogs.size) {
        outputScrollState.animateScrollTo(outputScrollState.maxValue)
    }

    fun submitCurrent() {
        val cmd = inputText.trim()
        if (cmd.isNotEmpty()) {
            onExecuteCommand(cmd)
            inputText = ""
        }
    }

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("terminal_command_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = "Terminal Command Console",
                        tint = tradingColors.cyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "TERMINAL COMMAND CONSOLE",
                            style = MaterialTheme.typography.labelLarge,
                            color = tradingColors.cyan,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${TerminalCommandEngine.COMMAND_CATALOG.size} Full Allowed Commands • Risk Gate Protected",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onClearConsole,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("terminal_command_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "Clear Terminal Console",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("terminal_command_toggle")
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "Collapse Command Console" else "Expand Command Console",
                            tint = tradingColors.cyan
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Quick Command Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TerminalCommandEngine.QUICK_CHIPS.forEach { cmd ->
                            val chipTint = when (cmd) {
                                "call" -> tradingColors.bullish
                                "put", "stop" -> tradingColors.bearish
                                "trade", "backtest" -> tradingColors.warning
                                else -> tradingColors.cyan
                            }
                            AssistChip(
                                onClick = { onExecuteCommand(cmd) },
                                label = {
                                    Text(
                                        text = cmd,
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = chipTint,
                                        fontWeight = FontWeight.Bold
                                    )
                                },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = tradingColors.surfaceCanvas
                                ),
                                border = BorderStroke(1.dp, chipTint.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("terminal_quick_chip_$cmd")
                            )
                        }
                    }

                    // Console Output Log Window
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 230.dp)
                            .background(tradingColors.surfaceCanvas, RoundedCornerShape(12.dp))
                            .padding(10.dp)
                            .testTag("terminal_command_output_list")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(outputScrollState),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            commandLogs.forEach { entry ->
                                val statusColor = when (entry.status) {
                                    TerminalCommandStatus.SUCCESS -> tradingColors.bullish
                                    TerminalCommandStatus.WARNING -> tradingColors.warning
                                    TerminalCommandStatus.ERROR -> tradingColors.bearish
                                    TerminalCommandStatus.INFO -> tradingColors.cyan
                                }
                                val ts = timeFormatter.format(Date(entry.timestampMillis))
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (entry.commandText.isNotBlank()) {
                                        Text(
                                            text = "[$ts] $instrument > ${entry.commandText}",
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = statusColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    entry.lines.forEach { line ->
                                        Text(
                                            text = line,
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (entry.status == TerminalCommandStatus.ERROR) {
                                                tradingColors.bearish
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Autocomplete Suggestions when typing
                    if (suggestions.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            suggestions.forEach { spec ->
                                AssistChip(
                                    onClick = {
                                        inputText = if (spec.syntax.contains("<") || spec.syntax.contains("[")) {
                                            "${spec.command} "
                                        } else {
                                            spec.command
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = spec.syntax,
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tradingColors.cyan
                                        )
                                    },
                                    colors = AssistChipDefaults.assistChipColors(
                                        containerColor = tradingColors.cyanContainer.copy(alpha = 0.45f)
                                    ),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }

                    // Command Input Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = "พิมพ์คำสั่ง เช่น help, analyze, call 25, asset eurusd-otc",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            prefix = {
                                Text(
                                    text = "> ",
                                    fontFamily = FontFamily.Monospace,
                                    color = tradingColors.cyan,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { submitCurrent() }),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = tradingColors.cyan,
                                unfocusedBorderColor = tradingColors.cardBorder,
                                focusedContainerColor = tradingColors.surfaceCanvas,
                                unfocusedContainerColor = tradingColors.surfaceCanvas
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("terminal_command_input")
                        )

                        if (commandHistory.isNotEmpty()) {
                            IconButton(
                                onClick = { inputText = commandHistory.last() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("terminal_command_last_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = "Recall Last Command",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.width(0.dp))
                        }

                        FilledIconButton(
                            onClick = { submitCurrent() },
                            enabled = inputText.isNotBlank(),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = tradingColors.cyan,
                                contentColor = tradingColors.surfaceCanvas,
                                disabledContainerColor = tradingColors.cardBorder,
                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("terminal_command_send_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Execute Terminal Command"
                            )
                        }
                    }
                }
            }
        }
    }
}
