package com.example.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ShellOptionDto
import com.example.data.model.isAllowedScriptExtension
import com.example.ui.theme.JetBrainsMonoFamily

private fun readPickedFile(context: Context, uri: Uri): Triple<String, String?, String?> {
    var displayName = "script.py"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) displayName = cursor.getString(idx) ?: displayName
        }
    }
    if (!isAllowedScriptExtension(displayName)) {
        return Triple(
            displayName,
            null,
            "Rejected \"$displayName\". Allowed script types: .py, .sh, .bash, .zsh, .fish, .ps1, .bat, .cmd.",
        )
    }
    val content = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val bytes = stream.readBytes()
            if (bytes.size > 512 * 1024) {
                return Triple(displayName, null, "Script exceeds the 512 KB v1 upload limit.")
            }
            bytes.toString(Charsets.UTF_8)
        }
    }.getOrNull()
    return if (content != null) {
        Triple(displayName, content, null)
    } else {
        Triple(displayName, null, "Could not read selected file.")
    }
}

@Composable
fun AddScriptDialog(
    isSubmitting: Boolean,
    serverError: String?,
    onDismiss: () -> Unit,
    onClearError: () -> Unit,
    onSubmit: (name: String, filename: String, content: String, autostart: Boolean) -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var filename by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var autostart by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            onClearError()
            val (pickedName, pickedContent, err) = readPickedFile(context, uri)
            if (err != null) {
                localError = err
                filename = ""
                content = ""
            } else {
                localError = null
                filename = pickedName
                content = pickedContent.orEmpty()
                if (name.isBlank()) {
                    name = pickedName.substringBeforeLast(".")
                        .replace('_', ' ')
                        .replace('-', ' ')
                        .replaceFirstChar { it.uppercase() }
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        icon = { Icon(Icons.Rounded.Code, contentDescription = null) },
        title = { Text("Upload script") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "Supported cross-platform scripts: .py, .ps1, .sh, .bash, .zsh, .fish, .bat, .cmd.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !isSubmitting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("pick_script_file_button"),
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (filename.isBlank()) "Choose script file" else filename)
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; onClearError() },
                    label = { Text("Entry name") },
                    placeholder = { Text("e.g. Heartbeat worker") },
                    singleLine = true,
                    enabled = !isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("script_name_input"),
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable(enabled = !isSubmitting) { autostart = !autostart }
                        .heightIn(min = 48.dp),
                ) {
                    Checkbox(
                        checked = autostart,
                        onCheckedChange = { autostart = it },
                        enabled = !isSubmitting,
                    )
                    Text(
                        text = stringResource(R.string.autostart_label),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                val err = localError ?: serverError
                if (err != null) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(name, filename, content, autostart) },
                enabled = !isSubmitting,
                modifier = Modifier.testTag("submit_script_button"),
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text("Upload")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
fun AddCommandDialog(
    availableShells: List<ShellOptionDto>,
    isSubmitting: Boolean,
    serverError: String?,
    onDismiss: () -> Unit,
    onClearError: () -> Unit,
    onSubmit: (name: String, commandText: String, shell: String, autostart: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var commandText by remember { mutableStateOf("") }
    var selectedShell by remember { mutableStateOf("auto") }
    var autostart by remember { mutableStateOf(false) }

    val shellOptions = remember(availableShells) {
        if (availableShells.isNotEmpty()) {
            availableShells
        } else {
            listOf(
                ShellOptionDto("auto", "Auto (OS default)"),
                ShellOptionDto("pwsh", "PowerShell (pwsh)"),
                ShellOptionDto("powershell", "Windows PowerShell"),
                ShellOptionDto("cmd", "CMD"),
                ShellOptionDto("bash", "Bash"),
                ShellOptionDto("sh", "POSIX sh"),
            )
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        icon = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
        title = { Text("New command") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; onClearError() },
                    label = { Text("Entry name") },
                    placeholder = { Text("e.g. Local file server") },
                    singleLine = true,
                    enabled = !isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("command_name_input"),
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Shell",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        shellOptions.forEach { opt ->
                            FilterChip(
                                selected = selectedShell == opt.id,
                                onClick = { selectedShell = opt.id },
                                enabled = !isSubmitting,
                                label = { Text(opt.label) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("shell_chip_${opt.id}"),
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = commandText,
                    onValueChange = { commandText = it; onClearError() },
                    label = { Text("Shell command") },
                    placeholder = { Text("python3 -m http.server 8080 or Get-Process") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    minLines = 2,
                    maxLines = 4,
                    enabled = !isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("command_text_input"),
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable(enabled = !isSubmitting) { autostart = !autostart }
                        .heightIn(min = 48.dp),
                ) {
                    Checkbox(
                        checked = autostart,
                        onCheckedChange = { autostart = it },
                        enabled = !isSubmitting,
                    )
                    Text(
                        text = stringResource(R.string.autostart_label),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                if (serverError != null) {
                    Text(
                        text = serverError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(name, commandText, selectedShell, autostart) },
                enabled = !isSubmitting,
                modifier = Modifier.testTag("submit_command_button"),
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupGuideSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(
                text = "Setup guide & API",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = "Relay uses the target computer as the single authority (Rule One). Use LAN or Tailscale only.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider()

            GuideStep(
                title = "1. Start the helper on Linux or Windows",
                body = "Run the included Python 3 helper (no pip installs required). Works with PowerShell, CMD, Bash, sh, zsh, fish, and Python:",
                code = "python3 helper/helper.py   # or: py helper\\helper.py",
            )
            GuideStep(
                title = "2. Open the local authority console",
                body = "On that same computer, open http://127.0.0.1:8765 to view each network interface's pairing address (Wi-Fi, Ethernet, Tailscale), pairing token, Tracked PIDs, Output Console, and Hard Off controls.",
            )
            GuideStep(
                title = "3. Pair this phone",
                body = "Open Target computer settings, add your LAN address first and Tailscale address second, paste the pairing token, then tap Save & Connect.",
            )
            GuideStep(
                title = "4. Rule One authority",
                body = "• Computer off = Hard Off (phone cannot turn it back on)\n• Phone off = Soft Off (phone can turn it back on)\n• Kill Connection pauses the watchdog and phone link without killing running processes.",
            )

            HorizontalDivider()

            Text("Core API endpoints", style = MaterialTheme.typography.titleMedium)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = buildString {
                        appendLine("GET    /api/v1/health")
                        appendLine("GET    /api/v1/status")
                        appendLine("POST   /api/v1/connection/kill")
                        appendLine("POST   /api/v1/connection/reconnect")
                        appendLine("POST   /api/v1/scripts/upload")
                        appendLine("POST   /api/v1/commands")
                        appendLine("POST   /api/v1/entries/{id}/start")
                        appendLine("POST   /api/v1/entries/{id}/restart")
                        appendLine("POST   /api/v1/entries/{id}/stop")
                        appendLine("GET    /api/v1/entries/{id}/output")
                        appendLine("POST   /api/v1/entries/{id}/output/clear")
                        appendLine("POST   /api/v1/entries/{id}/autostart")
                        append("DELETE /api/v1/entries/{id}")
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Text(
                text = "Future v2 roadmap: multiple saved computers and Stop All command.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GuideStep(
    title: String,
    body: String,
    code: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (code != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = code,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}
