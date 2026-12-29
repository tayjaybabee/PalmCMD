package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ConnectionState
import com.example.data.model.EntryCategory
import com.example.data.model.ProcessChainNode
import com.example.data.model.RunnerEntry
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalRelayColors

@Composable
fun PulsingDot(
    color: Color,
    pulse: Boolean,
    modifier: Modifier = Modifier,
) {
    val alpha = if (pulse) {
        val transition = rememberInfiniteTransition(label = "pulse")
        val value by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(950, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "dot_alpha",
        )
        value
    } else {
        1f
    }

    Box(
        modifier = modifier
            .size(9.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun StatusPill(
    label: String,
    containerColor: Color,
    contentColor: Color,
    showDot: Boolean = false,
    pulseDot: Boolean = false,
    showLock: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
        ) {
            if (showLock) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                )
            } else if (showDot) {
                PulsingDot(color = contentColor, pulse = pulseDot)
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun EntryCard(
    entry: RunnerEntry,
    connectionState: ConnectionState,
    isExpanded: Boolean,
    isBusy: Boolean,
    onToggleExpand: () -> Unit,
    onStart: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onToggleAutostart: (Boolean) -> Unit,
    onOpenConsole: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalRelayColors.current
    val phoneBlockedByHardOff = entry.isHardOff || connectionState == ConnectionState.HARD_OFF
    val phoneBlockedBySoftConn = connectionState == ConnectionState.SOFT_OFF
    val canStartOrRestart = !isBusy && !phoneBlockedByHardOff && !phoneBlockedBySoftConn
    val canStop = !isBusy && connectionState != ConnectionState.HARD_OFF

    val borderColor = when {
        entry.isRunning -> ext.running.copy(alpha = 0.35f)
        entry.isHardOff -> ext.hardOff.copy(alpha = 0.35f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = if (isExpanded) 2.dp else 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("entry_card_${entry.id}"),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .heightIn(min = 68.dp)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (entry.category == EntryCategory.SCRIPT) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (entry.category == EntryCategory.SCRIPT) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (entry.category == EntryCategory.SCRIPT) {
                                Icons.Rounded.Code
                            } else {
                                Icons.Rounded.Terminal
                            },
                            contentDescription = entry.category.label,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (entry.category == EntryCategory.SCRIPT) {
                            entry.filename ?: "script"
                        } else {
                            entry.commandText ?: ""
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.width(8.dp))

                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    when {
                        entry.isRunning -> StatusPill(
                            label = entry.pid?.let { pid ->
                                if (entry.childPids.isNotEmpty()) "PID $pid (+${entry.childPids.size})" else "PID $pid"
                            } ?: "Running",
                            containerColor = ext.runningBg,
                            contentColor = ext.running,
                            showDot = true,
                            pulseDot = true,
                        )
                        entry.orphanedChildrenCount > 0 -> StatusPill(
                            label = "Orphan (${entry.orphanedChildrenCount})",
                            containerColor = ext.softOffBg,
                            contentColor = ext.softOff,
                            showDot = true,
                            pulseDot = true,
                        )
                        entry.isHardOff -> StatusPill(
                            label = "Hard Off",
                            containerColor = ext.hardOffBg,
                            contentColor = ext.hardOff,
                            showLock = true,
                        )
                        entry.isSoftOff -> StatusPill(
                            label = "Soft Off",
                            containerColor = ext.softOffBg,
                            contentColor = ext.softOff,
                        )
                        else -> StatusPill(
                            label = "Stopped",
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(R.string.cd_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(20.dp),
                )
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 420f)) + fadeIn(),
                exit = shrinkVertically(spring(dampingRatio = 0.85f, stiffness = 420f)) + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(14.dp))

                    // Detail grid (all required v1 expanded fields)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            DetailCell(
                                label = "NAME",
                                value = entry.name,
                                mono = false,
                                modifier = Modifier.weight(1f),
                            )
                            DetailCell(
                                label = "CATEGORY & SHELL",
                                value = "${entry.category.label} · ${entry.shell}",
                                mono = false,
                                modifier = Modifier.weight(0.95f),
                            )
                        }

                        DetailCell(
                            label = if (entry.category == EntryCategory.SCRIPT) "SCRIPT FILE" else "COMMAND",
                            value = if (entry.category == EntryCategory.SCRIPT) {
                                entry.filename ?: "—"
                            } else {
                                entry.commandText ?: "—"
                            },
                            mono = true,
                            highlightBg = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            DetailCell(
                                label = "STATUS",
                                value = if (entry.isRunning) {
                                    "Running (${formatUptime(entry.uptimeSeconds)})"
                                } else if (entry.lastExitCode != null) {
                                    "Stopped (exit ${entry.lastExitCode})"
                                } else {
                                    "Stopped"
                                },
                                mono = false,
                                modifier = Modifier.weight(1f),
                            )
                            DetailCell(
                                label = "TRACKED PID",
                                value = when {
                                    entry.isRunning && entry.pid != null -> entry.pid.toString()
                                    entry.lastPid != null -> "Last: ${entry.lastPid}"
                                    else -> "—"
                                },
                                mono = true,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (entry.processChain.isNotEmpty()) {
                            ProcessChainPanel(
                                nodes = entry.processChain,
                                title = "PROCESS CHAIN",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (entry.childPids.isNotEmpty()) {
                            DetailCell(
                                label = "CHILD PIDS",
                                value = entry.childPids.joinToString(", "),
                                mono = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        DetailCell(
                            label = "LAST STARTED",
                            value = entry.lastStartedAt ?: "Not started yet",
                            mono = entry.lastStartedAt != null,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        DetailCell(
                            label = "LAST START CHECK",
                            value = entry.lastCheckResult,
                            mono = false,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (entry.pidHistory.isNotEmpty()) {
                            val summary = entry.pidHistory.take(3).joinToString("  •  ") { rec ->
                                val exitSuffix = rec.exitCode?.let { " (exit $it)" } ?: ""
                                val childCount = (rec.chain.size - 1).coerceAtLeast(rec.childPids.size)
                                val childSuffix = if (childCount > 0) " [$childCount child]" else ""
                                "PID ${rec.pid ?: "?"} ${rec.status}$exitSuffix$childSuffix"
                            }
                            DetailCell(
                                label = "RECENT PID HISTORY",
                                value = summary,
                                mono = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (entry.isHardOff) {
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            color = ext.hardOffBg,
                            contentColor = ext.hardOff,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(12.dp),
                            ) {
                                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.hard_off_entry_note),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    } else if (entry.isSoftOff) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.soft_off_entry_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.softOff,
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    // Autostart checkbox with >=48dp touch row
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(enabled = !isBusy && connectionState != ConnectionState.HARD_OFF) {
                                onToggleAutostart(!entry.autostart)
                            }
                            .heightIn(min = 48.dp)
                            .padding(end = 8.dp),
                    ) {
                        Checkbox(
                            checked = entry.autostart,
                            onCheckedChange = { onToggleAutostart(it) },
                            enabled = !isBusy && connectionState != ConnectionState.HARD_OFF,
                            modifier = Modifier.testTag("autostart_checkbox_${entry.id}"),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.autostart_label),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Runs automatically when helper starts (unless hard off)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Action row: Start, Restart, Stop + Delete icon
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Button(
                            onClick = onStart,
                            enabled = canStartOrRestart,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("start_button_${entry.id}"),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_start), maxLines = 1)
                        }

                        FilledTonalButton(
                            onClick = onRestart,
                            enabled = canStartOrRestart,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("restart_button_${entry.id}"),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_restart), maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = onStop,
                            enabled = canStop,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = ext.hardOff,
                            ),
                            border = BorderStroke(1.dp, ext.hardOff.copy(alpha = if (canStop) 0.45f else 0.15f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("stop_button_${entry.id}"),
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_stop), maxLines = 1)
                        }

                        IconButton(
                            onClick = onRequestDelete,
                            enabled = !isBusy && !entry.isHardOff && connectionState != ConnectionState.HARD_OFF,
                            modifier = Modifier.testTag("delete_entry_${entry.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.cd_delete_entry),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = onOpenConsole,
                        enabled = connectionState != ConnectionState.HARD_OFF,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("console_button_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Terminal,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_console))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailCell(
    label: String,
    value: String,
    mono: Boolean,
    highlightBg: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(3.dp))
        if (highlightBg) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        } else {
            Text(
                text = value,
                style = if (mono) {
                    MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily)
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
fun ProcessChainPanel(
    nodes: List<ProcessChainNode>,
    title: String = "PROCESS CHAIN",
    modifier: Modifier = Modifier,
) {
    val ext = LocalRelayColors.current
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        Text(
            text = "$title (${nodes.size})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("process_chain_panel"),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(12.dp),
            ) {
                nodes.forEachIndexed { index, node ->
                    val branch = if (node.depth == 0) {
                        "● "
                    } else {
                        "│  ".repeat((node.depth - 1).coerceAtLeast(0)) + "└─ "
                    }
                    val (badgeText, badgeBg, badgeFg) = when {
                        node.orphaned && node.alive -> Triple("Orphan", ext.softOffBg, ext.softOff)
                        node.alive && node.depth == 0 -> Triple("Root", ext.runningBg, ext.running)
                        node.alive -> Triple(
                            "Child",
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        else -> Triple(
                            "Exited",
                            MaterialTheme.colorScheme.surface,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (node.alive) 1f else 0.65f),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = branch,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Surface(
                                color = badgeBg,
                                contentColor = badgeFg,
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = "PID ${node.pid}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = node.name,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        val metaLine = buildString {
                            if (node.ppid > 0) append("ppid ${node.ppid}")
                            if (node.cmdline.isNotBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append(node.cmdline)
                            }
                        }
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = (node.depth * 14 + 14).coerceAtMost(56).dp),
                            )
                        }
                    }
                    if (index < nodes.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                }
            }
        }
    }
}
