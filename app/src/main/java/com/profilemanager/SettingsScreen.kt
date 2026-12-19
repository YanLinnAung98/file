package com.profilemanager

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val appAccentOptions = linkedMapOf(
    "Ocean Blue" to Color(0xFF2457D6),
    "Royal Purple" to Color(0xFF7654C8),
    "Emerald" to Color(0xFF16865B),
    "Teal" to Color(0xFF0F9D91),
    "Sunset Orange" to Color(0xFFE47732),
    "Rose" to Color(0xFFD64F78),
    "Slate" to Color(0xFF52647D)
)

internal fun appAccentColor(name: String): Color = appAccentOptions[name] ?: appAccentOptions.getValue("Ocean Blue")

@Composable
internal fun AppSettingsScreen(
    modifier: Modifier = Modifier,
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    accentName: String,
    onAccentChange: (String) -> Unit,
    gridMode: Boolean,
    onGridModeChange: (Boolean) -> Unit,
    showThumbnails: Boolean,
    onThumbnailsChange: (Boolean) -> Unit,
    showHiddenFiles: Boolean,
    onShowHiddenFilesChange: (Boolean) -> Unit,
    confirmBeforeDelete: Boolean,
    onConfirmBeforeDeleteChange: (Boolean) -> Unit
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Personalize your workspace", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Control the appearance and everyday file browsing experience.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsSection(title = "Appearance", icon = Icons.Default.Palette) {
            Text("Theme", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("Follow your device or choose a fixed appearance.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("System", "Light", "Dark").forEach { option ->
                    FilterChip(
                        selected = themeMode == option,
                        onClick = { onThemeModeChange(option) },
                        label = { Text(option) },
                        leadingIcon = {
                            Icon(
                                when (option) {
                                    "Light" -> Icons.Default.LightMode
                                    "Dark" -> Icons.Default.DarkMode
                                    else -> Icons.Default.BrightnessAuto
                                }, null, modifier = Modifier.size(17.dp)
                            )
                        }
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("Accent color", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("Changes the app bar and primary action colors.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                appAccentOptions.entries.toList().chunked(4).forEach { rowOptions ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowOptions.forEach { (name, color) ->
                            val selected = accentName == name
                            val swatchScale by animateFloatAsState(if (selected) 1f else 0.88f, animationSpec = tween(180), label = "accent-swatch-scale")
                            Column(
                                Modifier.weight(1f).clickable { onAccentChange(name) }.padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    Modifier.size(34.dp).graphicsLayer { scaleX = swatchScale; scaleY = swatchScale }.background(color, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (selected) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(19.dp))
                                }
                                Text(name, style = MaterialTheme.typography.labelSmall, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        repeat(4 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        SettingsSection(title = "File browsing", icon = Icons.Default.FolderOpen) {
            SettingsSwitchRow(
                title = "Default grid view",
                description = "Show files as icon tiles instead of a list.",
                checked = gridMode,
                onCheckedChange = onGridModeChange,
                icon = Icons.Default.GridView
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSwitchRow(
                title = "Video thumbnails",
                description = "Display thumbnail previews where available.",
                checked = showThumbnails,
                onCheckedChange = onThumbnailsChange,
                icon = Icons.Default.Movie
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSwitchRow(
                title = "Show hidden and system files",
                description = "Include hidden entries while browsing folders.",
                checked = showHiddenFiles,
                onCheckedChange = onShowHiddenFilesChange,
                icon = Icons.Default.Visibility
            )
        }

        SettingsSection(title = "Safety", icon = Icons.Default.Security) {
            SettingsSwitchRow(
                title = "Confirm before deleting",
                description = "Ask before moving selected files to deletion.",
                checked = confirmBeforeDelete,
                onCheckedChange = onConfirmBeforeDeleteChange,
                icon = Icons.Default.DeleteOutline
            )
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.OfflineBolt, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Private and offline", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("Appearance and browsing preferences are stored on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingsSection(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(Modifier.animateContentSize(tween(220)), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
