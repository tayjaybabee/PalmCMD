package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.EntryOutput
import com.example.data.model.RunnerEntry
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalRelayColors

fun formatUptime(seconds: Long?): String {
    if (seconds == null || seconds < 0) return "—"
    if (seconds < 60) return "${seconds}s"
    val mins = seconds / 60
    if (mins < 60) return "${mins}m ${seconds % 60}s"
    val hrs = mins / 60
    return "${hrs}h ${mins % 60}m"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConsoleOutputSheet(
    fallbackEntry: RunnerEntry?,
    outputData: EntryOutput?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ext = LocalRelayColors.current
    val entry = outputData?.entry ?: fallbackEntry

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry?.name ?: "Console output",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = if (entry != null) "${entry.category.label} · shell: ${entry.shell}" else "Live output & PIDs",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (entry != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    if (entry.isRunning) {
                        StatusPill(
                            label = "Running · PID ${entry.pid ?: "?"}",
                            containerColor = ext.runningBg,
                            contentColor = ext.running,
                            showDot = true,
                            pulseDot = true,
                        )
                        StatusPill(
                            label = "Uptime ${formatUptime(entry.uptimeSeconds)}",
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                        if (entry.childPids.isNotEmpty()) {
                            StatusPill(
                                label = "Children: ${entry.childPids.joinToString(", ")}",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    } else if (entry.orphanedChildrenCount > 0) {
                        StatusPill(
                            label = "Root exited · ${entry.orphanedChildrenCount} orphaned child(ren)",
                            containerColor = ext.softOffBg,
                            contentColor = ext.softOff,
                            showDot = true,
                            pulseDot = true,
                        )
                    } else {
                        StatusPill(
                            label = buildString {
                                append("Stopped")
                                entry.lastPid?.let { append(" · last PID $it") }
                                entry.lastExitCode?.let { append(" · exit $it") }
                            },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                FilledTonalButton(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("console_refresh_button"),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh")
                }

                OutlinedButton(
                    onClick = onClear,
                    enabled = !isLoading,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("console_clear_button"),
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Clear")
                }
            }

            if (error != null) {
                Surface(
                    color = ext.hardOffBg,
                    contentColor = ext.hardOff,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (entry != null && entry.processChain.isNotEmpty()) {
                ProcessChainPanel(
                    nodes = entry.processChain,
                    title = "PROCESS CHAIN",
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Sleek dark terminal viewport
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF070B14),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp, max = 360.dp)
                    .testTag("console_output_box"),
            ) {
                Box(
                    modifier = Modifier
                        .background(Color(0xFF070B14))
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                ) {
                    val text = when {
                        isLoading && outputData == null -> "Loading console output…"
                        outputData?.output.isNullOrBlank() -> "(No console output yet. Start this entry to capture stdout & stderr.)"
                        else -> outputData!!.output
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFamily,
                        ),
                        color = Color(0xFFE2E8F0),
                    )
                }
            }

            if (outputData != null) {
                Text(
                    text = "${outputData.byteSize} bytes logged" +
                        (if (outputData.truncated) " (latest 64 KB)" else "") +
                        (outputData.updatedAt?.let { " · updated $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Tracked PID history for this entry
            val history = entry?.pidHistory.orEmpty()
            if (history.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Tracked PID history",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp),
                    ) {
                        history.take(6).forEach { rec ->
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = buildString {
                                        append("PID ${rec.pid ?: "?"} · ${rec.status}")
                                        rec.exitCode?.let { append(" (exit $it)") }
                                        val childCount = (rec.chain.size - 1).coerceAtLeast(rec.childPids.size)
                                        if (childCount > 0) append(" · $childCount child")
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = rec.trigger,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
