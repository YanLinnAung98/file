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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val appAccentOptions = linkedMapOf(
    "Ocean Blue" to Color(0xFF2457D6),
    "Royal Purple" to Color(0xFF7654C8),
    "Emerald" to Color(0xFF12734D),
    "Teal" to Color(0xFF0B7A6E),
    "Sunset Orange" to Color(0xFFC2571B),
    "Rose" to Color(0xFFBE3A63),
    "Slate" to Color(0xFF52647D)
)

internal fun appAccentColor(name: String): Color = appAccentOptions[name] ?: appAccentOptions.getValue("Ocean Blue")

@OptIn(ExperimentalMaterial3Api::class)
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
            Text("Personalize your workspace • စိတ်ကြိုက်ပြင်ဆင်ရန်", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Control the appearance and everyday file browsing experience.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsSection(title = "Appearance • အသွင်အပြင်", icon = Icons.Default.Palette) {
            Text("Theme • အသွင်အပြင်", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("Follow your device or choose a fixed appearance.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("System", "Light", "Dark").forEach { option ->
                    FilterChip(
                        modifier = Modifier.weight(1f),
                        selected = themeMode == option,
                        onClick = { onThemeModeChange(option) },
                        label = { Text(option, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
            Text("Accent color • အရောင်", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("Changes the app bar and primary action colors.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                appAccentOptions.entries.toList().chunked(4).forEach { rowOptions ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowOptions.forEach { (name, color) ->
                            val selected = accentName == name
                            val swatchScale by animateFloatAsState(if (selected) 1f else 0.88f, animationSpec = tween(180), label = "accent-swatch-scale")
                            Column(
                                Modifier.weight(1f).clickable { onAccentChange(name) }.padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    Modifier.size(40.dp).graphicsLayer { scaleX = swatchScale; scaleY = swatchScale }.background(color, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (selected) Icon(Icons.Default.Check, null, tint = if (color.luminance() > 0.25f) Color(0xFF172033) else Color.White, modifier = Modifier.size(20.dp))
                                }
                                Text(name, style = MaterialTheme.typography.labelSmall, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, textAlign = TextAlign.Center, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                        repeat(4 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        SettingsSection(title = "File browsing • ဖိုင်ကြည့်ရှုမှု", icon = Icons.Default.FolderOpen) {
            SettingsSwitchRow(
                title = "Default grid view • ကွက်ပုံစံ",
                description = "Show files as icon tiles instead of a list.",
                checked = gridMode,
                onCheckedChange = onGridModeChange,
                icon = Icons.Default.GridView
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSwitchRow(
                title = "Video thumbnails • ဗီဒီယို ပုံငယ်",
                description = "Display thumbnail previews where available.",
                checked = showThumbnails,
                onCheckedChange = onThumbnailsChange,
                icon = Icons.Default.Movie
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSwitchRow(
                title = "Show hidden and system files • ဖုံးထားသော file များ",
                description = "Include hidden entries while browsing folders.",
                checked = showHiddenFiles,
                onCheckedChange = onShowHiddenFilesChange,
                icon = Icons.Default.Visibility
            )
        }

        CopyVerifyModeSection()

        SettingsSection(title = "Safety • လုံခြုံရေး", icon = Icons.Default.Security) {
            SettingsSwitchRow(
                title = "Confirm before deleting • ဖျက်ခင် အတည်ပြုရန်",
                description = "Ask for confirmation before files are deleted. Phone files go to the Recycle Bin; USB/SD deletes are permanent.",
                checked = confirmBeforeDelete,
                onCheckedChange = onConfirmBeforeDeleteChange,
                icon = Icons.Default.DeleteOutline
            )
            if (!confirmBeforeDelete) {
                Text(
                    "Warning: confirmation is OFF: deletes happen immediately with no warning. " +
                        "USB/SD (stick) deletes are PERMANENT and never enter the Recycle Bin — " +
                        "they cannot be undone. • အတည်ပြုမှု ပိတ်ထားသည် — Stick က ဖျက်တာတွေ အပြီးဖျက်ပြီး ပြန်ယူ၍ မရပါ။",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        RecycleBinSettingsSection()

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.OfflineBolt, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Private and offline • ကိုယ်ပိုင်၊ အင်တာနက်မလို", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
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
    Card(
        Modifier.animateContentSize(tween(220)),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                    Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(7.dp).size(19.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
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
    Row(
        Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * Copy verify mode toggle. Self-contained on purpose: it reads/writes the
 * same "file_manager_settings" preference the transfer worker reads per job,
 * so no new AppSettingsScreen parameters are needed. Default is verified.
 */
@Composable
private fun CopyVerifyModeSection() {
    val context = LocalContext.current
    var copyMode by remember {
        mutableStateOf(
            context.getSharedPreferences(
                DurableTransferWorker.SETTINGS_PREFS, android.content.Context.MODE_PRIVATE
            ).getString(
                DurableTransferWorker.KEY_COPY_VERIFY_MODE,
                DurableTransferWorker.COPY_MODE_VERIFIED
            ) ?: DurableTransferWorker.COPY_MODE_VERIFIED
        )
    }
    fun select(mode: String) {
        copyMode = mode
        context.getSharedPreferences(
            DurableTransferWorker.SETTINGS_PREFS, android.content.Context.MODE_PRIVATE
        ).edit().putString(DurableTransferWorker.KEY_COPY_VERIFY_MODE, mode).apply()
    }

    SettingsSection(title = "Copy speed / ကူးယူမှု", icon = Icons.Default.Speed) {
        CopyModeRow(
            title = "Verified copy (SHA-256 စစ်ပြီး)",
            description = "Safest (default). Destination is read back and SHA-256-checked, so silent USB corruption is caught — but every file is read twice. " +
                "အလုံခြုံဆုံး (default) — SHA-256 တိုက်စစ်သော်လည်း နှစ်ခါဖတ်ရလို့ ပိုနှေးသည်။",
            selected = copyMode != DurableTransferWorker.COPY_MODE_FAST,
            onClick = { select(DurableTransferWorker.COPY_MODE_VERIFIED) }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        CopyModeRow(
            title = "Fast copy (အမြန်)",
            description = "Faster for large USB videos: only the copied size is checked, no read-back, so silent corruption would not be detected. Move/cut always stays verified. " +
                "အမြန်ကူးယူမှု — အရွယ်အစားသာ စစ်သည်။ Move/cut တွင် verified ကိုသာ အမြဲသုံးသည်။",
            selected = copyMode == DurableTransferWorker.COPY_MODE_FAST,
            onClick = { select(DurableTransferWorker.COPY_MODE_FAST) }
        )
        Text(
            "Applies to copy jobs that have not started yet. If a destination file already exists, " +
                "you choose at paste time whether to skip it or replace it — nothing is overwritten " +
                "without that choice. • နာမည်တူ ရှိရင် paste လုပ်ချိန်မှာ ကျော်မလား အစားထိုးမလား ရွေးရသည်။",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CopyModeRow(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Recycle Bin auto-delete. Self-contained: reads/writes the same preference
 * RecycleBin.autoCleanup() checks on app start and bin open. Default OFF —
 * nothing is ever auto-deleted unless the user explicitly picks a period.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecycleBinSettingsSection() {
    val context = LocalContext.current
    var autoDays by remember { mutableStateOf(RecycleBin.autoDeleteDays(context)) }
    fun select(days: Int) {
        autoDays = days
        RecycleBin.setAutoDeleteDays(context, days)
    }

    SettingsSection(title = "Recycle Bin • အမှိုက်ပုံး", icon = Icons.Default.Delete) {
        Text(
            "Deleted phone files wait in the Recycle Bin so you can restore them. " +
                "USB/SD deletes are permanent and never enter the bin. " +
                "ဖုန်းထဲက ဖျက်တာတွေ Bin ထဲမှာ ပြန်ယူလို့ရသည်။ Stick က ဖျက်တာကတော့ အပြီးဖျက်သည်။",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "Auto-delete bin items after • အလိုအလျောက် ဖျက်ရန်",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Off", 7 to "7 days", 30 to "30 days", 90 to "90 days").forEach { (days, label) ->
                FilterChip(
                    modifier = Modifier.weight(1f),
                    selected = autoDays == days,
                    onClick = { select(days) },
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }
        Text(
            if (autoDays > 0) {
                "Items older than $autoDays days will be permanently deleted when the app or bin opens."
            } else {
                "Off (default): bin items stay until you delete them yourself."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
