package app.ais.local.companion.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ais.local.companion.ConfigVault
import app.ais.local.companion.ui.CompanionUiSnapshot
import app.ais.local.companion.ui.components.*
import app.ais.local.companion.ui.theme.MineralColors
import app.ais.local.companion.ui.theme.MineralMetrics

@Composable
fun NetworkScreen(
    ui: CompanionUiSnapshot,
    onSavePortAndQueue: (port: Int, queueMax: Int, queueTimeoutSec: Int) -> Unit,
    onTestProxy: (ConfigVault.ProxySettings, (Boolean, String) -> Unit) -> Unit,
    onSaveProxy: (ConfigVault.ProxySettings, preserveAuth: Boolean) -> Unit,
    onResetProxy: () -> Unit,
) {
    var portText by remember(ui.listenPort) { mutableStateOf(ui.listenPort.toString()) }
    var queueMaxText by remember(ui.queueMaxSize) { mutableStateOf(ui.queueMaxSize.toString()) }
    var queueTimeoutText by remember(ui.queueTimeoutSec) { mutableStateOf(ui.queueTimeoutSec.toString()) }

    var proxyMode by remember(ui.proxy.mode) { mutableStateOf(ui.proxy.mode.ifBlank { "system" }) }
    var proxyScheme by remember(ui.proxy.scheme, ui.proxy.mode) {
        mutableStateOf(ui.proxy.scheme.ifBlank { if (ui.proxy.mode == "socks5") "socks5" else "http" })
    }
    var proxyHost by remember(ui.proxy.host) { mutableStateOf(ui.proxy.host) }
    var proxyPort by remember(ui.proxy.port) { mutableStateOf(if (ui.proxy.port > 0) ui.proxy.port.toString() else "") }
    var proxyUser by remember(ui.proxy.username) { mutableStateOf("") }
    var proxyPass by remember(ui.proxy.password) { mutableStateOf("") }
    var authEdited by remember(ui.proxy) { mutableStateOf(false) }

    val hasSavedAuth = ui.proxy.username.isNotEmpty() || ui.proxy.password.isNotEmpty()
    val isCustom = proxyMode == "http" || proxyMode == "socks5"

    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun buildProxy(): ConfigVault.ProxySettings = ConfigVault.ProxySettings().apply {
        mode = proxyMode
        scheme = if (proxyMode == "socks5") "socks5" else proxyScheme.ifBlank { "http" }
        host = proxyHost.trim()
        port = proxyPort.trim().toIntOrNull() ?: 0
        username = if (!authEdited && hasSavedAuth) ui.proxy.username else proxyUser
        password = if (!authEdited && hasSavedAuth) ui.proxy.password else proxyPass
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = MineralMetrics.OuterPadding)
            .padding(bottom = 28.dp),
    ) {
        MonolithEditorialHeader(
            index = "04",
            sectionName = "Conduit topology",
            subTag = "Port · Proxy · Queue",
            title = "Network and scheduling settings",
            subtitle = "Change the strict loopback listen port, bounded FIFO queue and upstream proxy (credentials encrypted with Android Keystore).",
            symbol = BionicSymbolId.Network,
            gleamKey = ui.gleamKey,
        )

        // 04.A Listen Port & Queue
        MonolithSectionHeader(code = "04.A", title = "Loopback listener and request queue")

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MineralTextField(
                value = portText,
                onValueChange = { portText = it.filter { c -> c.isDigit() }.take(5) },
                label = "Local listen port (127.0.0.1, 1024–65535)",
                monospace = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MineralTextField(
                    value = queueMaxText,
                    onValueChange = { queueMaxText = it.filter { c -> c.isDigit() }.take(2) },
                    label = "Queue capacity (0–32)",
                    monospace = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                MineralTextField(
                    value = queueTimeoutText,
                    onValueChange = { queueTimeoutText = it.filter { c -> c.isDigit() }.take(3) },
                    label = "Queue timeout (1–300s)",
                    monospace = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
            CeramicButton(
                text = "Save listener and queue settings",
                onClick = {
                    val p = portText.trim().toIntOrNull() ?: ui.listenPort
                    val qm = queueMaxText.trim().toIntOrNull() ?: ui.queueMaxSize
                    val qt = queueTimeoutText.trim().toIntOrNull() ?: ui.queueTimeoutSec
                    onSavePortAndQueue(p, qm, qt)
                },
                style = CeramicButtonStyle.PRIMARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 04.B Upstream Proxy
        MonolithSectionHeader(code = "04.B", title = "Upstream proxy settings")

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Proxy mode", fontSize = 12.sp, color = MineralColors.Bone200)
            SegmentedMineralBar(
                options = listOf(
                    "system" to "Follow system",
                    "direct" to "Direct",
                    "http" to "HTTP",
                    "socks5" to "SOCKS5",
                ),
                selected = proxyMode,
                onSelect = { next ->
                    proxyMode = next
                    if (next == "socks5") proxyScheme = "socks5"
                    else if (next == "http" && proxyScheme == "socks5") proxyScheme = "http"
                },
            )

            if (isCustom) {
                if (proxyMode == "http") {
                    Text("Proxy protocol", fontSize = 12.sp, color = MineralColors.Bone200)
                    SegmentedMineralBar(
                        options = listOf("http" to "HTTP", "https" to "HTTPS"),
                        selected = if (proxyScheme == "https") "https" else "http",
                        onSelect = { proxyScheme = it },
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MineralTextField(
                        value = proxyHost,
                        onValueChange = { proxyHost = it },
                        label = "Proxy host",
                        placeholder = "127.0.0.1",
                        monospace = true,
                        modifier = Modifier.weight(1.6f),
                    )
                    MineralTextField(
                        value = proxyPort,
                        onValueChange = { proxyPort = it.filter { c -> c.isDigit() }.take(5) },
                        label = "Port",
                        placeholder = "7890",
                        monospace = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }

                MineralTextField(
                    value = proxyUser,
                    onValueChange = {
                        proxyUser = it
                        authEdited = true
                    },
                    label = if (hasSavedAuth && !authEdited) "Proxy username (saved encrypted)" else "Proxy username (optional)",
                    placeholder = if (hasSavedAuth && !authEdited) "Leave blank to keep saved credentials" else "Leave blank if no auth",
                )

                MineralTextField(
                    value = proxyPass,
                    onValueChange = {
                        proxyPass = it
                        authEdited = true
                    },
                    label = "Proxy password (Keystore encrypted)",
                    placeholder = if (hasSavedAuth && !authEdited) "•••••••• (leave blank to keep)" else "Leave blank if no auth",
                    visualTransformation = PasswordVisualTransformation(),
                )
            } else {
                EngravedBanner(
                    text = if (proxyMode == "system") {
                        "Automatically follows Android VPN / Wi-Fi system proxy changes, with debounced recovery when switching nodes."
                    } else {
                        "Direct connection mode; system HTTP proxy is ignored."
                    },
                    tone = StatusTone.IDLE,
                )
            }

            testResult?.let { (ok, msg) ->
                EngravedBanner(
                    text = msg,
                    tone = if (ok) StatusTone.OK else StatusTone.ERROR,
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CeramicButton(
                    text = if (testing) "Testing…" else "Test proxy",
                    onClick = {
                        testing = true
                        testResult = null
                        onTestProxy(buildProxy()) { ok, msg ->
                            testing = false
                            testResult = ok to msg
                        }
                    },
                    style = CeramicButtonStyle.GHOST,
                    enabled = !testing && ui.isRunningLike,
                    modifier = Modifier.weight(1f),
                )
                CeramicButton(
                    text = "Restore defaults",
                    onClick = {
                        testResult = null
                        onResetProxy()
                    },
                    style = CeramicButtonStyle.GHOST,
                    modifier = Modifier.weight(1f),
                )
            }

            CeramicButton(
                text = "Save and apply proxy",
                onClick = {
                    onSaveProxy(buildProxy(), !authEdited && hasSavedAuth)
                    authEdited = false
                    proxyPass = ""
                },
                style = CeramicButtonStyle.PRIMARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
