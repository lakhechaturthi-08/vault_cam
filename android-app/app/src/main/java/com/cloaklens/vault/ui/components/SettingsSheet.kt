package com.cloaklens.vault.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cloaklens.vault.model.AutoLockOption
import com.cloaklens.vault.model.VaultAlbum
import com.cloaklens.vault.model.VaultSettings
import com.cloaklens.vault.ui.theme.EmeraldBright
import com.cloaklens.vault.ui.theme.EmeraldContainer
import com.cloaklens.vault.ui.theme.EmeraldPrimary
import com.cloaklens.vault.ui.theme.ObsidianBg
import com.cloaklens.vault.ui.theme.ObsidianBorder
import com.cloaklens.vault.ui.theme.ObsidianSurface
import com.cloaklens.vault.ui.theme.RoseAccent
import com.cloaklens.vault.ui.theme.TextPrimary
import com.cloaklens.vault.ui.theme.TextSecondary

@Composable
fun SettingsScreen(
    settings: VaultSettings,
    albums: List<VaultAlbum>,
    biometricAvailable: Boolean,
    onSetPin: (String) -> Unit,
    onRemovePin: () -> Unit,
    onToggleBiometric: (Boolean) -> Unit,
    onChangeAutoLock: (AutoLockOption) -> Unit,
    onToggleBlockScreenshots: (Boolean) -> Unit,
    onDeleteAlbum: (String) -> Unit,
    onExportEncryptedBackup: (String) -> Unit,
    onRestoreEncryptedBackup: (String) -> Unit,
    onWipeAll: () -> Unit,
    onClose: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    var backupPassword by remember { mutableStateOf("") }
    var showBackupDialogMode by remember { mutableStateOf<String?>(null) } // "export" or "restore"
    var confirmWipe by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Text(
                text = "Vault Security & Settings",
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // PIN Lock
            SettingsCard(title = "PIN Lock (4–6 digits)") {
                Text(
                    text = if (settings.hasPin) "PIN lock is active and stored with PBKDF2-SHA256."
                    else "No PIN set. Anyone opening the app can view your vault.",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { next ->
                            if (next.length <= 6 && next.all { it.isDigit() }) {
                                pinInput = next
                            }
                        },
                        placeholder = { Text("Enter 4-6 digit PIN", color = TextSecondary, fontSize = 13.sp) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EmeraldPrimary,
                            unfocusedBorderColor = ObsidianBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Button(
                        onClick = {
                            if (pinInput.length in 4..6) {
                                onSetPin(pinInput)
                                pinInput = ""
                            }
                        },
                        enabled = pinInput.length in 4..6,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            if (settings.hasPin) "Update" else "Enable",
                            color = Color(0xFF031A12),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (settings.hasPin) {
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = onRemovePin) {
                        Text("Remove PIN Lock", color = RoseAccent, fontSize = 12.sp)
                    }
                }
            }

            // Biometric & Auto-Lock
            SettingsCard(title = "Biometrics & Auto-Lock") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Fingerprint / Face Unlock", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = when {
                                !biometricAvailable -> "No biometrics enrolled on this device"
                                !settings.hasPin -> "Set a PIN first to enable biometric unlock"
                                else -> "Unlock vault quickly with device biometrics"
                            },
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = settings.biometricEnabled,
                        onCheckedChange = onToggleBiometric,
                        enabled = biometricAvailable && settings.hasPin,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF031A12), checkedTrackColor = EmeraldPrimary)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text("Auto-Lock When Backgrounded", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AutoLockOption.entries.forEach { opt ->
                        val active = settings.autoLockOption == opt
                        Text(
                            text = opt.label,
                            color = if (active) EmeraldBright else TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) EmeraldContainer else ObsidianBg)
                                .border(1.dp, if (active) EmeraldPrimary else ObsidianBorder, RoundedCornerShape(10.dp))
                                .clickable { onChangeAutoLock(opt) }
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Block Screenshots & Recents Preview", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("Hides vault content in Android Recent Apps switcher (FLAG_SECURE)", color = TextSecondary, fontSize = 12.sp)
                    }
                    Switch(
                        checked = settings.blockScreenshots,
                        onCheckedChange = onToggleBlockScreenshots,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF031A12), checkedTrackColor = EmeraldPrimary)
                    )
                }
            }

            // Albums manager
            if (albums.isNotEmpty()) {
                SettingsCard(title = "Manage Albums") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        albums.forEach { album ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ObsidianBg)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Folder, null, tint = EmeraldPrimary, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(album.name, color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                IconButton(onClick = { onDeleteAlbum(album.id) }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete album", tint = RoseAccent, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Encrypted Backup
            SettingsCard(title = "Encrypted Vault Backup (.cloak)") {
                Text(
                    "Export or restore an AES-256 password-encrypted backup file so you can move your private vault safely between devices.",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            backupPassword = ""
                            showBackupDialogMode = "export"
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Export Backup", color = TextPrimary, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            backupPassword = ""
                            showBackupDialogMode = "restore"
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Restore Backup", color = TextPrimary, fontSize = 12.sp)
                    }
                }
            }

            // Wipe Zone
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(RoseAccent.copy(alpha = 0.08f))
                    .border(1.dp, RoseAccent.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Wipe Entire Vault", color = RoseAccent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("Permanently erase all encrypted photos, videos, and albums.", color = TextSecondary, fontSize = 12.sp)
                    }
                    Button(
                        onClick = { confirmWipe = true },
                        colors = ButtonDefaults.buttonColors(containerColor = RoseAccent),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Wipe", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showBackupDialogMode != null) {
        val isExport = showBackupDialogMode == "export"
        AlertDialog(
            onDismissRequest = { showBackupDialogMode = null },
            containerColor = ObsidianSurface,
            title = {
                Text(
                    if (isExport) "Set Backup Password" else "Enter Backup Password",
                    color = TextPrimary
                )
            },
            text = {
                OutlinedTextField(
                    value = backupPassword,
                    onValueChange = { backupPassword = it },
                    placeholder = { Text("Minimum 4 characters", color = TextSecondary) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldPrimary,
                        unfocusedBorderColor = ObsidianBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = backupPassword.length >= 4,
                    onClick = {
                        val pwd = backupPassword
                        showBackupDialogMode = null
                        if (isExport) onExportEncryptedBackup(pwd) else onRestoreEncryptedBackup(pwd)
                    }
                ) {
                    Text(if (isExport) "Choose File" else "Select Backup", color = EmeraldPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBackupDialogMode = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = ObsidianSurface,
            title = { Text("Wipe All Vault Media?", color = TextPrimary) },
            text = { Text("This permanently deletes every photo, video, and album inside CloakLens. This cannot be undone.", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmWipe = false
                    onWipeAll()
                }) {
                    Text("Wipe Everything", color = RoseAccent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ObsidianSurface)
            .border(1.dp, ObsidianBorder, RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Text(title, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(modifier = Modifier.height(8.dp))
        content()
    }
}
