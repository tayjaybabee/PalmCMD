package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.ui.theme.LocalRelayColors

const val LOCAL_NETWORK_MIN_SDK = 37

fun hasLocalNetworkPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < LOCAL_NETWORK_MIN_SDK) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_LOCAL_NETWORK,
    ) == PackageManager.PERMISSION_GRANTED
}

fun openAppPermissionSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

class LocalNetworkPermissionController(
    val isGranted: Boolean,
    val isRequiredOnDevice: Boolean,
    val requestPermission: () -> Unit,
    val openSettings: () -> Unit,
)

@Composable
fun rememberLocalNetworkPermissionController(
    onGranted: () -> Unit,
): LocalNetworkPermissionController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val required = Build.VERSION.SDK_INT >= LOCAL_NETWORK_MIN_SDK
    var isGranted by remember { mutableStateOf(hasLocalNetworkPermission(context)) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        isGranted = granted || hasLocalNetworkPermission(context)
        if (isGranted) {
            onGranted()
        }
    }

    // Re-check when returning from system Settings
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowGranted = hasLocalNetworkPermission(context)
                if (nowGranted && !isGranted) {
                    isGranted = true
                    onGranted()
                } else {
                    isGranted = nowGranted
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return remember(isGranted, required) {
        LocalNetworkPermissionController(
            isGranted = isGranted,
            isRequiredOnDevice = required,
            requestPermission = {
                if (required && !hasLocalNetworkPermission(context)) {
                    launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                } else {
                    onGranted()
                }
            },
            openSettings = { openAppPermissionSettings(context) },
        )
    }
}

@Composable
fun LocalNetworkPermissionCard(
    onAllowClick: () -> Unit,
    onOpenSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalRelayColors.current
    Surface(
        shape = MaterialTheme.shapes.large,
        color = ext.softOffBg,
        border = BorderStroke(1.dp, ext.softOff.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("local_network_permission_card"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WifiFind,
                    contentDescription = null,
                    tint = ext.softOff,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.local_network_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.local_network_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = onAllowClick,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("allow_local_network_button"),
                ) {
                    Text(stringResource(R.string.action_allow_local_network))
                }
                OutlinedButton(
                    onClick = onOpenSettingsClick,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("open_permission_settings_button"),
                ) {
                    Spacer(Modifier.width(2.dp))
                    Text(stringResource(R.string.action_open_settings))
                }
            }
        }
    }
}
