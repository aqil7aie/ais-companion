package app.ais.local.companion.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ais.local.companion.ui.*
import app.ais.local.companion.ui.components.*
import app.ais.local.companion.ui.theme.MineralColors
import app.ais.local.companion.ui.theme.MineralMetrics
import java.text.DateFormat
import java.util.Date

@Composable
fun OverviewScreen(
    ui: CompanionUiSnapshot,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onRecoverService: () -> Unit,
    onCopyEndpoint: () -> Unit,
    onCopyPairingKey: () -> Unit,
    onFetchPairingKey: ((String?) -> Unit) -> Unit,
    onForgetPairing: () -> Unit,
    onCancelActive: () -> Unit,
    onSignInOffline: () -> Unit,
    onClearOffline: () -> Unit,
    onNavigate: (MobileTab) -> Unit,
) {
    val (stateLabel, stateTone) = serviceStateUi(ui.serviceState)
    val (acctLabel, _) = accountStateUi(ui.activeAccountState)
    val activeAcct = ui.accounts.firstOrNull { it.active } ?: ui.accounts.firstOrNull()

    var revealKey by remember { mutableStateOf(false) }
    var secretText by remember { mutableStateOf("") }
    var showForgetConfirm by remember { mutableStateOf(false) }
    var offlineExpanded by remember { mutableStateOf(false) }
    var showClearOfflineConfirm by remember { mutableStateOf(false) }

    val nodeColor = when (stateTone) {
        StatusTone.OK -> MineralColors.StatusOkText
        StatusTone.WARN -> MineralColors.StatusWarnText
        StatusTone.ERROR -> MineralColors.StatusErrorText
        else -> MineralColors.StatusIdleText
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MineralMetrics.OuterPadding)
            .padding(bottom = 28.dp),
    ) {
        MonolithEditorialHeader(
            index = "01",
            sectionName = "Root hub",
            subTag = "v${ui.versionName}",
            title = "On-device relay hub",
            subtitle = "OpenAI-compatible endpoint on 127.0.0.1 loopback; credentials protected by hardware-backed Android Keystore encryption.",
            symbol = BionicSymbolId.Overview,
            gleamKey = ui.gleamKey,
            nodeAccent = nodeColor,
        )

        Spacer(Modifier.height(16.dp))

        // Primary Tactile Control Bench
        val benchShape = RoundedCornerShape(MineralMetrics.RadiusMd)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(benchShape)
                .background(MineralColors.Ceramic800)
                .border(1.dp, MineralColors.Etched, benchShape)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                StatusDiamondBadge(label = stateLabel, tone = stateTone)
                Text(
                    text = if (ui.isRunningLike) "Port ${ui.listenPort}" else ui.runtimeLabel,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MineralColors.Ash400,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Text(
                text = ui.serviceMessage.ifBlank { stateLabel },
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = MineralColors.Bone100,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!ui.isRunningLike) {
                    CeramicButton(
                        text = if (ui.serviceState == "starting") "Starting…" else "Start service",
                        onClick = onStartService,
                        style = CeramicButtonStyle.PRIMARY,
                        enabled = !ui.isBusyTransition,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    CeramicButton(
                        text = if (ui.serviceState == "stopping") "Stopping…" else "Stop service",
                        onClick = onStopService,
                        style = CeramicButtonStyle.SECONDARY,
                        enabled = !ui.isBusyTransition,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (ui.serviceState == "network_recovering" || ui.serviceState == "runtime_recovering" || ui.serviceState == "fatal_error") {
                    CeramicButton(
                        text = "Recover now",
                        onClick = onRecoverService,
                        style = CeramicButtonStyle.GHOST,
                    )
                } else if (ui.serviceState == "reauth_required") {
                    CeramicButton(
                        text = "Re-import credentials",
                        onClick = { onNavigate(MobileTab.Accounts) },
                        style = CeramicButtonStyle.PRIMARY,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // 2x2 Engraved Telemetry Grid
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MineralColors.Groove, RoundedCornerShape(MineralMetrics.RadiusMd))
                .clip(RoundedCornerShape(MineralMetrics.RadiusMd))
                .background(MineralColors.Charcoal850),
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                MetricCell(
                    label = "Active account",
                    value = activeAcct?.displayName ?: "Not imported",
                    sub = "$acctLabel · ${ui.activeAccountModels} models",
                    monoValue = false,
                    modifier = Modifier.weight(1f),
                )
                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MineralColors.Groove))
                MetricCell(
                    label = "Egress environment",
                    value = ui.envTimezone.ifBlank { "Not probed" },
                    sub = if (ui.envLocale.isNotBlank()) "${ui.envLocale} · ${envSourceCn(ui.envSource)}" else "Auto-matched after verification",
                    monoValue = true,
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(thickness = 1.dp, color = MineralColors.Groove)
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                MetricCell(
                    label = "FIFO queue",
                    value = "${ui.queueRunning} / ${ui.queueQueued}/${ui.queueMaxSize}",
                    sub = if (ui.currentModel.isNotBlank()) ui.currentModel else "Running / queued",
                    monoValue = true,
                    modifier = Modifier.weight(1f),
                )
                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MineralColors.Groove))
                MetricCell(
                    label = "Proxy mode",
                    value = ui.proxy.mode.ifBlank { "system" },
                    sub = if (ui.proxy.host.isNotBlank()) "${ui.proxy.host}:${ui.proxy.port}" else "Monitoring system network",
                    monoValue = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (ui.activeDeviceBound) {
            Spacer(Modifier.height(12.dp))
            EngravedBanner(
                text = "This is a device-bound session (__Secure-1PSIDRTS); it may expire in about 2 hours. Re-import after expiry.",
                tone = StatusTone.WARN,
                actionLabel = "Account",
                onAction = { onNavigate(MobileTab.Accounts) },
            )
        }

        if (ui.queueRunning > 0) {
            Spacer(Modifier.height(12.dp))
            EngravedBanner(
                text = "Generating ${ui.currentModel.ifBlank { "active request" }}${if (ui.queueQueued > 0) " (queued ${ui.queueQueued})" else ""}",
                tone = StatusTone.BRAND,
                actionLabel = "Abort",
                onAction = onCancelActive,
            )
        }

        // 01.A Loopback & Pairing Bench
        MonolithSectionHeader(code = "01.A", title = "Connect SillyTavern (ST / TT)")

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Local API address (Custom OpenAI-compatible)", fontSize = 12.sp, color = MineralColors.Ash400)
            RecessedSlot(
                value = ui.baseUrl,
                trailing = {
                    CeramicButton(text = "Copy", onClick = onCopyEndpoint, compact = true)
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Pairing key (API Key)", fontSize = 12.sp, color = MineralColors.Ash400)
                Text(
                    text = if (ui.clipboardCountdownSec > 0) "Clipboard clears in ${ui.clipboardCountdownSec}s" else "Keystore encrypted",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = if (ui.clipboardCountdownSec > 0) MineralColors.MistViolet300 else MineralColors.Ash500,
                )
            }
            RecessedSlot(
                value = if (revealKey && secretText.isNotEmpty()) secretText else "••••••••••••••••••••••••••••••••",
                muted = !revealKey,
                trailing = {
                    CeramicButton(
                        text = if (revealKey) "Hide" else "Show",
                        onClick = {
                            if (revealKey) {
                                revealKey = false
                                secretText = ""
                            } else {
                                onFetchPairingKey { k ->
                                    if (!k.isNullOrBlank()) {
                                        secretText = k
                                        revealKey = true
                                    }
                                }
                            }
                        },
                        style = CeramicButtonStyle.GHOST,
                        compact = true,
                    )
                    CeramicButton(
                        text = "Copy",
                        onClick = onCopyPairingKey,
                        style = CeramicButtonStyle.PRIMARY,
                        compact = true,
                    )
                },
            )
            if (ui.clipboardCountdownSec > 0) {
                LinearProgressIndicator(
                    progress = { ui.clipboardCountdownSec / 60f },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = MineralColors.MistViolet300,
                    trackColor = MineralColors.Charcoal950,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CeramicButton(
                    text = "Port and proxy",
                    onClick = { onNavigate(MobileTab.Network) },
                    style = CeramicButtonStyle.GHOST,
                    modifier = Modifier.weight(1f),
                )
                CeramicButton(
                    text = "Delete key and stop",
                    onClick = { showForgetConfirm = true },
                    style = CeramicButtonStyle.DANGER,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        // 01.B Collapsible Offline Test Session
        val accShape = RoundedCornerShape(MineralMetrics.RadiusMd)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(accShape)
                .background(MineralColors.Charcoal950.copy(alpha = 0.7f))
                .border(1.dp, MineralColors.Groove, accShape),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .clickable { offlineExpanded = !offlineExpanded }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("01.B · Offline connectivity self-check", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = MineralColors.Bone200)
                    Text(
                        text = if (ui.offlineState == "active") "ais-session-fixture active" else "Built-in test account (offline debugging)",
                        fontSize = 11.5.sp,
                        color = MineralColors.Ash400,
                    )
                }
                Text(
                    text = if (offlineExpanded) "Collapse" else "Expand",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = MineralColors.MistViolet300,
                )
            }
            if (offlineExpanded) {
                HorizontalDivider(thickness = 1.dp, color = MineralColors.Groove)
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val info = when (ui.offlineState) {
                        "active" -> "Test session valid until ${DateFormat.getDateTimeInstance().format(Date(ui.offlineExpiresAtMs))}. Select ais-session-fixture in SillyTavern."
                        "expired" -> "Test session expired; you can create it again."
                        "unavailable" -> "Could not read or save the test session. Clear it and retry."
                        else -> "Test account not signed in. The offline model ais-offline works independently for connectivity self-check."
                    }
                    Text(info, fontSize = 12.5.sp, color = MineralColors.Bone200)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        CeramicButton(
                            text = "Sign in test account",
                            onClick = onSignInOffline,
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                        CeramicButton(
                            text = "Sign out and clear",
                            onClick = { showClearOfflineConfirm = true },
                            style = CeramicButtonStyle.DANGER,
                            enabled = ui.offlineState != "signed_out",
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    if (showForgetConfirm) {
        AlertDialog(
            onDismissRequest = { showForgetConfirm = false },
            containerColor = MineralColors.Charcoal850,
            titleContentColor = MineralColors.Bone100,
            textContentColor = MineralColors.Bone200,
            title = { Text("Revoke the current SillyTavern pairing?") },
            text = { Text("The local service will stop immediately and the current pairing key will be deleted; next connection requires entering the new key in SillyTavern.") },
            dismissButton = {
                CeramicButton(text = "Cancel", onClick = { showForgetConfirm = false }, style = CeramicButtonStyle.GHOST, compact = true)
            },
            confirmButton = {
                CeramicButton(
                    text = "Confirm revoke",
                    onClick = {
                        showForgetConfirm = false
                        revealKey = false
                        secretText = ""
                        onForgetPairing()
                    },
                    style = CeramicButtonStyle.DANGER,
                    compact = true,
                )
            },
        )
    }

    if (showClearOfflineConfirm) {
        AlertDialog(
            onDismissRequest = { showClearOfflineConfirm = false },
            containerColor = MineralColors.Charcoal850,
            titleContentColor = MineralColors.Bone100,
            textContentColor = MineralColors.Bone200,
            title = { Text("Clear test account?") },
            text = { Text("The 24-hour offline test session on this device will expire.") },
            dismissButton = {
                CeramicButton(text = "Cancel", onClick = { showClearOfflineConfirm = false }, style = CeramicButtonStyle.GHOST, compact = true)
            },
            confirmButton = {
                CeramicButton(
                    text = "Sign out and clear",
                    onClick = {
                        showClearOfflineConfirm = false
                        onClearOffline()
                    },
                    style = CeramicButtonStyle.DANGER,
                    compact = true,
                )
            },
        )
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    sub: String,
    monoValue: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, fontSize = 11.sp, color = MineralColors.Ash400, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = value,
            fontFamily = if (monoValue) FontFamily.Monospace else FontFamily.SansSerif,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            color = MineralColors.Bone100,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(sub, fontSize = 11.sp, color = MineralColors.Ash400, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
