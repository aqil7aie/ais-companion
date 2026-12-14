package app.ais.local.companion.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ais.local.companion.ManagedAccountVault
import app.ais.local.companion.ui.CompanionUiSnapshot
import app.ais.local.companion.ui.accountStateUi
import app.ais.local.companion.ui.components.*
import app.ais.local.companion.ui.theme.MineralColors
import app.ais.local.companion.ui.theme.MineralMetrics

@Composable
fun AccountsScreen(
    ui: CompanionUiSnapshot,
    onOpenAiStudio: () -> Unit,
    onPickSessionFile: (addAsNew: Boolean, displayName: String) -> Unit,
    onOpenSecurePasteDialog: (hasExisting: Boolean) -> Unit,
    onSwitchAccount: (accountId: String, forceCancel: Boolean) -> Unit,
    onVerifyAccount: (accountId: String, isActive: Boolean) -> Unit,
    onRenameAccount: (accountId: String, newName: String) -> Unit,
    onClearCache: (accountId: String) -> Unit,
    onDeleteAccount: (accountId: String) -> Unit,
    onClearAllAccounts: () -> Unit,
) {
    var showFileImportMode by remember { mutableStateOf(false) }
    var fileModeAddNew by remember { mutableStateOf(true) }
    var fileDisplayName by remember { mutableStateOf("") }

    var renameTarget by remember { mutableStateOf<ManagedAccountVault.AccountRecord?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ManagedAccountVault.AccountRecord?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MineralMetrics.OuterPadding)
            .padding(bottom = 28.dp),
    ) {
        MonolithEditorialHeader(
            index = "02",
            sectionName = "Account branches",
            subTag = "KEYSTORE AES-GCM",
            title = "On-device credential management",
            subtitle = "Supports importing a Google AI Studio session JSON, cookies.txt, or a single-line Cookie header (up to 256 KiB).",
            symbol = BionicSymbolId.Accounts,
            gleamKey = ui.gleamKey,
        )

        Spacer(Modifier.height(14.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CeramicButton(
                text = "Import session file",
                onClick = {
                    if (ui.accounts.isEmpty()) {
                        onPickSessionFile(true, "")
                    } else {
                        fileModeAddNew = true
                        fileDisplayName = ""
                        showFileImportMode = true
                    }
                },
                style = CeramicButtonStyle.PRIMARY,
                modifier = Modifier.weight(1f),
            )
            CeramicButton(
                text = "Enter Cookie",
                onClick = { onOpenSecurePasteDialog(ui.accounts.isNotEmpty()) },
                style = CeramicButtonStyle.SECONDARY,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(10.dp))

        CeramicButton(
            text = "Open Google AI Studio in browser",
            onClick = onOpenAiStudio,
            style = CeramicButtonStyle.GHOST,
            modifier = Modifier.fillMaxWidth(),
        )

        if (ui.indexUnreadable) {
            Spacer(Modifier.height(12.dp))
            EngravedBanner(
                text = "On-device account index error; encrypted credentials were kept. Use “Clear all on-device accounts” below to reset, then import again.",
                tone = StatusTone.ERROR,
            )
        }

        MonolithSectionHeader(code = "02.A", title = "Saved accounts (${ui.accounts.size})")

        if (ui.accounts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MineralMetrics.RadiusMd))
                    .border(1.dp, MineralColors.Etched, RoundedCornerShape(MineralMetrics.RadiusMd))
                    .background(MineralColors.Charcoal850)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No account imported yet", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MineralColors.Bone100)
                    Text(
                        "Credentials are encrypted on this device only, never uploaded or written into diagnostic reports.",
                        fontSize = 12.5.sp,
                        color = MineralColors.Ash400,
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MineralColors.Etched, RoundedCornerShape(MineralMetrics.RadiusSm)),
            ) {
                ui.accounts.forEachIndexed { idx, acct ->
                    if (idx > 0) HorizontalDivider(thickness = 1.dp, color = MineralColors.Groove)
                    val liveState = if (acct.active) ui.activeAccountState else acct.state
                    val liveModels = if (acct.active) ui.activeAccountModels else acct.modelCount
                    val (stLabel, stTone) = accountStateUi(liveState)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (acct.active) MineralColors.BrandSurface else MineralColors.Charcoal850),
                    ) {
                        if (acct.active) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .heightIn(min = 112.dp)
                                    .background(MineralColors.MistViolet300),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = acct.displayName,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MineralColors.Bone100,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusDiamondBadge(label = stLabel, tone = stTone)
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (acct.active) TechnicalTag("Active now", brand = true)
                                TechnicalTag("Models $liveModels")
                                if (acct.deviceBound) TechnicalTag("Device-bound ~2h", warn = true)
                            }

                            Text(
                                text = "ID ${acct.id}${if (acct.lastError.isNotBlank()) " · Error: ${acct.lastError}" else ""}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = if (acct.lastError.isNotBlank()) MineralColors.StatusErrorText else MineralColors.Ash400,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (!acct.active) {
                                    CeramicButton(
                                        text = "Set active",
                                        onClick = { onSwitchAccount(acct.id, false) },
                                        style = CeramicButtonStyle.PRIMARY,
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                CeramicButton(
                                    text = if (acct.active) "Verify / refresh" else "Verify",
                                    onClick = { onVerifyAccount(acct.id, acct.active) },
                                    enabled = ui.isRunningLike,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )
                                CeramicButton(
                                    text = "Rename",
                                    onClick = {
                                        renameTarget = acct
                                        renameText = acct.displayName
                                    },
                                    style = CeramicButtonStyle.GHOST,
                                    compact = true,
                                )
                                CeramicButton(
                                    text = "Delete",
                                    onClick = { deleteTarget = acct },
                                    style = CeramicButtonStyle.DANGER,
                                    compact = true,
                                )
                            }

                            if (acct.active && ui.isRunningLike) {
                                CeramicButton(
                                    text = "Clear current account session cache",
                                    onClick = { onClearCache(acct.id) },
                                    style = CeramicButtonStyle.GHOST,
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            CeramicButton(
                text = "Sign out and clear all on-device accounts",
                onClick = { showClearAllConfirm = true },
                style = CeramicButtonStyle.DANGER,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showFileImportMode) {
        AlertDialog(
            onDismissRequest = { showFileImportMode = false },
            containerColor = MineralColors.Charcoal850,
            titleContentColor = MineralColors.Bone100,
            textContentColor = MineralColors.Bone200,
            title = { Text("Import session file") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SegmentedMineralBar(
                        options = listOf(true to "Add new account", false to "Update current account"),
                        selected = fileModeAddNew,
                        onSelect = { fileModeAddNew = it },
                    )
                    if (fileModeAddNew) {
                        MineralTextField(
                            value = fileDisplayName,
                            onValueChange = { fileDisplayName = it.take(64) },
                            label = "Account name (optional)",
                            placeholder = "Leave blank for auto-numbering",
                        )
                    }
                }
            },
            dismissButton = {
                CeramicButton(text = "Cancel", onClick = { showFileImportMode = false }, style = CeramicButtonStyle.GHOST, compact = true)
            },
            confirmButton = {
                CeramicButton(
                    text = "Choose file",
                    onClick = {
                        showFileImportMode = false
                        onPickSessionFile(fileModeAddNew, fileDisplayName.trim())
                    },
                    style = CeramicButtonStyle.PRIMARY,
                    compact = true,
                )
            },
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = MineralColors.Charcoal850,
            titleContentColor = MineralColors.Bone100,
            textContentColor = MineralColors.Bone200,
            title = { Text("Rename account") },
            text = {
                MineralTextField(
                    value = renameText,
                    onValueChange = { renameText = it.take(64) },
                    label = "New name",
                )
            },
            dismissButton = {
                CeramicButton(text = "Cancel", onClick = { renameTarget = null }, style = CeramicButtonStyle.GHOST, compact = true)
            },
            confirmButton = {
                CeramicButton(
                    text = "Save",
                    onClick = {
                        val trimmed = renameText.trim()
                        if (trimmed.isNotEmpty()) onRenameAccount(target.id, trimmed)
                        renameTarget = null
                    },
                    style = CeramicButtonStyle.PRIMARY,
                    enabled = renameText.trim().isNotEmpty(),
                    compact = true,
                )
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = MineralColors.Charcoal850,
            titleContentColor = MineralColors.Bone100,
            textContentColor = MineralColors.Bone200,
            title = { Text("Delete account “${target.displayName}”?") },
            text = { Text("This account Keystore-encrypted credentials on this device will be deleted. If it is the active account, another saved account becomes active automatically.") },
            dismissButton = {
                CeramicButton(text = "Cancel", onClick = { deleteTarget = null }, style = CeramicButtonStyle.GHOST, compact = true)
            },
            confirmButton = {
                CeramicButton(
                    text = "Confirm delete",
                    onClick = {
                        val id = target.id
                        deleteTarget = null
                        onDeleteAccount(id)
                    },
                    style = CeramicButtonStyle.DANGER,
                    compact = true,
                )
            },
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            containerColor = MineralColors.Charcoal850,
            titleContentColor = MineralColors.Bone100,
            textContentColor = MineralColors.Bone200,
            title = { Text("Sign out and clear all on-device accounts?") },
            text = { Text("The original import file stays under your control. All on-device encrypted credentials and runtime cache will be removed.") },
            dismissButton = {
                CeramicButton(text = "Cancel", onClick = { showClearAllConfirm = false }, style = CeramicButtonStyle.GHOST, compact = true)
            },
            confirmButton = {
                CeramicButton(
                    text = "Confirm clear all",
                    onClick = {
                        showClearAllConfirm = false
                        onClearAllAccounts()
                    },
                    style = CeramicButtonStyle.DANGER,
                    compact = true,
                )
            },
        )
    }
}
